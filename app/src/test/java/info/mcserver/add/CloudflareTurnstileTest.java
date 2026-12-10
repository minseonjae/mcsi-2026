package info.mcserver.add;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

/** 실제 Cloudflare 대신 이 컴퓨터에 띄운 가짜 서버로 응답 처리를 확인한다 */
class CloudflareTurnstileTest {

    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private CloudflareTurnstile turnstile;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/siteverify", exchange -> {
            calls.incrementAndGet();
            String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status = 200;
            String body;
            if (form.contains("response=good") && form.contains("secret=test-secret")
                    && form.contains("remoteip=211.234.10.1")) {
                body = "{\"success\":true}";
            } else if (form.contains("response=boom")) {
                status = 500;
                body = "{\"success\":true}";
            } else {
                body = "{\"success\":false,\"error-codes\":[\"invalid-input-response\"]}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        turnstile = new CloudflareTurnstile(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/siteverify"),
                "test-secret", JsonMapper.builder().build());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void acceptsOnlySuccessfulVerification() {
        assertThat(turnstile.verify("good", "211.234.10.1")).isTrue();
        assertThat(turnstile.verify("bad", "211.234.10.1")).isFalse();
        assertThat(turnstile.verify("boom", "211.234.10.1")).isFalse(); // HTTP 오류
    }

    @Test
    void emptyTokenIsRejectedWithoutCallingCloudflare() {
        assertThat(turnstile.verify("", "211.234.10.1")).isFalse();
        assertThat(turnstile.verify(null, "211.234.10.1")).isFalse();
        assertThat(calls).hasValue(0);
    }
}
