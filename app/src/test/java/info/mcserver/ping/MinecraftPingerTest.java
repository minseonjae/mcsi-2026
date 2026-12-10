package info.mcserver.ping;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import info.mcserver.ping.FakeMinecraftServer.Mode;
import info.mcserver.net.AddressPolicy;
import tools.jackson.databind.json.JsonMapper;

class MinecraftPingerTest {

    private static final Duration TIMEOUT = Duration.ofMillis(300);
    private static final String FAVICON = "data:image/png;base64,iVBORw0KGgo=";
    private static final String STATUS = """
            {
              "version": {"name": "Paper 1.21.4", "protocol": 769},
              "players": {"max": 100, "online": 5},
              "description": {"text": "", "extra": [
                {"text": "풀잎", "color": "green", "bold": true},
                {"text": " 서버"}
              ]},
              "favicon": "%s"
            }
            """.formatted(FAVICON);

    private final List<String> srvLookups = new ArrayList<>();

    private MinecraftPinger pinger(SrvResolver resolver) {
        return new MinecraftPinger(resolver, TIMEOUT, JsonMapper.builder().build(), AddressPolicy.allowingLoopback());
    }

    private MinecraftPinger pinger() {
        return pinger(host -> {
            srvLookups.add(host);
            return Optional.empty();
        });
    }

    @Test
    void modernServer() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.MODERN, STATUS)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.online()).isTrue();
            assertThat(r.method()).isEqualTo(PingResult.Method.MODERN);
            assertThat(r.players()).isEqualTo(5);
            assertThat(r.maxPlayers()).isEqualTo(100);
            assertThat(r.version()).isEqualTo("Paper 1.21.4");
            assertThat(r.protocol()).isEqualTo(769);
            assertThat(r.motd()).isEqualTo("§a§l풀잎§r 서버");
            assertThat(r.favicon()).isEqualTo(FAVICON);
            assertThat(r.pingMs()).isNotNull().isGreaterThanOrEqualTo(0);
            assertThat(r.srvUsed()).isFalse();
        }
    }

    @Test
    void modernServerWithoutPongStillOnline() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.MODERN_NO_PONG, STATUS)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.online()).isTrue();
            assertThat(r.players()).isEqualTo(5);
            assertThat(r.pingMs()).isNotNull(); // 상태 응답 왕복 시간으로 대체
        }
    }

    @Test
    void fallsBackToLegacyPing() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.LEGACY_ONLY, STATUS)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.online()).isTrue();
            assertThat(r.method()).isEqualTo(PingResult.Method.LEGACY);
            assertThat(r.version()).isEqualTo("1.5.2");
            assertThat(r.protocol()).isEqualTo(61);
            assertThat(r.motd()).isEqualTo("§a옛날 서버");
            assertThat(r.players()).isEqualTo(3);
            assertThat(r.maxPlayers()).isEqualTo(20);
        }
    }

    @Test
    void closedPortIsOffline() throws IOException {
        int port;
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }
        PingResult r = pinger().ping("127.0.0.1", port);

        assertThat(r.online()).isFalse();
        assertThat(r.method()).isEqualTo(PingResult.Method.NONE);
    }

    @Test
    void silentServerIsOfflineWithinTimeLimit() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.SILENT, STATUS)) {
            long start = System.nanoTime();
            PingResult r = pinger().ping("127.0.0.1", server.port());
            long tookMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

            assertThat(r.online()).isFalse();
            // 최신 방식 시간 초과 + 옛날 방식 시간 초과 = 대략 timeout × 2
            assertThat(tookMs).isLessThan(TIMEOUT.toMillis() * 5);
        }
    }

    @Test
    void rejectsHugePacketLength() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.HUGE_LENGTH, STATUS)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            // 최신 방식은 거부되고, 옛날 방식으로는 응답하는 서버로 설정되어 있음
            assertThat(r.method()).isEqualTo(PingResult.Method.LEGACY);
        }
    }

    @Test
    void dripFeedingServerIsCutAtOverallDeadline() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.DRIP, STATUS)) {
            long start = System.nanoTime();
            PingResult r = pinger().ping("127.0.0.1", server.port());
            long tookMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

            assertThat(r.online()).isFalse();
            // 바이트마다 SO_TIMEOUT 이 새로 시작되면 VarInt 5바이트 + 옛날 방식 재시도로 훨씬 오래 걸린다
            assertThat(tookMs).isLessThan(TIMEOUT.toMillis() * 2 + FakeMinecraftServer.DRIP_INTERVAL_MS + 300);
        }
    }

    @Test
    void nonNumericStatusFieldsBecomeNullInsteadOfFailing() throws IOException {
        String odd = """
                {"version": {"name": {}, "protocol": "x"},
                 "players": {"max": {}, "online": "abc"},
                 "description": "x", "favicon": 5}
                """;
        try (var server = new FakeMinecraftServer(Mode.MODERN, odd)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.online()).isTrue();
            assertThat(r.method()).isEqualTo(PingResult.Method.MODERN);
            assertThat(r.players()).isNull();
            assertThat(r.maxPlayers()).isNull();
            assertThat(r.protocol()).isNull();
            assertThat(r.version()).isNull();
            assertThat(r.favicon()).isNull();
        }
    }

    @Test
    void numericStringsAreStillRead() throws IOException {
        String json = "{\"players\": {\"max\": \"20\", \"online\": \"3\"}, \"description\": \"x\"}";
        try (var server = new FakeMinecraftServer(Mode.MODERN, json)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.players()).isEqualTo(3);
            assertThat(r.maxPlayers()).isEqualTo(20);
        }
    }

    @ParameterizedTest
    @CsvSource({"-5, 100", "2147483647, 100", "1000001, 0", "2000, 100"})
    void implausiblePlayerCountIsTreatedAsOffline(int online, int max) throws IOException {
        String json = "{\"players\": {\"max\": %d, \"online\": %d}, \"description\": \"x\"}".formatted(max, online);
        try (var server = new FakeMinecraftServer(Mode.MODERN, json)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.online()).isFalse();
            assertThat(r.players()).isNull();
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"99999999999", "1e20", "\"99999999999\""})
    void playerCountBeyondIntRangeIsTreatedAsOffline(String online) throws IOException {
        String json = "{\"players\": {\"max\": 100, \"online\": %s}, \"description\": \"x\"}".formatted(online);
        try (var server = new FakeMinecraftServer(Mode.MODERN, json)) {
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.online()).isFalse();
            assertThat(r.players()).isNull();
        }
    }

    @Test
    void legacyPlayerCountBeyondIntRangeIsTreatedAsOffline() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.LEGACY_ONLY, null)) {
            server.setLegacyText("§1\0" + "61\0" + "1.5.2\0" + "옛날\0" + "99999999999\0" + "20");
            PingResult r = pinger().ping("127.0.0.1", server.port());

            assertThat(r.online()).isFalse();
            assertThat(r.players()).isNull();
        }
    }

    @Test
    void plausiblePlayerCountRules() {
        assertThat(MinecraftPinger.plausiblePlayers(null, 100)).isTrue();          // 숨김
        assertThat(MinecraftPinger.plausiblePlayers(0, 0)).isTrue();
        assertThat(MinecraftPinger.plausiblePlayers(500, 0)).isTrue();             // 최대 인원 0 이면 배수 검사 안 함
        assertThat(MinecraftPinger.plausiblePlayers(1000, 100)).isTrue();          // 정확히 10배까지 허용
        assertThat(MinecraftPinger.plausiblePlayers(1001, 100)).isFalse();
        assertThat(MinecraftPinger.plausiblePlayers(1_000_000, null)).isTrue();
        assertThat(MinecraftPinger.plausiblePlayers(1_000_001, null)).isFalse();
        assertThat(MinecraftPinger.plausiblePlayers(-1, null)).isFalse();
        assertThat(MinecraftPinger.plausiblePlayers(MinecraftPinger.OUT_OF_RANGE, 100)).isFalse();
    }

    @Test
    void followsSrvRecordOnDefaultPort() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.MODERN, STATUS)) {
            var p = pinger(host -> host.equals("play.example.test")
                    ? Optional.of(new SrvResolver.Target("127.0.0.1", server.port()))
                    : Optional.empty());

            PingResult r = p.ping("play.example.test", MinecraftPinger.DEFAULT_PORT);

            assertThat(r.online()).isTrue();
            assertThat(r.srvUsed()).isTrue();
        }
    }

    @Test
    void skipsSrvForCustomPortOrIpAddress() throws IOException {
        try (var server = new FakeMinecraftServer(Mode.MODERN, STATUS)) {
            pinger().ping("127.0.0.1", MinecraftPinger.DEFAULT_PORT); // IP 라서 SRV 조회 안 함
            pinger().ping("localhost", server.port());                // 포트를 직접 지정해서 SRV 조회 안 함

            assertThat(srvLookups).isEmpty();
        }
    }

    @org.junit.jupiter.api.Test
    void nonPublicAddressIsNeverContacted() throws Exception {
        try (var mc = new FakeMinecraftServer(FakeMinecraftServer.Mode.MODERN, """
                {"version": {"name": "x", "protocol": 1}, "players": {"max": 1, "online": 1}, "description": "x"}
                """)) {
            var strict = new MinecraftPinger(host -> java.util.Optional.empty(), TIMEOUT,
                    JsonMapper.builder().build(), AddressPolicy.publicOnly());
            var result = strict.ping("127.0.0.1", mc.port());
            org.assertj.core.api.Assertions.assertThat(result.online()).isFalse();
            org.assertj.core.api.Assertions.assertThat(result.method()).isEqualTo(PingResult.Method.NONE);
        }
    }
}
