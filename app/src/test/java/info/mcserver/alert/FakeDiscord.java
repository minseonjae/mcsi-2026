package info.mcserver.alert;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

/**
 * 테스트용 가짜 디스코드 웹후크 서버 (127.0.0.1). 받은 요청 본문을 모아 두고, 정해 둔 응답 코드로 답한다.
 * 실제 주소 검사는 그대로 두고, client() 가 보내는 곳만 이 서버로 바꾼다.
 */
public class FakeDiscord implements AutoCloseable {

    /** 받은 요청 (경로, 본문) */
    public record Request(String path, String body) {
    }

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile List<Integer> statuses = List.of();
    private volatile int status = 204;
    private volatile String retryAfter;
    private volatile Duration delay = Duration.ZERO;

    public FakeDiscord() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            requests.add(new Request(exchange.getRequestURI().getPath(),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            try {
                Thread.sleep(delay.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            int code = next();
            if (code == 429 && retryAfter != null) {
                exchange.getResponseHeaders().add("Retry-After", retryAfter);
            }
            if (code == 302) {
                exchange.getResponseHeaders().add("Location", "http://127.0.0.1:1/elsewhere");
            }
            exchange.sendResponseHeaders(code, -1);
            exchange.close();
        });
        server.start();
    }

    private synchronized int next() {
        if (!statuses.isEmpty()) {
            int code = statuses.getFirst();
            statuses = statuses.subList(1, statuses.size());
            return code;
        }
        return status;
    }

    /** 이후 모든 요청에 이 코드로 답한다 */
    public void respond(int status) {
        this.status = status;
        this.statuses = List.of();
    }

    /** 다음 요청들에 차례로 이 코드로 답하고, 그 뒤로는 respond 값 */
    public synchronized void respondInOrder(Integer... codes) {
        this.statuses = List.of(codes);
    }

    public void retryAfter(String seconds) {
        this.retryAfter = seconds;
    }

    public void delay(Duration delay) {
        this.delay = delay;
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    /** 받은 글(content)만 */
    public List<String> contents(JsonMapper json) {
        return requests.stream().map(r -> json.readTree(r.body()).path("content").asString()).toList();
    }

    public void reset() {
        requests.clear();
        respond(204);
        retryAfter = null;
        delay = Duration.ZERO;
    }

    /** 검사를 통과한 디스코드 주소 대신 이 서버로 보내는 DiscordClient */
    public DiscordClient client(JsonMapper json, Duration timeout) {
        int port = server.getAddress().getPort();
        return new DiscordClient(json, timeout) {
            @Override
            protected URI target(DiscordWebhook hook) {
                return URI.create("http://127.0.0.1:" + port + "/api/webhooks/" + hook.id() + "/" + hook.token());
            }
        };
    }

    public static Map<String, Object> asMap(JsonMapper json, String body) {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = json.readValue(body, Map.class);
        return map;
    }

    private boolean closed;

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            server.stop(0);
        }
    }
}
