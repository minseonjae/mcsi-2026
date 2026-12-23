package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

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

/**
 * 숨겨 둔 순위 추이·업데이트 효과를 켰을 때 (mcsi.show-trends=true). 다시 켤 때까지 깨지지 않게 확인해 둔다.
 * 기본값(숨김)에서 안 보이는지는 WebIntegrationTest 가 본다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "mcsi.collector.enabled=false",
        "mcsi.collector.timeout=PT0.3S",
        "mcsi.show-trends=true"
})
@Import({TestcontainersConfig.class, WebIntegrationTest.ClockConfig.class})
class TrendsIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired CollectorService collector;
    @Autowired SiteCache cache;
    @Autowired JdbcClient jdbc;
    @Autowired MutableClock clock;

    final HttpClient http = HttpClient.newHttpClient();
    FakeMinecraftServer big;
    FakeMinecraftServer small;
    FakeMinecraftServer bannedServer;

    @BeforeEach
    void setUp() throws IOException {
        jdbc.sql("DELETE FROM global_snapshots").update();
        jdbc.sql("DELETE FROM servers").update();
        clock.set(WebIntegrationTest.NOON_KST);
        big = new FakeMinecraftServer(Mode.MODERN, status(120));
        small = new FakeMinecraftServer(Mode.MODERN, status(7));
        bannedServer = new FakeMinecraftServer(Mode.MODERN, status(120));
        addServer("풀잎", big.port(), false);
        addServer("작은서버", small.port(), false);
        addServer("밴서버", bannedServer.port(), true);
        collector.collectOnce();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
    }

    @AfterEach
    void tearDown() throws IOException {
        big.close();
        small.close();
        bannedServer.close();
    }

    @Test
    void serverPageShowsRankTrendAndUpdateEffect() throws Exception {
        WebIntegrationTest.seedAnalytics(jdbc, id("풀잎"));
        cache.refresh();
        String html = page("풀잎").body();

        // 순위 추이: 12-05 는 밴 서버를 빼고 2위, 오늘은 1위. 순위에 없던 날은 끊김(null)
        assertThat(html).contains("순위 추이").contains("data-chart-type=\"rank\"")
                .contains("[2,null,null,1]").contains("최고 1위 (12월 8일, 120명) · 최근 1위 (12월 8일)");
        // 장기 기록, 일별 기록, 순위 추이 모두 1년 기간이 있다
        assertThat(html.split("data-range-panel=\"1y\"", -1).length - 1).isEqualTo(3);

        // 업데이트 효과: 11-20 버전·MOTD 를 함께 바꿈 (서울 21:10). 바뀐 시간(999명)은 빼고 전후 7일 비교
        assertThat(html).contains("업데이트 효과")
                .contains("Paper 1.21.3").contains("<span class=\"mc-w\">이벤트</span>")
                .contains("평균 40명 → 52명").contains("(+30%)").contains("최고 60명 → 80명").contains("(+33%)")
                .contains("11월 20일 21:10 · 전후 7일");
        // 12-07 변경은 그 뒤 기록이 부족하다. 처음 기록된 값과 1분만 쓴 값은 변경으로 보지 않는다
        assertThat(html).contains("Paper 1.21.4-b").contains("비교할 기록 부족")
                .doesNotContain("Paper 1.21.1</span>");
        assertThat(html.split("class=\"effect-line\"", -1).length - 1).isEqualTo(2);

        // 켜도 성적표는 공개 화면에 나오지 않는다
        assertThat(html).doesNotContain("성적표").doesNotContain("report-table");
    }

    @Test
    void trendsRenderForNewOfflineAndBannedServers() throws Exception {
        small.close();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        addServer("새서버", 1, false); // 아직 한 번도 확인 안 됨
        cache.refresh();

        var fresh = page("새서버");
        assertThat(fresh.statusCode()).isEqualTo(200);
        assertThat(fresh.body()).contains("아직 순위 기록이 없습니다.").contains("최근 1년 동안 바뀐 기록이 없습니다.")
                .doesNotContain("data-chart-type=\"rank\"");

        var offline = page("작은서버");
        assertThat(offline.statusCode()).isEqualTo(200);
        assertThat(offline.body()).contains("오프라인").contains("data-chart-type=\"rank\"");

        var banned = page("밴서버");
        assertThat(banned.statusCode()).isEqualTo(200);
        assertThat(banned.body()).contains("순위 제외 서버라 순위 기록이 없습니다.")
                .doesNotContain("data-chart-type=\"rank\"");
    }

    @Test
    void updateToAnEmptyMotdSaysSo() throws Exception {
        long id = id("풀잎");
        WebIntegrationTest.history(jdbc, id, "MOTD", "§b옛 MOTD", "2026-11-01 00:00:00", "2026-11-20 12:00:00");
        WebIntegrationTest.history(jdbc, id, "MOTD", "§a§l", "2026-11-20 12:10:00", "2026-12-01 00:00:00");
        cache.refresh();
        assertThat(page("풀잎").body()).contains("<span class=\"chip\">MOTD</span>").contains("(빈 MOTD)");
    }

    @Test
    void trendsAreBuiltOncePerRound() {
        SiteCache.Snapshot snap = cache.get();
        assertThat(cache.trends(snap, snap.find("풀잎"))).isNotNull().isSameAs(cache.trends(snap, snap.find("풀잎")));
    }

    // ---------------------------------------------------------------- helpers

    private long id(String name) {
        return jdbc.sql("SELECT id FROM servers WHERE name = :n").param("n", name).query(Long.class).single();
    }

    private HttpResponse<String> page(String server) throws Exception {
        URI uri = URI.create("http://localhost:" + port + "/server/" + URLEncoder.encode(server, StandardCharsets.UTF_8));
        return http.send(HttpRequest.newBuilder(uri).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void addServer(String name, int port, boolean banned) {
        jdbc.sql("""
                INSERT INTO servers (name, host, port, banned, created_at) VALUES (:name, '127.0.0.1', :port, :banned, NOW())
                """)
                .param("name", name).param("port", port).param("banned", banned).update();
    }

    private static String status(int players) {
        return """
                {"version": {"name": "Paper 1.21.4", "protocol": 769},
                 "players": {"max": 100, "online": %d}, "description": "MOTD"}
                """.formatted(players);
    }
}
