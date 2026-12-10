package info.mcserver.add;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.CookieManager;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

import info.mcserver.TestcontainersConfig;
import info.mcserver.ping.FakeMinecraftServer;
import info.mcserver.ping.FakeMinecraftServer.Mode;
import info.mcserver.web.SiteCache;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "mcsi.collector.enabled=false",
        "mcsi.collector.timeout=PT0.3S",
        "mcsi.add.turnstile-site-key=test-site",
        "mcsi.add.turnstile-secret-key=test-secret",
        "mcsi.add.kisa-api-key=test-kisa",
        "mcsi.add.attempts-per-ip=1000",
        "mcsi.admin.username=admin",
        "mcsi.admin.password=correct-horse-battery"
})
@Import({TestcontainersConfig.class, AddAndAdminIntegrationTest.Fakes.class})
class AddAndAdminIntegrationTest {

    static final String GOOD_TOKEN = "human";
    /** 관리자 로그인은 IP 당 횟수 제한이 있어서 로그인마다 다른 IP 로 보낸다 */
    static final AtomicInteger LOGIN_IP = new AtomicInteger();

    /** 외부 서비스(Turnstile, KISA) 대신 쓰는 가짜 */
    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        TurnstileVerifier fakeTurnstile() {
            return (token, ip) -> GOOD_TOKEN.equals(token);
        }

        @Bean
        @Primary
        CountryLookup fakeCountries() {
            return address -> address.getHostAddress().startsWith("8.") ? "US" : "KR";
        }
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcClient jdbc;
    @Autowired SiteCache cache;

    HttpClient http;
    FakeMinecraftServer mc;

    @BeforeEach
    void setUp() throws IOException {
        jdbc.sql("DELETE FROM servers").update();
        jdbc.sql("DELETE FROM notices").update();
        cache.refresh();
        http = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .followRedirects(HttpClient.Redirect.NEVER).build();
        mc = new FakeMinecraftServer(Mode.MODERN, """
                {"version": {"name": "Paper 1.21.4", "protocol": 769},
                 "players": {"max": 100, "online": 3}, "description": "hi"}
                """);
    }

    @AfterEach
    void tearDown() throws IOException {
        mc.close();
    }

    // ---------------------------------------------------------------- 서버 추가

    @Test
    void addsReachableKoreanServer() throws Exception {
        var res = submitAdd("새서버", "127.0.0.1:" + mc.port(), true, GOOD_TOKEN, "KR");

        assertThat(res.statusCode()).isEqualTo(302);
        assertThat(res.headers().firstValue("Location")).hasValueSatisfying(l -> assertThat(l).contains("/server/"));
        assertThat(jdbc.sql("SELECT host FROM servers WHERE name = '새서버'").query(String.class).single())
                .isEqualTo("127.0.0.1");
        // 바로 상세 화면이 열린다
        assertThat(get("/server/" + URLEncoder.encode("새서버", StandardCharsets.UTF_8)).statusCode()).isEqualTo(200);
    }

    @Test
    void rejectsWithReasons() throws Exception {
        String addr = "127.0.0.1:" + mc.port();
        assertRejected(submitAdd("a", addr, true, GOOD_TOKEN, "US"), "국내에서만");
        assertRejected(submitAdd("a", addr, true, GOOD_TOKEN, null), "국내에서만");
        assertRejected(submitAdd("a", addr, false, GOOD_TOKEN, "KR"), "약관에 동의");
        assertRejected(submitAdd("a", addr, true, "robot", "KR"), "자동 등록 방지");
        assertRejected(submitAdd("a b", addr, true, GOOD_TOKEN, "KR"), "서버 이름은");
        assertRejected(submitAdd("a", "192.168.1.10", true, GOOD_TOKEN, "KR"), "내부망");
        assertRejected(submitAdd("a", "10.0.0.1:25566", true, GOOD_TOKEN, "KR"), "내부망");
        assertRejected(submitAdd("a", "169.254.169.254:80", true, GOOD_TOKEN, "KR"), "내부망");
        assertRejected(submitAdd("a", "8.8.8.8:25566", true, GOOD_TOKEN, "KR"), "확인된 국가: US");
        assertRejected(submitAdd("a", "127.0.0.1:" + closedPort(), true, GOOD_TOKEN, "KR"), "접속할 수 없습니다");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM servers").query(Long.class).single()).isZero();
    }

    @Test
    void rejectsDuplicateNameAndAddress() throws Exception {
        assertThat(submitAdd("풀잎", "127.0.0.1:" + mc.port(), true, GOOD_TOKEN, "KR").statusCode()).isEqualTo(302);
        assertRejected(submitAdd("풀잎", "127.0.0.1:1", true, GOOD_TOKEN, "KR"), "이미 등록된");
        assertRejected(submitAdd("다른이름", "127.0.0.1:" + mc.port(), true, GOOD_TOKEN, "KR"), "이미 등록된");
    }

    @Test
    void postWithoutCsrfTokenIsForbidden() throws Exception {
        var req = HttpRequest.newBuilder(uri("/add"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("CF-IPCountry", "KR")
                .POST(HttpRequest.BodyPublishers.ofString("name=x&address=1.1.1.1&agree=true&cf-turnstile-response=human"))
                .build();
        assertThat(http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
    }

    // ---------------------------------------------------------------- 관리자

    @Test
    void adminRequiresLogin() throws Exception {
        var res = get("/admin");
        assertThat(res.statusCode()).isEqualTo(302);
        assertThat(res.headers().firstValue("Location")).hasValueSatisfying(l -> assertThat(l).endsWith("/admin/login"));

        assertThat(login("wrong-password").headers().firstValue("Location"))
                .hasValueSatisfying(l -> assertThat(l).contains("error"));
    }

    @Test
    void adminCanBanDeleteAndPostNotices() throws Exception {
        assertThat(submitAdd("풀잎", "127.0.0.1:" + mc.port(), true, GOOD_TOKEN, "KR").statusCode()).isEqualTo(302);
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();

        assertThat(login("correct-horse-battery").headers().firstValue("Location"))
                .hasValueSatisfying(l -> assertThat(l).endsWith("/admin"));
        var page = get("/admin");
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(page.body()).contains("풀잎").contains("Today - ").contains("Total - ");

        adminPost("/admin/servers/" + id + "/ban", Map.of("banned", "true"));
        assertThat(jdbc.sql("SELECT banned FROM servers WHERE id = :id").param("id", id).query(Boolean.class).single()).isTrue();

        adminPost("/admin/notices", Map.of("message", "점검 안내"));
        assertThat(get("/").body()).contains("점검 안내");

        adminPost("/admin/servers/" + id + "/delete", Map.of());
        assertThat(get("/server/" + URLEncoder.encode("풀잎", StandardCharsets.UTF_8)).statusCode()).isEqualTo(404);
        adminPost("/admin/servers/" + id + "/purge", Map.of("confirm", "true"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM servers").query(Long.class).single()).isZero();
    }

    @Test
    void sameServerUnderAnotherAddressIsRejected() throws Exception {
        // 같은 서버(127.0.0.1:포트)를 가리키는 다른 주소로 먼저 등록돼 있는 상태
        long id = insertServer("로컬", "localhost", mc.port());
        assertRejected(submitAdd("다른이름", "127.0.0.1:" + mc.port(), true, GOOD_TOKEN, "KR"), "같은 서버가 이미");

        // 삭제(숨김)된 서버와는 비교하지 않는다
        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE id = :id").param("id", id).update();
        assertThat(submitAdd("다른이름", "127.0.0.1:" + mc.port(), true, GOOD_TOKEN, "KR").statusCode()).isEqualTo(302);
    }

    @Test
    void adminLoginIsLimitedPerIp() throws Exception {
        String ip = "198.51.100.77";
        for (int i = 0; i < 5; i++) {
            assertThat(login("wrong-password", ip).statusCode()).isEqualTo(302);
        }
        var blocked = login("correct-horse-battery", ip);
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.body()).contains("너무 많습니다");
        assertThat(get("/admin").statusCode()).isEqualTo(302); // 로그인되지 않음

        // 다른 IP 는 따로 센다
        assertThat(login("correct-horse-battery").headers().firstValue("Location"))
                .hasValueSatisfying(l -> assertThat(l).endsWith("/admin"));
    }

    @Test
    void banRemovesServerFromStoredGlobalTotals() throws Exception {
        jdbc.sql("DELETE FROM global_snapshots").update();
        long banned = insertServer("부풀린서버", "211.234.10.5", 25565);
        long normal = insertServer("보통서버", "211.234.10.6", 25565);
        // 같은 시각의 전체 합계 = 5000 + 100. 오래된 전체 기록(1분 기록 없음)은 그대로 남는다
        jdbc.sql("""
                INSERT INTO global_snapshots (checked_at, total_players, online_servers) VALUES
                    ('2026-12-01 00:00:00', 5100, 2), ('2026-01-01 00:00:00', 300, 1)
                """).update();
        jdbc.sql("""
                INSERT INTO snapshots (server_id, checked_at, online, players) VALUES
                    (:b, '2026-12-01 00:00:00', TRUE, 5000), (:n, '2026-12-01 00:00:00', TRUE, 100)
                """).param("b", banned).param("n", normal).update();
        assertThat(login("correct-horse-battery").statusCode()).isEqualTo(302);

        adminPost("/admin/servers/" + banned + "/ban", Map.of("banned", "true"));
        assertThat(globalAt("2026-12-01 00:00:00")).isEqualTo("100/1");
        assertThat(globalAt("2026-01-01 00:00:00")).isEqualTo("300/1");
        assertThat(jdbc.sql("SELECT MAX(total_players) FROM global_snapshots").query(Integer.class).single())
                .isEqualTo(300);

        // 같은 값을 다시 보내도 두 번 빼지 않는다
        adminPost("/admin/servers/" + banned + "/ban", Map.of("banned", "true"));
        assertThat(globalAt("2026-12-01 00:00:00")).isEqualTo("100/1");

        // 해제하면 다시 더한다
        adminPost("/admin/servers/" + banned + "/ban", Map.of("banned", "false"));
        assertThat(globalAt("2026-12-01 00:00:00")).isEqualTo("5100/2");
        jdbc.sql("DELETE FROM global_snapshots").update();
    }

    private String globalAt(String at) {
        return jdbc.sql("SELECT CONCAT(total_players, '/', online_servers) FROM global_snapshots WHERE checked_at = :at")
                .param("at", at).query(String.class).single();
    }

    @Test
    void purgeNeedsConfirmAndOnlyRemovesDeletedServers() throws Exception {
        long id = insertServer("지울서버", "211.234.10.1", 25565);
        assertThat(login("correct-horse-battery").statusCode()).isEqualTo(302);

        // 삭제(숨김)하지 않은 서버는 완전 삭제되지 않는다
        assertThat(adminPostAndShow("/admin/servers/" + id + "/purge", Map.of("confirm", "true")))
                .contains("먼저 삭제(숨김)한 서버만");
        assertThat(serverCount(id)).isEqualTo(1);

        adminPost("/admin/servers/" + id + "/delete", Map.of());
        // 확인 체크가 없으면 지우지 않는다
        assertThat(adminPostAndShow("/admin/servers/" + id + "/purge", Map.of())).contains("완전 삭제하려면 확인에 체크해 주세요");
        assertThat(serverCount(id)).isEqualTo(1);

        adminPost("/admin/servers/" + id + "/purge", Map.of("confirm", "true"));
        assertThat(serverCount(id)).isZero();
    }

    @Test
    void deletedServerCanBeRestored() throws Exception {
        long id = insertServer("복구서버", "211.234.10.2", 25565);
        assertThat(login("correct-horse-battery").statusCode()).isEqualTo(302);

        adminPost("/admin/servers/" + id + "/delete", Map.of());
        assertThat(get("/server/" + URLEncoder.encode("복구서버", StandardCharsets.UTF_8)).statusCode()).isEqualTo(404);

        assertThat(adminPostAndShow("/admin/servers/" + id + "/restore", Map.of())).contains("복구했습니다");
        assertThat(jdbc.sql("SELECT deleted_at IS NULL FROM servers WHERE id = :id").param("id", id)
                .query(Boolean.class).single()).isTrue();
        assertThat(get("/server/" + URLEncoder.encode("복구서버", StandardCharsets.UTF_8)).statusCode()).isEqualTo(200);

        // 없는 서버는 "대상을 찾을 수 없습니다"
        assertThat(adminPostAndShow("/admin/servers/999999/ban", Map.of("banned", "true"))).contains("대상을 찾을 수 없습니다");
    }

    @Test
    void noticesCanBeToggledAndDeleted() throws Exception {
        assertThat(login("correct-horse-battery").statusCode()).isEqualTo(302);
        adminPost("/admin/notices", Map.of("message", "켜고 끄는 공지"));
        long id = jdbc.sql("SELECT id FROM notices WHERE message = '켜고 끄는 공지'").query(Long.class).single();
        assertThat(get("/").body()).contains("켜고 끄는 공지");

        adminPost("/admin/notices/" + id + "/active", Map.of("active", "false"));
        assertThat(jdbc.sql("SELECT active FROM notices WHERE id = :id").param("id", id).query(Boolean.class).single())
                .isFalse();
        assertThat(get("/").body()).doesNotContain("켜고 끄는 공지");

        adminPost("/admin/notices/" + id + "/delete", Map.of());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notices WHERE id = :id").param("id", id).query(Long.class).single())
                .isZero();
        assertThat(adminPostAndShow("/admin/notices/" + id + "/delete", Map.of())).contains("대상을 찾을 수 없습니다");
    }

    @Test
    void adminSetsAndClearsPremium() throws Exception {
        long id = insertServer("유료서버", "211.234.10.3", 25565);
        assertThat(login("correct-horse-battery").statusCode()).isEqualTo(302);
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        LocalDate until = LocalDate.now(seoul).plusDays(30);

        assertThat(adminPostAndShow("/admin/servers/" + id + "/premium", Map.of("until", until.toString())))
                .contains("유료 기간을").contains(until.toString());
        LocalDateTime stored = jdbc.sql("SELECT premium_until FROM servers WHERE id = :id").param("id", id)
                .query(LocalDateTime.class).single();
        // 그날 끝(한국 시각)까지, DB 에는 UTC 로
        assertThat(stored.atOffset(ZoneOffset.UTC).atZoneSameInstant(seoul).toLocalDate()).isEqualTo(until);

        // 지난 날짜와 이상한 값은 받지 않고 그대로 둔다
        assertThat(adminPostAndShow("/admin/servers/" + id + "/premium", Map.of("until", "2020-01-01")))
                .contains("오늘부터");
        assertThat(adminPostAndShow("/admin/servers/" + id + "/premium", Map.of("until", "내일")))
                .contains("날짜 형식");
        assertThat(jdbc.sql("SELECT premium_until FROM servers WHERE id = :id").param("id", id)
                .query(LocalDateTime.class).single()).isEqualTo(stored);

        assertThat(adminPostAndShow("/admin/servers/" + id + "/premium", Map.of("until", ""))).contains("유료 기간을 해제했습니다");
        assertThat(jdbc.sql("SELECT premium_until IS NULL FROM servers WHERE id = :id").param("id", id)
                .query(Boolean.class).single()).isTrue();
    }

    // ---------------------------------------------------------------- 보안 헤더

    @Test
    void pagesSendContentSecurityPolicy() throws Exception {
        var res = get("/add");
        assertThat(res.headers().firstValue("Content-Security-Policy")).hasValueSatisfying(csp -> assertThat(csp)
                .contains("script-src 'self' https://challenges.cloudflare.com")
                .contains("frame-src https://challenges.cloudflare.com")
                .contains("object-src 'none'")
                .contains("frame-ancestors 'none'"));
        assertThat(res.headers().firstValue("Referrer-Policy")).hasValue("strict-origin-when-cross-origin");
        assertThat(res.headers().firstValue("Content-Language")).hasValue("ko-KR");
    }

    @Test
    void pagesAreNotStoredForSessionHoldersButAssetsKeepTheirCache() throws Exception {
        // 세션 없는 방문자에게는 공개 화면 캐시 설정을 바꾸지 않는다
        var anonymous = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        var plain = anonymous.send(HttpRequest.newBuilder(uri("/")).build(), HttpResponse.BodyHandlers.discarding());
        assertThat(plain.headers().firstValue("Cache-Control").orElse("")).doesNotContain("no-store");

        // /add 를 열면 CSRF 토큰 때문에 세션이 생긴다
        String addPage = get("/add").body();
        assertThat(get("/").headers().firstValue("Cache-Control"))
                .hasValueSatisfying(c -> assertThat(c).contains("no-store"));

        var css = Pattern.compile("href=\"(/css/site[^\"]*\\.css)\"").matcher(addPage);
        assertThat(css.find()).as("css link").isTrue();
        assertThat(get(css.group(1)).headers().firstValue("Cache-Control"))
                .hasValueSatisfying(c -> assertThat(c).contains("max-age").doesNotContain("no-store"));
    }

    // ---------------------------------------------------------------- helpers

    private HttpResponse<String> submitAdd(String name, String address, boolean agree, String token, String country)
            throws Exception {
        String csrf = csrfFrom(get("/add").body());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("_csrf", csrf);
        form.put("name", name);
        form.put("address", address);
        if (agree) {
            form.put("agree", "true");
        }
        form.put("cf-turnstile-response", token);
        var builder = HttpRequest.newBuilder(uri("/add"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(form)));
        if (country != null) {
            builder.header("CF-IPCountry", country);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> login(String password) throws Exception {
        return login(password, "203.0.113." + (LOGIN_IP.incrementAndGet() % 250 + 1));
    }

    private HttpResponse<String> login(String password, String clientIp) throws Exception {
        String csrf = csrfFrom(get("/admin/login").body());
        var req = HttpRequest.newBuilder(uri("/admin/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("CF-Connecting-IP", clientIp)
                .POST(HttpRequest.BodyPublishers.ofString(
                        encode(Map.of("_csrf", csrf, "username", "admin", "password", password)))).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** 관리자 POST 뒤 다시 연 관리자 화면 (결과 메시지 확인용) */
    private String adminPostAndShow(String path, Map<String, String> params) throws Exception {
        adminPost(path, params);
        return get("/admin").body();
    }

    private long insertServer(String name, String host, int port) {
        jdbc.sql("INSERT INTO servers (name, host, port, created_at) VALUES (:n, :h, :p, NOW())")
                .param("n", name).param("h", host).param("p", port).update();
        cache.refresh();
        return jdbc.sql("SELECT id FROM servers WHERE name = :n").param("n", name).query(Long.class).single();
    }

    private long serverCount(long id) {
        return jdbc.sql("SELECT COUNT(*) FROM servers WHERE id = :id").param("id", id).query(Long.class).single();
    }

    private void adminPost(String path, Map<String, String> params) throws Exception {
        Map<String, String> form = new LinkedHashMap<>(params);
        form.put("_csrf", csrfFrom(get("/admin").body()));
        var res = post(path, form);
        assertThat(res.statusCode()).as(path).isEqualTo(302);
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        var req = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(form))).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void assertRejected(HttpResponse<String> res, String reason) {
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("alert-danger").contains(reason);
    }

    private static String csrfFrom(String html) {
        var m = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"").matcher(html);
        assertThat(m.find()).as("csrf token in page").isTrue();
        return m.group(1);
    }

    private static String encode(Map<String, String> form) {
        return form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static int closedPort() throws IOException {
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }
}
