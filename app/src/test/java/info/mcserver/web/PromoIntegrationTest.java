package info.mcserver.web;

import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import info.mcserver.MutableClock;
import info.mcserver.TestcontainersConfig;
import info.mcserver.collector.CollectorService;
import info.mcserver.ping.FakeMinecraftServer;
import info.mcserver.ping.FakeMinecraftServer.Mode;

/** 목록의 유료·인증 표시와 홍보 배너 이미지 (/banner/{이름}.png) */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "mcsi.collector.enabled=false",
        "mcsi.collector.timeout=PT0.3S"
})
@Import({TestcontainersConfig.class, WebIntegrationTest.ClockConfig.class}) // WebIntegrationTest 와 같은 컨텍스트
class PromoIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired CollectorService collector;
    @Autowired SiteCache cache;
    @Autowired JdbcClient jdbc;
    @Autowired MutableClock clock;
    @Autowired PromoBannerController banners;

    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    FakeMinecraftServer big;
    FakeMinecraftServer small;
    FakeMinecraftServer bannedServer;

    @BeforeEach
    void setUp() throws IOException {
        jdbc.sql("DELETE FROM global_snapshots").update();
        jdbc.sql("DELETE FROM notices").update();
        jdbc.sql("DELETE FROM servers").update();
        jdbc.sql("DELETE FROM users").update();
        clock.set(WebIntegrationTest.NOON_KST);

        big = new FakeMinecraftServer(Mode.MODERN, status(120, WebIntegrationTest.PNG));
        small = new FakeMinecraftServer(Mode.MODERN, status(7, null));
        bannedServer = new FakeMinecraftServer(Mode.MODERN, status(300, null));
        addServer("풀잎", big.port(), false);
        addServer("작은서버", small.port(), false);
        addServer("밴서버", bannedServer.port(), true);
        // 닫힌 포트: 확인은 했지만 오프라인
        int closed;
        try (var gone = new FakeMinecraftServer(Mode.MODERN, status(1, null))) {
            closed = gone.port();
        }
        addServer("꺼진서버", closed, false);

        collector.collectOnce();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        // 아직 한 번도 확인하지 않은 서버
        addServer("새서버", 1, false);
        cache.refresh();
    }

    @AfterEach
    void tearDown() throws IOException {
        big.close();
        small.close();
        bannedServer.close();
    }

    // ---------------------------------------------------------------- 목록 표시

    @Test
    void listsShowNoPremiumOrVerifiedMarks() throws Exception {
        setPremium("작은서버");
        jdbc.sql("INSERT INTO users (nickname, created_at, last_login_at) VALUES ('주인', NOW(), NOW())").update();
        long user = jdbc.sql("SELECT MAX(id) FROM users").query(Long.class).single();
        jdbc.sql("INSERT INTO server_owners (server_id, user_id, verified_at) VALUES (:s, :u, NOW())")
                .param("s", id("풀잎")).param("u", user).update();
        cache.refresh();

        // 목록(메인·순위·검색)에는 유료·인증 표시를 붙이지 않고, 순서도 접속자 순 그대로
        String rank = get("/rank/players").body();
        assertThat(rank.indexOf("풀잎 서버")).isLessThan(rank.indexOf("작은서버"));
        for (String html : List.of(rank, get("/rank/peak/today").body(), get("/").body(),
                get("/search?q=" + enc("서버")).body())) {
            assertThat(html).doesNotContain("row-premium").doesNotContain("chip-premium").doesNotContain("chip-verified");
        }
    }

    @Test
    void serverPageShowsPremiumPeriodOnlyForPremium() throws Exception {
        assertThat(get("/server/" + enc("작은서버")).body()).doesNotContain("유료 기간");
        setPremium("작은서버");
        // 2027-01-01 00:00 UTC = 서울 2027-01-01 09:00
        assertThat(get("/server/" + enc("작은서버")).body())
                .contains("<dt>유료 기간</dt><dd>2027년 1월 1일까지</dd>");
    }

    // ---------------------------------------------------------------- 배너 이미지

    @Test
    void bannerIsA468By60PngWithShortCache() throws Exception {
        var res = image("/banner/" + enc("풀잎") + ".png");
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Content-Type")).hasValue("image/png");
        assertThat(res.headers().firstValue("Cache-Control")).hasValueSatisfying(
                c -> assertThat(c).contains("max-age=60").contains("public"));
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(res.body()));
        assertThat(img.getWidth()).isEqualTo(468);
        assertThat(img.getHeight()).isEqualTo(60);
        assertThat(image("/banner/" + enc("작은서버") + ".png").statusCode()).isEqualTo(200);
    }

    @Test
    void bannerRendersForOfflineNewAndBannedServers() throws Exception {
        for (String name : new String[] {"꺼진서버", "새서버", "밴서버"}) {
            var res = image("/banner/" + enc(name) + ".png");
            assertThat(res.statusCode()).as(name).isEqualTo(200);
            assertThat(ImageIO.read(new ByteArrayInputStream(res.body())).getWidth()).as(name).isEqualTo(468);
        }
    }

    @Test
    void unknownOrDeletedServerIs404() throws Exception {
        assertThat(image("/banner/" + enc("없는서버") + ".png").statusCode()).isEqualTo(404);
        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE name = '작은서버'").update();
        cache.refresh();
        assertThat(image("/banner/" + enc("작은서버") + ".png").statusCode()).isEqualTo(404);
    }

    @Test
    void freeServersIgnoreStyleAndPremiumServersPickOne() throws Exception {
        String path = "/banner/" + enc("풀잎") + ".png";
        byte[] plain = image(path).body();
        assertThat(image(path + "?style=dark").body()).isEqualTo(plain);
        assertThat(image(path + "?style=accent").body()).isEqualTo(plain);

        setPremium("풀잎");
        byte[] premiumPlain = image(path).body();
        byte[] dark = image(path + "?style=dark").body();
        assertThat(dark).isNotEqualTo(premiumPlain);
        assertThat(image(path + "?style=light").body()).isNotEqualTo(premiumPlain).isNotEqualTo(dark);
        assertThat(image(path + "?style=nope").body()).isEqualTo(premiumPlain); // 모르는 값은 기본
        assertThat(image(path + "?style=dark").statusCode()).isEqualTo(200);
    }

    @Test
    void bannerIsDrawnOncePerServerStylePerRound() throws Exception {
        String path = "/banner/" + enc("풀잎") + ".png";
        int before = banners.renders.get();
        byte[] first = image(path).body();
        image(path);
        image(path + "?style=dark"); // 무료 서버라 기본과 같은 칸
        assertThat(banners.renders.get() - before).isEqualTo(1);

        // 다음 회차에는 새로 그린다 (접속자가 바뀌었을 수 있으므로)
        big.setStatusJson(status(150, WebIntegrationTest.PNG));
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        byte[] next = image(path).body();
        assertThat(banners.renders.get() - before).isEqualTo(2);
        assertThat(next).isNotEqualTo(first);
    }

    @Test
    void busyRendererAnswers503InsteadOfQueueingForever() throws Exception {
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce(); // 새 회차: 아직 그린 배너가 없다
        String path = "/banner/" + enc("풀잎") + ".png";
        banners.renderSlots.acquire(PromoBannerController.RENDER_SLOTS);
        try {
            var busy = image(path);
            assertThat(busy.statusCode()).isEqualTo(503);
            assertThat(busy.headers().firstValue("Retry-After")).contains("5");
            assertThat(busy.headers().firstValue("Cache-Control")).hasValueSatisfying(v -> assertThat(v).contains("no-store"));
        } finally {
            banners.renderSlots.release(PromoBannerController.RENDER_SLOTS);
        }
        // 실패한 요청은 칸을 남기지 않으므로 다음 요청에서 그린다
        assertThat(image(path).statusCode()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- 서버 화면의 홍보 배너 칸

    @Test
    void freeServerPageShowsDefaultBannerAndCodes() throws Exception {
        String html = get("/server/" + enc("풀잎")).body();
        assertThat(html).contains("홍보 배너").contains("data-range-panel=\"banner-default\"")
                .doesNotContain("data-range-panel=\"banner-dark\"")
                .contains("src=\"/banner/%ED%92%80%EC%9E%8E.png\"")
                .contains("유료 서버는 배너 스타일을 고를 수 있습니다");
        // 붙여넣기 코드는 글자로 보인다 (이스케이프됨)
        assertThat(html).contains("&lt;a href=&quot;https://mc-server.info/server/%ED%92%80%EC%9E%8E&quot;&gt;")
                .contains("[url=https://mc-server.info/server/%ED%92%80%EC%9E%8E][img]https://mc-server.info/banner/%ED%92%80%EC%9E%8E.png[/img][/url]")
                .contains("[![풀잎 서버 정보](https://mc-server.info/banner/%ED%92%80%EC%9E%8E.png)]");
        assertThat(html).contains("data-copy=");
    }

    @Test
    void premiumServerPageOffersEveryStyle() throws Exception {
        setPremium("풀잎");
        String html = get("/server/" + enc("풀잎")).body();
        assertThat(html).contains("aria-label=\"배너 스타일\"")
                .contains("data-range-panel=\"banner-default\"").contains("data-range-panel=\"banner-dark\"")
                .contains("data-range-panel=\"banner-light\"").contains("data-range-panel=\"banner-accent\"")
                .contains("src=\"/banner/%ED%92%80%EC%9E%8E.png?style=accent\"")
                .contains("https://mc-server.info/banner/%ED%92%80%EC%9E%8E.png?style=dark")
                .doesNotContain("유료 서버는 배너 스타일을 고를 수 있습니다");
    }

    @Test
    void bannerPanelRendersForEveryKindOfServer() throws Exception {
        setPremium("꺼진서버");
        for (String name : new String[] {"꺼진서버", "새서버", "밴서버", "작은서버"}) {
            var res = get("/server/" + enc(name));
            assertThat(res.statusCode()).as(name).isEqualTo(200);
            assertThat(res.body()).as(name).contains("홍보 배너").contains("/banner/");
        }
    }

    @Test
    void premiumPageListsEverythingPremiumIncludes() throws Exception {
        String html = get("/premium").body();
        assertThat(html).contains("1년").contains("시간대별").contains("순위 추이, 업데이트 효과, 성적표")
                .contains("배너 이미지").contains("디스코드 장애 알림").doesNotContain("\"유료\" 표시")
                .contains("홍보 배너 스타일")
                .contains("소개글·링크는 서버 주인 인증만 하면 무료");
    }

    // ---------------------------------------------------------------- helpers

    private void setPremium(String name) {
        jdbc.sql("UPDATE servers SET premium_until = :t WHERE name = :n")
                .param("t", LocalDateTime.of(2027, 1, 1, 0, 0)).param("n", name).update();
        cache.refresh();
    }

    private long id(String name) {
        return jdbc.sql("SELECT id FROM servers WHERE name = :n").param("n", name).query(Long.class).single();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path).header("Accept", "text/html,*/*;q=0.8").build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<byte[]> image(String path) throws Exception {
        return http.send(request(path).header("Accept", "image/png,*/*;q=0.8").build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private void addServer(String name, int port, boolean banned) {
        jdbc.sql("""
                INSERT INTO servers (name, host, port, banned, created_at) VALUES (:name, '127.0.0.1', :port, :banned, NOW())
                """)
                .param("name", name).param("port", port).param("banned", banned).update();
    }

    private static String status(int players, String favicon) {
        String fav = favicon == null ? "" : ", \"favicon\": \"" + favicon + "\"";
        return """
                {"version": {"name": "Paper 1.21.4", "protocol": 769},
                 "players": {"max": 100, "online": %d},
                 "description": "MOTD"%s}
                """.formatted(players, fav);
    }
}
