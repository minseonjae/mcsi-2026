package info.mcserver.alert;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.json.JsonMapper;

/**
 * 디스코드 웹후크로 메시지 하나를 보낸다. 연결·응답 모두 짧은 시간 제한이 있고, 다른 주소로 넘겨주는 응답(3xx)은 따라가지 않는다.
 * 멘션은 모두 막는다 (서버 이름에 @everyone 같은 글자가 있어도 아무도 부르지 않게).
 */
public class DiscordClient {

    private static final Logger log = LoggerFactory.getLogger(DiscordClient.class);
    /** 429 응답에서 이 시간 안에 다시 보내라고 하면 한 번만 다시 보낸다 */
    static final Duration MAX_RETRY_WAIT = Duration.ofSeconds(5);

    public enum Outcome {
        /** 보냄 (2xx) */
        SENT,
        /** 웹후크가 없어졌거나 토큰이 틀림 (404, 401). 다시 보내도 소용없다 */
        GONE,
        /** 디스코드가 요청을 잠시 막음 (429) */
        RATE_LIMITED,
        /** 그 밖의 실패. status 0 은 연결 실패·시간 초과 */
        FAILED
    }

    public record Result(Outcome outcome, int status) {
    }

    private final HttpClient http;
    private final JsonMapper json;
    private final Duration timeout;

    public DiscordClient(JsonMapper json, Duration timeout) {
        this(HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), json, timeout);
    }

    DiscordClient(HttpClient http, JsonMapper json, Duration timeout) {
        this.http = http;
        this.json = json;
        this.timeout = timeout;
    }

    /** 실제로 요청을 보낼 주소. 운영에서는 검사를 통과한 디스코드 주소 그대로 (테스트에서만 가짜 서버로 바꾼다) */
    protected URI target(DiscordWebhook hook) {
        return URI.create(hook.url());
    }

    public Result send(DiscordWebhook hook, String content) {
        String body = json.writeValueAsString(Map.of(
                "content", content,
                "username", "MCSI",
                "allowed_mentions", Map.of("parse", List.of())));
        Attempt first = post(hook, body);
        if (first.retryAfter() == null) {
            return first.result();
        }
        // 429 이고 잠깐만 기다리라고 하면 한 번만 다시 보낸다
        try {
            Thread.sleep(first.retryAfter());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return first.result();
        }
        return post(hook, body).result();
    }

    /** @param retryAfter 429 이고 MAX_RETRY_WAIT 안에 다시 보내도 된다고 할 때만 값이 있다 */
    private record Attempt(Result result, Duration retryAfter) {
    }

    private Attempt post(DiscordWebhook hook, String body) {
        var request = HttpRequest.newBuilder(target(hook))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("User-Agent", "MCSI (https://mc-server.info)")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return new Attempt(new Result(Outcome.SENT, status), null);
            }
            if (status == 404 || status == 401) {
                log.info("discord webhook gone: {} (status {})", hook, status);
                return new Attempt(new Result(Outcome.GONE, status), null);
            }
            if (status == 429) {
                Duration wait = retryAfter(response);
                log.warn("discord rate limited: {} (retry after {})", hook, wait);
                boolean shortWait = wait != null && wait.compareTo(MAX_RETRY_WAIT) <= 0;
                return new Attempt(new Result(Outcome.RATE_LIMITED, status), shortWait ? wait : null);
            }
            log.warn("discord webhook failed: {} (status {})", hook, status);
            return new Attempt(new Result(Outcome.FAILED, status), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Attempt(new Result(Outcome.FAILED, 0), null);
        } catch (Exception e) {
            log.warn("discord webhook failed: {} ({})", hook, e.toString());
            return new Attempt(new Result(Outcome.FAILED, 0), null);
        }
    }

    /** Retry-After 헤더(초, 소수 가능). 없거나 이상하면 null */
    static Duration retryAfter(HttpResponse<?> response) {
        return response.headers().firstValue("Retry-After").map(v -> {
            try {
                double seconds = Double.parseDouble(v.strip());
                return seconds >= 0 && seconds < 3600 ? Duration.ofMillis((long) Math.ceil(seconds * 1000)) : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }).orElse(null);
    }
}
