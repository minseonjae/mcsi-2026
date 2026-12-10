package info.mcserver.add;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import info.mcserver.MutableClock;
import info.mcserver.add.CountryLookup.LookupFailedException;
import tools.jackson.databind.json.JsonMapper;

/** 실제 KISA 대신 이 컴퓨터에 띄운 가짜 서버로 응답 처리를 확인한다 */
class KisaCountryLookupTest {

    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private KisaCountryLookup lookup;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/whois", exchange -> {
            calls.incrementAndGet();
            String query = exchange.getRequestURI().getQuery();
            int status = 200;
            String body;
            if (query.contains("query=211.234.10.1")) {
                body = "{\"whois\":{\"query\":\"211.234.10.1\",\"registry\":\"KRNIC\",\"countryCode\":\"KR\"}}";
            } else if (query.contains("query=8.8.8.8")) {
                body = "{\"whois\":{\"query\":\"8.8.8.8\",\"countryCode\":\"us\"}}";
            } else if (query.contains("query=1.1.1.1")) {
                body = "{\"whois\":{\"error\":{\"error_code\":\"031\"}}}";
            } else {
                status = 500;
                body = "oops";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/whois";
        lookup = new KisaCountryLookup(endpoint, "test-key", JsonMapper.builder().build(),
                new MutableClock(Instant.parse("2026-12-11T00:00:00Z")));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsCountryCodeAndCachesIt() throws Exception {
        assertThat(lookup.country(InetAddress.ofLiteral("211.234.10.1"))).isEqualTo("KR");
        assertThat(lookup.country(InetAddress.ofLiteral("211.234.10.1"))).isEqualTo("KR");
        assertThat(calls).hasValue(1); // 두 번째는 기억해 둔 값
        assertThat(lookup.country(InetAddress.ofLiteral("8.8.8.8"))).isEqualTo("US");
    }

    @Test
    void errorBodyAndHttpErrorsFail() {
        assertThatThrownBy(() -> lookup.country(InetAddress.ofLiteral("1.1.1.1")))
                .isInstanceOf(LookupFailedException.class);
        assertThatThrownBy(() -> lookup.country(InetAddress.ofLiteral("9.9.9.9")))
                .isInstanceOf(LookupFailedException.class);
    }
}
