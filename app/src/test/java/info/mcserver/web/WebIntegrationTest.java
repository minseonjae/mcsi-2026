package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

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

import info.mcserver.MutableClock;
import info.mcserver.TestcontainersConfig;
import info.mcserver.collector.CollectorService;
import info.mcserver.ping.FakeMinecraftServer;
import info.mcserver.ping.FakeMinecraftServer.Mode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "mcsi.collector.enabled=false",
        "mcsi.collector.timeout=PT0.3S"
})
@Import({TestcontainersConfig.class, WebIntegrationTest.ClockConfig.class})
class WebIntegrationTest {

    /** 서울 2026-12-08 12:00 */
    static final Instant NOON_KST = Instant.parse("2026-12-08T03:00:00Z");

    /** 1x1 PNG */
    static final String PNG = "data:image/png;base64,"
            + "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOON_KST);
        }
    }

    @Value("${local.server.port}") int port;
    @Autowired CollectorService collector;
    @Autowired SiteCache cache;
    @Autowired JdbcClient jdbc;
    @Autowired MutableClock clock;
    @Autowired info.mcserver.web.visitor.VisitorCounter visitors;
    @Autowired info.mcserver.McsiProperties props;
    @Autowired SiteQueries queries;

    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    FakeMinecraftServer big;
    FakeMinecraftServer small;
    FakeMinecraftServer bannedServer;

    @BeforeEach
    void setUp() throws IOException {
        jdbc.sql("DELETE FROM global_snapshots").update();
        jdbc.sql("DELETE FROM notices").update();
        jdbc.sql("DELETE FROM servers").update();
        clock.set(NOON_KST);

        big = new FakeMinecraftServer(Mode.MODERN, status(120, "§a§l풀잎 §x§f§f§0§0§a§a서버", PNG));
        small = new FakeMinecraftServer(Mode.MODERN, status(7, "<script>alert('xss')</script>", null));
        addServer("풀잎", "127.0.0.1", big.port());
        addServer("작은서버", "127.0.0.1", small.port());
        bannedServer = new FakeMinecraftServer(Mode.MODERN, status(120, "밴", null));
        addServer("밴서버", "127.0.0.1", bannedServer.port(), true);
        jdbc.sql("INSERT INTO notices (message, active, created_at) VALUES ('점검 안내 <b>', TRUE, NOW())").update();

        collector.collectOnce();                 // 이벤트로 SiteCache 가 갱신된다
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
    void homeShowsTotalsPeaksChartsAndEscapedNotice() throws Exception {
        String html = get("/").body();

        // 밴 서버는 전체 합계에서 빠진다 (120 + 7). 등록된 서버 수에도 들어가지 않는다
        assertThat(html).contains("127명").contains("온라인 2개").doesNotContain("247명").doesNotContain("온라인 3개");
        assertThat(html).contains("역대 최고").contains("2026-12-08 12:00:00");
        // 주인이 쓴 버전 글자 대신 프로토콜(769) 기준 공식 버전 이름
        assertThat(html).contains("data-chart=").contains("1.21.4").doesNotContain("Paper 1.21.4");
        assertThat(html).contains("점검 안내 &lt;b&gt;").doesNotContain("점검 안내 <b>");
        // 정적 파일 주소에 내용 해시가 붙는다
        assertThat(html).containsPattern("/css/site-[0-9a-f]{32}\\.css");
        assertThat(html).containsPattern("/vendor/chart\\.umd\\.min-[0-9a-f]{32}\\.js");
    }

    @Test
    void serverPageRendersMotdSafely() throws Exception {
        String html = get("/server/" + enc("풀잎")).body();
        assertThat(html).contains("풀잎 서버 정보").contains("온라인").contains("120 / 100");
        assertThat(html).contains("Paper 1.21.4").contains("1.21.4 (769)"); // 상세 화면엔 둘 다
        // 한글은 .mc-w 로 감싼다 (75% 크기, 게임처럼 영문의 1.5배 너비)
        assertThat(html).contains("<span class=\"mc-l\" style=\"color:#55ff55\"><span class=\"mc-w\">풀잎</span> </span>");
        assertThat(html).contains("style=\"color:#ff00aa\"><span class=\"mc-w\">서버</span></span>");
        // 게임 서버 목록처럼 줄을 나눈 MOTD 상자: 서버 정보와 MOTD 기록 둘 다
        assertThat(html).contains("<div class=\"motd mb-3\"><span class=\"motd-text\"><span class=\"mc-l\"");
        assertThat(html).contains("<div class=\"motd\"><span class=\"motd-text\"><span class=\"mc-l\"");
        assertThat(html).contains("/icon/");

        String xss = get("/server/" + enc("작은서버")).body();
        assertThat(xss).contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;").doesNotContain("<script>alert");
    }

    @Test
    void serverPageShowsLongTermGraphAndHistory() throws Exception {
        String html = get("/server/" + enc("풀잎")).body();
        assertThat(html).contains("장기 기록").contains("data-chart-type=\"series\"");
        assertThat(html).contains("버전 기록").contains("Paper 1.21.4").contains("MOTD 기록");
        // 모든 서버가 1년까지 본다. 잠긴 버튼은 없다
        assertThat(html).contains("data-range-panel=\"7d\"").contains("data-range-panel=\"30d\"")
                .contains("data-range-panel=\"1y\"").contains("(최근 365일)").doesNotContain(" disabled");
    }

    /** 유료 구분을 없앴다: 안내 화면과 표시가 없고, DB 에 남은 유료 날짜는 화면을 바꾸지 않는다 */
    @Test
    void thereIsNoPaidTier() throws Exception {
        assertThat(get("/premium").statusCode()).isEqualTo(404);
        String path = "/server/" + enc("풀잎");
        String before = get(path).body();
        for (String html : java.util.List.of(before, get("/").body(), get("/rank/players").body(),
                get("/terms").body(), get("/privacy").body(), get("/login").body(), get("/sitemap.xml").body())) {
            assertThat(html).doesNotContain("유료").doesNotContain("무료").doesNotContain("premium");
        }

        jdbc.sql("UPDATE servers SET premium_until = :t WHERE name = '풀잎'")
                .param("t", java.time.LocalDateTime.of(2027, 1, 1, 0, 0)).update();
        cache.refresh();
        assertThat(get(path).body()).isEqualTo(before);
    }

    @Test
    void serverPageShowsExtraStatsFromSeededHistory() throws Exception {
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        // 월요일 서울 21시(UTC 12시) 한 시간 내내 300명, 응답 40ms
        jdbc.sql("""
                INSERT INTO hourly_stats (server_id, hour_at, checks, online_checks, players_sum, players_max, ping_sum, ping_checks)
                VALUES (:id, '2026-12-07 12:00:00', 60, 60, 18000, 320, 2400, 60)
                """).param("id", id).update();
        // 12-06 09:00(서울) 한 번 놓친 핑은 장애가 아니다. 12-07 09:00~09:03(서울) 3번 연속 오프라인은 장애
        snapshot(id, "2026-12-06 00:00:00", false);
        snapshot(id, "2026-12-06 00:01:00", true);
        snapshot(id, "2026-12-07 00:00:00", false);
        snapshot(id, "2026-12-07 00:01:00", false);
        snapshot(id, "2026-12-07 00:02:00", false);
        snapshot(id, "2026-12-07 00:03:00", true);
        jdbc.sql("""
                INSERT INTO daily_stats (server_id, stat_date, peak_players, peak_at, checks, online_checks)
                VALUES (:id, '2026-12-05', 52, '2026-12-05 12:14:00', 1440, 1440)
                """).param("id", id).update();
        cache.refresh();

        String html = get("/server/" + enc("풀잎")).body();
        // 요약 숫자: 평균 (2*120 + 60*300) / 62 = 294.2, 붐비는 시간 21시
        assertThat(html).contains("평균 접속자").contains("294명").contains("최근 7일 · 온라인일 때");
        assertThat(html).contains("21시대").contains("평균 300명");
        // 마지막 장애가 끝난 12-07 00:03Z 부터 지금(12-08 03:01Z)까지 1일 2시간 58분
        assertThat(html).contains("1일 2시간").contains("마지막 장애 이후");
        assertThat(html).contains("<div class=\"tile-value\">1회</div>").contains("최근 7일 · 총 3분");
        assertThat(html).contains("<div class=\"tile-value\">1위</div>").contains("온라인 2개 중");

        // 요일별 최고: 토요일 12-05 52명(서울 21:14), 화요일 오늘 120명(12:00)이 가장 많음. 막대 길이는 클래스로만
        assertThat(html).contains("요일별 접속자").contains("최근 4주 · 하루 최고 접속자 기준")
                .contains("<span class=\"wd-num\">52명</span>").contains("12월 5일 (토) 21:14")
                .contains("<span class=\"wd-num\">120명</span>").contains("12월 8일 (화) 12:00")
                .contains("wd-bar wd-bar-20").contains("wd-bar wd-bar-9")
                .contains("<span class=\"wd-none\">기록 없음</span>")
                .doesNotContain("class=\"wd-bar wd-bar-20\" style=");
        // 강조는 가장 많은 화요일 한 줄만, 화면낭독기용 표시도 함께
        assertThat(html.split("class=\"wd-row wd-top\"", -1)).hasSize(2);
        assertThat(html).containsPattern("class=\"wd-row wd-top\">\\s*<span class=\"wd-day\">화</span>")
                .contains("<span class=\"wd-num\">120명</span><span class=\"visually-hidden\"> (가장 많음)</span>")
                .contains("<ol class=\"wd-list\" role=\"list\">");
        // 시간대별 히트맵. 칸 색은 클래스로만 (style 속성 없음)
        assertThat(html).contains("data-range=\"weekday\"").contains("data-range-panel=\"hourly\" hidden")
                .contains("data-range=\"hourly\" aria-pressed=\"false\">시간대별</button>")
                .contains("최근 4주 · 온라인일 때 평균").contains("title=\"월 21시 · 평균 300명\"")
                .contains("heat-5").contains("heat-none").contains("role=\"img\"")
                .contains("가장 붐비는 때는 월요일 21시");
        assertThat(html).doesNotContain("class=\"heat-cell heat-5\" style=");

        // 일별 기록: 첫 기록(12-05)부터, 기록 없는 12-06 은 빈칸
        assertThat(html).contains("일별 최고 접속자·가동률").contains("data-chart-type=\"bars\"")
                .contains("12월 5일 가동률 100.0%").contains("12월 6일 기록 없음").contains("up-good");

        // 응답 속도와 장애 기록
        assertThat(html).contains("응답 속도").contains("data-chart-type=\"ping\"");
        assertThat(html).contains("장애 기록").contains("12월 7일 09:00 ~ 12월 7일 09:03").contains("<span>3분</span>")
                .doesNotContain("12월 6일 09:00 ~");
    }

    @Test
    void serverPageShowsOngoingOutageForOfflineServer() throws Exception {
        small.close();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();

        String html = get("/server/" + enc("작은서버")).body();
        assertThat(html).contains("오프라인").contains("2분째");
        assertThat(html).contains("진행 중").contains("온라인일 때만 순위에 듭니다");
        // "진행 중" 은 칩 한 번만, 시각 줄은 시작만
        assertThat(html).contains("12월 8일 12:02 ~</div>").doesNotContain("~ 진행 중");
    }

    @Test
    void outageQueryFindsRunsOfTwoOrMoreOfflineChecks() {
        long leaf = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        // 딱 2번 연속 오프라인 → 장애 1개, 끝은 다시 온라인이 된 확인
        snapshot(leaf, "2026-12-01 00:00:00", false);
        snapshot(leaf, "2026-12-01 00:01:00", false);
        snapshot(leaf, "2026-12-01 00:02:00", true);
        // 온라인 한 번으로 나뉜 두 장애는 합치지 않는다
        snapshot(leaf, "2026-12-02 00:00:00", false);
        snapshot(leaf, "2026-12-02 00:01:00", false);
        snapshot(leaf, "2026-12-02 00:02:00", true);
        snapshot(leaf, "2026-12-02 00:03:00", false);
        snapshot(leaf, "2026-12-02 00:04:00", false);
        snapshot(leaf, "2026-12-02 00:05:00", true);
        // 한 번 놓친 핑은 장애가 아니다
        snapshot(leaf, "2026-12-03 00:00:00", false);
        snapshot(leaf, "2026-12-03 00:01:00", true);

        var outages = queries.outagesSince(leaf, NOW_KST_MINUS_30D);
        assertThat(outages).containsExactly(
                new SiteQueries.Outage(utc("2026-12-02T00:03:00Z"), utc("2026-12-02T00:05:00Z")),
                new SiteQueries.Outage(utc("2026-12-02T00:00:00Z"), utc("2026-12-02T00:02:00Z")),
                new SiteQueries.Outage(utc("2026-12-01T00:00:00Z"), utc("2026-12-01T00:02:00Z")));

        // 끝에 이어지는 오프라인은 진행 중 (end == null)
        long small = jdbc.sql("SELECT id FROM servers WHERE name = '작은서버'").query(Long.class).single();
        snapshot(small, "2026-12-08 03:02:00", false);
        snapshot(small, "2026-12-08 03:03:00", false);
        assertThat(queries.outagesSince(small, NOW_KST_MINUS_30D))
                .containsExactly(new SiteQueries.Outage(utc("2026-12-08T03:02:00Z"), null));
        // 찾는 구간 첫 확인부터 오프라인이면 그 전부터 이어진 장애 (시작을 모름)
        assertThat(queries.outagesSince(small, utc("2026-12-08T03:02:00Z")))
                .containsExactly(new SiteQueries.Outage(utc("2026-12-08T03:02:00Z"), null, true));
        // from 에 1ms 아래 자리가 있어도 (실제 시각은 늘 그렇다) from 앞의 확인을 첫 확인으로 잘못 보지 않는다
        snapshot(small, "2026-12-08 03:04:00", false);
        assertThat(queries.outagesSince(small, utc("2026-12-08T03:02:00.000456Z")))
                .containsExactly(new SiteQueries.Outage(utc("2026-12-08T03:03:00Z"), null, true));
    }

    /** 30일치 1분 기록도 금방 읽어야 한다. 예전에는 줄 수의 제곱으로 느려져서, 14일치가 쌓였을 때 서버 화면이 9초 걸렸다 (30일치면 45초) */
    @Test
    void outageQueryStaysFastWithThirtyDaysOfRecords() {
        long leaf = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        // 2026-11-08 03:01 부터 1분마다 43,000줄. 10,000분마다 3번 연속 오프라인
        jdbc.sql("""
                INSERT INTO snapshots (server_id, checked_at, online)
                SELECT :id, '2026-11-08 03:00:00' + INTERVAL seq MINUTE, seq % 10000 >= 3 FROM seq_1_to_43000
                """).param("id", leaf).update();

        var outages = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> queries.outagesSince(leaf, NOW_KST_MINUS_30D));

        assertThat(outages).hasSize(5);
        assertThat(outages.getFirst()).isEqualTo(new SiteQueries.Outage(utc("2026-12-05T21:40:00Z"), utc("2026-12-05T21:43:00Z")));
        // 찾는 구간의 첫 두 확인부터 오프라인 → 그 전부터 이어진 장애일 수 있어 시작을 모른다
        assertThat(outages.getLast()).isEqualTo(new SiteQueries.Outage(utc("2026-11-08T03:01:00Z"), utc("2026-11-08T03:03:00Z"), true));
    }

    @Test
    void outageCacheFindsNewOutagesAfterCachedScan() throws Exception {
        long leaf = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        snapshot(leaf, "2026-12-07 00:00:00", false);
        snapshot(leaf, "2026-12-07 00:01:00", false);
        snapshot(leaf, "2026-12-07 00:02:00", true);
        assertThat(get("/server/" + enc("풀잎")).body()).contains("12월 7일 09:00 ~ 12월 7일 09:02")
                .doesNotContain("12월 8일 12:02");

        // 다음 회차들: 끝난 장애는 그대로 두고, 마지막 온라인 확인 이후만 다시 찾는다
        snapshot(leaf, "2026-12-08 03:02:00", false);
        snapshot(leaf, "2026-12-08 03:03:00", false);
        snapshot(leaf, "2026-12-08 03:04:00", true);
        clock.set(Instant.parse("2026-12-08T03:05:00Z"));
        cache.refresh();
        assertThat(get("/server/" + enc("풀잎")).body())
                .contains("12월 8일 12:02 ~ 12월 8일 12:04").contains("12월 7일 09:00 ~ 12월 7일 09:02")
                .contains("<div class=\"tile-value\">2회</div>");
    }

    @Test
    void statsFromAnOlderRoundDoNotFillTheNewRound() throws Exception {
        SiteCache.Snapshot before = cache.get();
        ServerView smallBefore = before.find("작은서버");
        assertThat(smallBefore.online()).isTrue();

        small.close();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce(); // 새 회차: 작은서버 오프라인
        SiteCache.Snapshot after = cache.get();

        // 옛 회차를 읽은 요청이 늦게 계산해도, 그 값은 그 요청에만 쓰인다
        assertThat(cache.serverStats(before, smallBefore).rank().rank()).isEqualTo(2);
        var fresh = cache.serverStats(after, after.find("작은서버"));
        assertThat(fresh.rank().rank()).isNull();
        assertThat(fresh.rank().note()).isEqualTo("온라인일 때만 순위에 듭니다");
        assertThat(fresh.streak().kind()).isEqualTo(ServerStats.StreakKind.DOWN);
    }

    @Test
    void serverPageStatsHandleNewAndBannedServers() throws Exception {
        addServer("새서버", "127.0.0.1", 1, false);
        cache.refresh();
        var res = get("/server/" + enc("새서버"));
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("요일별 접속자").contains("일별 최고 접속자·가동률").contains("장애 기록")
                .contains("아직 기록이 없습니다.").contains("확인 전").doesNotContain("data-chart-type=\"bars\"")
                .doesNotContain("data-chart-type=\"ping\"");

        assertThat(get("/server/" + enc("밴서버")).body()).contains("순위 제외 서버");
    }

    @Test
    void everyServerShowsAYearOfRecords() throws Exception {
        for (String name : new String[] {"풀잎", "작은서버", "밴서버"}) {
            String html = get("/server/" + enc(name)).body();
            assertThat(html).as(name).contains("최근 4주").contains("(최근 30일)");
            // 장기 기록과 일별 기록 모두 1년 기간이 열린다
            assertThat(html.split("data-range-panel=\"1y\"", -1).length - 1).as(name).isEqualTo(2);
            assertThat(html).as(name).contains("최근 30일 동안 장애가 없었습니다.");
        }
        // 버튼만이 아니라 몇 달 전 기록이 실제로 나온다
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '작은서버'").query(Long.class).single();
        hourly(jdbc, id, Instant.parse("2026-03-01T12:00:00Z"), 33, 44);
        daily(jdbc, id, "2026-03-01", 44, "2026-03-01 12:30:00");
        history(jdbc, id, "VERSION", "Paper 1.20.1", "2026-02-01 00:00:00", "2026-03-01 13:00:00");
        history(jdbc, id, "MOTD", "spring season", "2026-02-01 00:00:00", "2026-03-01 13:00:00");
        cache.refresh();
        assertThat(get("/server/" + enc("작은서버")).body()).contains("26.03.01").contains("3월 1일 가동률 100.0%")
                .contains("Paper 1.20.1").contains("spring season");
    }

    @Test
    void outageOfAServerNeverSeenOnlineHasAnUnknownStart() throws Exception {
        addServer("늘꺼짐", "127.0.0.1", 1, false);
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(1));
            collector.collectOnce();
        }
        // 첫 확인(12:02)부터 꺼져 있었으므로 그때 꺼진 것이 아니라 그 전부터 꺼져 있던 것
        assertThat(get("/server/" + enc("늘꺼짐")).body()).contains("온라인 기록 없음")
                .contains("<span>2분 이상</span>").contains("12월 8일 12:02 이전부터 ~</div>");
        // 온라인인 적이 있는 서버는 꺼진 시각을 안다
        small.close();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        assertThat(get("/server/" + enc("작은서버")).body()).contains("12월 8일 12:05 ~</div>").doesNotContain("이전부터");
    }

    @Test
    void longOutageListSaysHowManyWereLeftOut() throws Exception {
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        for (int day = 10; day <= 21; day++) { // 12일 동안 하루 한 번, 2분씩
            snapshot(id, "2026-11-" + day + " 19:00:00", false);
            snapshot(id, "2026-11-" + day + " 19:01:00", false);
            snapshot(id, "2026-11-" + day + " 19:02:00", true);
        }
        cache.refresh();
        String html = get("/server/" + enc("풀잎")).body();
        assertThat(html).contains("(최근 30일 · 12건 중 최근 10건)")
                .contains("11월 22일 04:00 ~").contains("11월 13일 04:00 ~").doesNotContain("11월 12일 04:00 ~");
        assertThat(get("/server/" + enc("작은서버")).body()).contains("(최근 30일)</span>").doesNotContain("건 중 최근");
    }

    @Test
    void recordsOlderThanAWeekAreShown() throws Exception {
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        seedOlderThanAWeek(id);
        cache.refresh();
        String html = get("/server/" + enc("풀잎")).body();
        // 20일 전(수요일 서울 21시) 히트맵 칸, 15일 전 장애가 4주·30일 기간 안에 보인다
        assertThat(html).contains("title=\"수 21시 · 평균 250명\"")
                .contains("11월 23일 09:00 ~ 11월 23일 09:02");
        // 20일 전 수요일 하루 최고도 4주 요일별 기록에 들어간다
        assertThat(html).contains("<span class=\"wd-num\">260명</span>").contains("11월 18일 (수) 21:30");
        // 요약 숫자는 그대로 최근 7일: 20일 전의 250명은 평균과 붐비는 시간에 들어가지 않는다
        var stats = cache.serverStats(cache.get(), cache.get().find("풀잎"));
        assertThat(stats.avgPlayers()).isEqualTo(120.0);
        assertThat(stats.busyHour().hour()).isEqualTo(12);
        assertThat(stats.week().count()).isZero();
    }

    // ---------------------------------------------------------------- 성적표 (주인만), 숨겨 둔 순위 추이·업데이트 효과

    @Test
    void publicPageHasNoReportCardOrHiddenTrends() throws Exception {
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        seedAnalytics(jdbc, id);
        cache.refresh();
        assertThat(cache.trends(cache.get(), cache.get().find("풀잎"))).isNull(); // 숨긴 동안에는 계산도 하지 않는다

        String html = get("/server/" + enc("풀잎")).body();
        assertThat(html).doesNotContain("성적표").doesNotContain("report-table").doesNotContain("class=\"chg")
                .doesNotContain("data-range=\"week\"").doesNotContain("최고 순위").doesNotContain("계단");
        assertThat(html).doesNotContain("순위 추이").doesNotContain("업데이트 효과")
                .doesNotContain("data-chart-type=\"rank\"").doesNotContain("effect-line").doesNotContain("40명 → 52명");
    }

    @Test
    void reportCardComparesThisWeekAndMonthWithTheLast() {
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        seedAnalytics(jdbc, id);
        cache.refresh();
        var reports = cache.reports(cache.get(), cache.get().find("풀잎"));

        // 지난 주(11-30~12-06) 대 이번 주(12-07~오늘)
        assertThat(reports).extracting(ReportCard::key).containsExactly("week", "month");
        assertThat(reports.get(0).note()).isEqualTo("지난 주 11월 30일~12월 6일 · 이번 주 12월 7일~오늘 (7일 중 2일째)");
        assertThat(reports.get(0).rows()).containsExactly(
                new ReportCard.Compare("평균 접속자", "50명", "120명", "+140%", ReportCard.GOOD),
                new ReportCard.Compare("최고 접속자", "52명", "120명", "+131%", ReportCard.GOOD),
                new ReportCard.Compare("가동률", "100.0%", "100.0%", "0%p", ""),
                new ReportCard.Compare("최고 순위", "2위", "1위", "1계단 상승", ReportCard.GOOD));
        // 지난 달 1일부터의 기록까지 읽는다: 11월은 40·52명 30시간씩과 바뀐 시간 999명, 최고 순위 기록은 없음
        assertThat(reports.get(1).note()).isEqualTo("지난 달 11월 1일~11월 30일 · 이번 달 12월 1일~오늘 (31일 중 8일째)");
        assertThat(reports.get(1).rows().get(0).before()).isEqualTo("62명");
        assertThat(reports.get(1).rows().get(3)).isEqualTo(new ReportCard.Compare("최고 순위", "-", "1위", "-", ""));
    }

    @Test
    void reportCardIsReadyForNewOfflineAndBannedServers() throws Exception {
        small.close();
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        addServer("새서버", "127.0.0.1", 1, false); // 아직 한 번도 확인 안 됨
        cache.refresh();
        SiteCache.Snapshot snap = cache.get();
        assertThat(cache.reports(snap, snap.find("새서버"))).allSatisfy(r -> assertThat(r.rows())
                .extracting(ReportCard.Compare::after).containsOnly("-"));
        assertThat(cache.reports(snap, snap.find("작은서버")).get(0).rows().get(1).after()).isEqualTo("7명");
        // 밴 서버는 순위에 없다
        assertThat(cache.reports(snap, snap.find("밴서버")).get(0).rows())
                .contains(new ReportCard.Compare("최고 순위", "-", "-", "-", ""))
                .contains(new ReportCard.Compare("최고 접속자", "-", "120명", "-", ""));
    }

    @Test
    void reportCardIsBuiltOncePerRound() throws Exception {
        SiteCache.Snapshot snap = cache.get();
        var first = cache.reports(snap, snap.find("풀잎"));
        assertThat(cache.reports(snap, snap.find("풀잎"))).isSameAs(first);
        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();
        SiteCache.Snapshot next = cache.get();
        assertThat(cache.reports(next, next.find("풀잎"))).isNotSameAs(first);
        // 옛 회차를 읽은 요청은 새 회차 칸을 채우지 않는다
        assertThat(cache.reports(snap, snap.find("풀잎"))).isNotSameAs(cache.reports(next, next.find("풀잎")));
    }

    @Test
    void dailyRanksFollowPeakRankingRules() {
        long leaf = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        long small = jdbc.sql("SELECT id FROM servers WHERE name = '작은서버'").query(Long.class).single();
        long banned = jdbc.sql("SELECT id FROM servers WHERE name = '밴서버'").query(Long.class).single();
        addServer("지운서버", "127.0.0.2", 25565, false);
        long deleted = jdbc.sql("SELECT id FROM servers WHERE name = '지운서버'").query(Long.class).single();
        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE id = :id").param("id", deleted).update();
        // 12-01: 같은 50명이면 먼저 달성한 서버가 위. 밴·삭제 서버와 0명 서버는 순위에 없다
        daily(jdbc, leaf, "2026-12-01", 50, "2026-12-01 10:00:00");
        daily(jdbc, small, "2026-12-01", 50, "2026-12-01 09:00:00");
        daily(jdbc, banned, "2026-12-01", 900, "2026-12-01 09:00:00");
        daily(jdbc, deleted, "2026-12-01", 800, "2026-12-01 09:00:00");
        // 12-02: 풀잎은 0명이라 순위 없음
        daily(jdbc, leaf, "2026-12-02", 0, null);
        daily(jdbc, small, "2026-12-02", 3, "2026-12-02 09:00:00");

        assertThat(queries.dailyRanks(leaf, java.time.LocalDate.of(2026, 12, 1))).containsExactly(
                new SiteQueries.DayRank(java.time.LocalDate.of(2026, 12, 1), 2, 50, 2),
                new SiteQueries.DayRank(java.time.LocalDate.of(2026, 12, 8), 1, 120, 2));
        assertThat(queries.dailyRanks(small, java.time.LocalDate.of(2026, 12, 2))).extracting(SiteQueries.DayRank::rank)
                .containsExactly(1, 2);
        assertThat(queries.dailyRanks(banned, java.time.LocalDate.of(2026, 12, 1))).isEmpty();
    }

    @Test
    void historyChangesSkipFirstValueAndShortLivedValues() {
        long leaf = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        seedAnalytics(jdbc, leaf);
        var changes = queries.historyChanges(leaf, Instant.parse("2025-12-08T00:00:00Z"), 10);
        assertThat(changes).extracting(SiteQueries.HistoryChange::value)
                .containsExactly("Paper 1.21.4-b", "Paper 1.21.3", "§e11월 이벤트");
        assertThat(queries.historyChanges(leaf, Instant.parse("2026-12-01T00:00:00Z"), 10))
                .extracting(SiteQueries.HistoryChange::value).containsExactly("Paper 1.21.4-b");
    }

    @Test
    void dailyRanksBreakTiesByNameLikeTheRankingPage() {
        long leaf = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        long small = jdbc.sql("SELECT id FROM servers WHERE name = '작은서버'").query(Long.class).single();
        // 같은 회차에 같은 최고값: 공동 순위 없이 이름순 (순위 화면과 같게). '작은서버' < '풀잎'
        daily(jdbc, leaf, "2026-12-03", 70, "2026-12-03 10:00:00");
        daily(jdbc, small, "2026-12-03", 70, "2026-12-03 10:00:00");
        assertThat(queries.dailyRanks(small, java.time.LocalDate.of(2026, 12, 3))).first()
                .isEqualTo(new SiteQueries.DayRank(java.time.LocalDate.of(2026, 12, 3), 1, 70, 2));
        assertThat(queries.dailyRanks(leaf, java.time.LocalDate.of(2026, 12, 3))).first()
                .isEqualTo(new SiteQueries.DayRank(java.time.LocalDate.of(2026, 12, 3), 2, 70, 2));
    }

    @Test
    void recurringMotdsAreNotUpdates() {
        long leaf = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        // 돌아가며 바뀌는 MOTD: A, B 가 이틀 동안 번갈아 나온다 (값마다 한 줄이라 처음·마지막 본 때만 남음)
        history(jdbc, leaf, "MOTD", "§a공지 A", "2026-12-05 00:00:00", "2026-12-07 23:00:00");
        history(jdbc, leaf, "MOTD", "§b공지 B", "2026-12-05 00:01:00", "2026-12-07 23:01:00");
        // 접속자 수가 든 MOTD: 같은 숫자가 몇 시간 뒤 다시 나온다
        history(jdbc, leaf, "MOTD", "§e접속자 41명", "2026-12-06 00:00:00", "2026-12-07 22:00:00");
        // 진짜 버전 변경 하나: 옛 값은 바뀐 뒤 다시 나오지 않는다
        history(jdbc, leaf, "VERSION", "Paper 1.21.1", "2026-12-01 00:00:00", "2026-12-04 00:00:00");
        history(jdbc, leaf, "VERSION", "Paper 1.21.3", "2026-12-04 00:01:00", "2026-12-07 00:00:00");
        assertThat(queries.historyChanges(leaf, Instant.parse("2026-12-01T00:00:00Z"), 10))
                .extracting(SiteQueries.HistoryChange::value).containsExactly("Paper 1.21.3");
    }

    /**
     * 성적표, 순위 추이, 업데이트 효과용 기록 (지금: 서울 12-08 12:01). TrendsIntegrationTest 도 쓴다.
     * 버전: 1.21.1(처음 값) → 11-20 12:30Z 1.21.3 → 12-07 00:00Z 1.21.4-b → 12-08 1.21.4(setUp, 1분만 씀).
     * MOTD: 옛 MOTD(처음 값) → 11-20 12:10Z "11월 이벤트" → 12-08 setUp 값(1분만 씀).
     * 시간별: 11-19 부터 30시간 평균 40·최고 60, 바뀐 시간 999명, 11-21 부터 30시간 평균 52·최고 80, 12-05 한 시간 50명.
     * 날짜별: 12-05 풀잎 52명(2위), 작은서버 80명, 밴서버 500명.
     */
    static void seedAnalytics(JdbcClient jdbc, long id) {
        history(jdbc, id, "VERSION", "Paper 1.21.1", "2026-11-01 00:00:00", "2026-11-20 12:00:00");
        history(jdbc, id, "VERSION", "Paper 1.21.3", "2026-11-20 12:30:00", "2026-12-07 00:00:00");
        history(jdbc, id, "VERSION", "Paper 1.21.4-b", "2026-12-07 00:00:00", "2026-12-07 05:00:00");
        history(jdbc, id, "MOTD", "§b옛 MOTD", "2026-11-01 00:00:00", "2026-11-20 12:00:00");
        history(jdbc, id, "MOTD", "§e11월 이벤트", "2026-11-20 12:10:00", "2026-12-01 00:00:00");
        for (int i = 0; i < 30; i++) {
            hourly(jdbc, id, Instant.parse("2026-11-19T00:00:00Z").plus(Duration.ofHours(i)), 40, 60);
            hourly(jdbc, id, Instant.parse("2026-11-21T00:00:00Z").plus(Duration.ofHours(i)), 52, 80);
        }
        hourly(jdbc, id, Instant.parse("2026-11-20T12:00:00Z"), 999, 999);
        hourly(jdbc, id, Instant.parse("2026-12-05T12:00:00Z"), 50, 52);
        daily(jdbc, id, "2026-12-05", 52, "2026-12-05 12:14:00");
        daily(jdbc, jdbc.sql("SELECT id FROM servers WHERE name = '작은서버'").query(Long.class).single(),
                "2026-12-05", 80, "2026-12-05 10:00:00");
        daily(jdbc, jdbc.sql("SELECT id FROM servers WHERE name = '밴서버'").query(Long.class).single(),
                "2026-12-05", 500, "2026-12-05 10:00:00");
    }

    static void history(JdbcClient jdbc, long id, String kind, String value, String first, String last) {
        jdbc.sql("""
                INSERT INTO server_history (server_id, kind, value_hash, value, first_seen, last_seen)
                VALUES (:id, :kind, UNHEX(SHA2(:value, 256)), :value, :first, :last)
                """).param("id", id).param("kind", kind).param("value", value)
                .param("first", first).param("last", last).update();
    }

    /** 한 시간 내내(60번) 온라인, 평균 avg 명 */
    static void hourly(JdbcClient jdbc, long id, Instant hour, int avg, int max) {
        jdbc.sql("""
                INSERT INTO hourly_stats (server_id, hour_at, checks, online_checks, players_sum, players_max, ping_sum, ping_checks)
                VALUES (:id, :at, 60, 60, :sum, :max, 0, 0)
                """).param("id", id).param("at", java.time.LocalDateTime.ofInstant(hour, java.time.ZoneOffset.UTC))
                .param("sum", 60L * avg).param("max", max).update();
    }

    static void daily(JdbcClient jdbc, long id, String date, int peak, String peakAt) {
        jdbc.sql("""
                INSERT INTO daily_stats (server_id, stat_date, peak_players, peak_at, checks, online_checks)
                VALUES (:id, :d, :peak, :at, 1440, 1440)
                """).param("id", id).param("d", date).param("peak", peak).param("at", peakAt).update();
    }

    /** 2026-11-18 12:00Z(수 서울 21시) 한 시간 평균 250명·그날 최고 260명(서울 21:30), 2026-11-23 00:00Z 부터 2분 장애 */
    private void seedOlderThanAWeek(long id) {
        jdbc.sql("""
                INSERT INTO hourly_stats (server_id, hour_at, checks, online_checks, players_sum, players_max, ping_sum, ping_checks)
                VALUES (:id, '2026-11-18 12:00:00', 60, 60, 15000, 260, 2400, 60)
                """).param("id", id).update();
        jdbc.sql("""
                INSERT INTO daily_stats (server_id, stat_date, peak_players, peak_at, checks, online_checks)
                VALUES (:id, '2026-11-18', 260, '2026-11-18 12:30:00', 1440, 1440)
                """).param("id", id).update();
        snapshot(id, "2026-11-23 00:00:00", false);
        snapshot(id, "2026-11-23 00:01:00", false);
        snapshot(id, "2026-11-23 00:02:00", true);
    }

    @Test
    void serverNameLookupIgnoresCaseAndUnknownIs404() throws Exception {
        jdbc.sql("UPDATE servers SET name = 'LeafServer' WHERE name = '풀잎'").update();
        cache.refresh();
        assertThat(get("/server/leafserver").statusCode()).isEqualTo(200);
        assertThat(get("/server/" + enc("없는서버")).statusCode()).isEqualTo(404);
    }

    @Test
    void decomposedHangulNamesMatchTypedNames() throws Exception {
        // 옛 데이터는 macOS 파일 이름에서 와서 자모 분리형(NFD)으로 저장돼 있다
        String nfd = java.text.Normalizer.normalize("블러디", java.text.Normalizer.Form.NFD);
        jdbc.sql("UPDATE servers SET name = :n WHERE name = '작은서버'").param("n", nfd).update();
        cache.refresh();
        assertThat(get("/server/" + enc("블러디")).statusCode()).isEqualTo(200);
        String search = get("/search?q=" + enc("블러")).body();
        assertThat(search).contains("127.0.0.1:" + small.port());
        // 화면의 링크는 조합형(NFC) 주소
        assertThat(search).contains("/server/" + enc("블러디")).doesNotContain(enc(nfd));
        // 분리형으로 검색해도 찾는다
        assertThat(get("/search?q=" + enc(java.text.Normalizer.normalize("블러", java.text.Normalizer.Form.NFD))).body())
                .contains("127.0.0.1:" + small.port());
        // 분리형 옛 링크는 조합형 주소로 영구 이동
        assertRedirect("/server/" + enc(nfd), "/server/" + enc("블러디"));
    }

    @Test
    void serverPageHasCanonicalUrl() throws Exception {
        assertThat(get("/server/" + enc("풀잎")).body()).contains("https://mc-server.info/server/" + enc("풀잎"));
        jdbc.sql("UPDATE servers SET name = 'LeafServer' WHERE name = '풀잎'").update();
        cache.refresh();
        // 대소문자를 다르게 들어와도 대표 주소는 등록된 이름
        assertThat(get("/server/leafserver").body()).contains("https://mc-server.info/server/LeafServer\"");
    }

    @Test
    void trailingSlashRedirectsToPathWithoutIt() throws Exception {
        assertRedirect("/rank/", "/rank");
        assertRedirect("/rank/players/?page=2", "/rank/players?page=2");
        assertRedirect("/server/" + enc("풀잎") + "/", "/server/" + enc("풀잎"));
        assertThat(get("/").statusCode()).isEqualTo(200);
    }

    @Test
    void errorPageKeepsLoginButtonAndCollectorStatus() throws Exception {
        var res = get("/server/" + enc("없는서버"));
        assertThat(res.statusCode()).isEqualTo(404);
        assertThat(res.body()).contains("href=\"/login\"").contains("수집 중");
    }

    @Test
    void rankingsExcludeBannedServers() throws Exception {
        String html = get("/rank/players").body();
        // 이름이 "서버"로 끝나면 " 서버"를 또 붙이지 않는다
        assertThat(html).contains("풀잎 서버").contains("작은서버").doesNotContain("작은서버 서버").doesNotContain("밴서버");
        assertThat(html.indexOf("풀잎 서버")).isLessThan(html.indexOf("작은서버"));

        String peak = get("/rank/peak/today").body();
        assertThat(peak).contains("120명").contains("7명");
        assertThat(get("/rank/peak/all").statusCode()).isEqualTo(200);
        assertThat(get("/rank/peak/yesterday").body()).contains("해당 페이지에 대한 데이터가 없습니다!");
        assertThat(get("/rank/peak/nope").statusCode()).isEqualTo(404);
        assertThat(get("/rank/players?page=abc").statusCode()).isEqualTo(400);
    }

    @Test
    void searchByNameOrAddress() throws Exception {
        assertThat(get("/search?q=" + enc("풀")).body()).contains("풀잎 서버 - 127.0.0.1:");
        assertThat(get("/search?q=127.0.0").body()).contains("풀잎 서버").contains("작은서버 - 127.0.0.1:");
        assertThat(get("/search?q=zzz").body()).contains("검색한 내용에 대한 결과가 없습니다!");
        assertThat(get("/search").body()).contains("검색한 값이 없습니다!");
    }

    @Test
    void iconIsServedAsPng() throws Exception {
        long id = jdbc.sql("SELECT id FROM servers WHERE name = '풀잎'").query(Long.class).single();
        var res = http.send(request("/icon/" + id + ".png"), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Content-Type")).hasValue("image/png");
        assertThat(res.body()).startsWith(0x89, 'P', 'N', 'G');

        long noIcon = jdbc.sql("SELECT id FROM servers WHERE name = '작은서버'").query(Long.class).single();
        assertThat(get("/icon/" + noIcon + ".png").statusCode()).isEqualTo(404);

        // 삭제한 서버의 아이콘은 더 이상 공개하지 않는다
        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE id = :id").param("id", id).update();
        assertThat(get("/icon/" + id + ".png").statusCode()).isEqualTo(404);
    }

    @Test
    void legacyUrlsRedirect() throws Exception {
        assertRedirect("/Server/?name=" + enc("풀잎"), "/server/" + enc("풀잎").replace("+", "%20"));
        assertRedirect("/Server/Top/Players/", "/rank/players");
        assertRedirect("/Server/Top/Peak/AllDay/", "/rank/peak/all");
        assertRedirect("/Server/Top/Peak/Today/", "/rank/peak/today");
        assertRedirect("/Server/Top/Peak/YesterDay/", "/rank/peak/yesterday");
        assertRedirect("/Search/?search=abc", "/search?q=abc");
    }

    @Test
    void visitorsAreCountedOncePerIpPerDayWithoutStoringIps() throws Exception {
        long before = visitors.today();
        String ip1 = "203.0.113." + (int) (Math.random() * 200);
        String ip2 = "198.51.100." + (int) (Math.random() * 200);
        String ip3 = "2001:db8:" + Integer.toHexString(1000 + (int) (Math.random() * 60000)) + ":1::1";

        visit("/", ip1, "Mozilla/5.0");
        visit("/rank/players", ip1, "Mozilla/5.0");      // 같은 IP 다시
        visit("/", ip2, "Mozilla/5.0");
        visit("/terms", ip3, "Mozilla/5.0");               // 안내 화면도 센다
        visit("/", ip3.replace(":1::1", ":1::abcd"), "Mozilla/5.0"); // 같은 IPv6 /64 는 한 명
        visit("/", "192.0.2.1", "Googlebot/2.1");        // 봇은 제외
        http.send(request("/icon/1.png"), HttpResponse.BodyHandlers.discarding()); // 화면이 아님

        assertThat(visitors.today()).isEqualTo(before + 3);
        // 방문자 수는 공개 화면에 없고(관리자 화면에서만), 그 자리에 로그인 버튼
        assertThat(get("/").body()).doesNotContain("Today - ").doesNotContain("Total - ")
                .contains("href=\"/login\"");
        assertThat(get("/login").body()).contains("로그인 준비 중입니다."); // 키가 없을 때

        visitors.flush();
        long stored = jdbc.sql("SELECT visitors FROM visitor_daily WHERE visit_date = '2026-12-08'")
                .query(Long.class).single();
        assertThat(stored).isEqualTo(visitors.today());
        // DB 어디에도 IP 가 남지 않는다
        String dump = jdbc.sql("SELECT CONCAT_WS(',', visit_date, visitors) FROM visitor_daily")
                .query(String.class).list().toString();
        assertThat(dump).doesNotContain(ip1).doesNotContain(ip2);
    }

    @Test
    void visitorDayRolloverSavesYesterdayAndStartsNewDay() {
        String a = "2001:db8:76:1::1";
        String b = "2001:db8:76:2::1";
        visitors.record(a, "Mozilla/5.0");
        visitors.record(b, "Mozilla/5.0");
        visitors.flush();
        assertThat(visitorsOn("2026-12-08")).isGreaterThanOrEqualTo(2);
        long newDayBefore = visitorsOn("2026-12-09");

        clock.set(NOON_KST.plus(Duration.ofHours(13)));  // 서울 12-09 01:00
        visitors.record(a, "Mozilla/5.0");                 // 날이 바뀌면 같은 IP 도 다시 센다
        visitors.flush();

        assertThat(visitorsOn("2026-12-08")).isGreaterThanOrEqualTo(2); // 어제 최종 숫자가 남아 있다
        assertThat(visitorsOn("2026-12-09")).isEqualTo(newDayBefore + 1);
        assertThat(visitors.today()).isEqualTo(newDayBefore + 1);
        long sum = jdbc.sql("SELECT COALESCE(SUM(visitors), 0) FROM visitor_daily WHERE visit_date <= '2026-12-09'")
                .query(Long.class).single();
        long legacy = props.visitors() == null ? 0 : props.visitors().legacyTotal();
        assertThat(visitors.total()).isEqualTo(legacy + sum);
        // 시계는 다음 테스트의 setUp 에서 NOON_KST 로 돌아간다
    }

    private long visitorsOn(String date) {
        return jdbc.sql("SELECT visitors FROM visitor_daily WHERE visit_date = :d").param("d", date)
                .query(Long.class).optional().orElse(0L);
    }

    @Test
    void termsAndPrivacyPages() throws Exception {
        assertThat(get("/terms").body()).contains("MCSI 이용 약관").contains("제 8조");
        assertThat(get("/privacy").body()).contains("IP 주소를 저장하지 않습니다")
                .contains("github.com/minseonjae/mcsi-2026/issues").contains("2026년 12월 11일")
                .contains("Google 회원").doesNotContain("네이버");
        assertRedirect("/TermsAndConditions/", "/terms");
        assertRedirect("/PrivacyAgreement/", "/privacy");
    }

    @Test
    void loginPageSaysNotReadyWithoutKeysAndIsNoindex() throws Exception {
        assertThat(get("/login").body()).contains("준비 중").contains("noindex").doesNotContain("네이버");
    }

    @Test
    void layoutMarksCurrentPageAndHasOpenGraph() throws Exception {
        String home = get("/").body();
        assertThat(home).contains("<meta property=\"og:image\" content=\"https://mc-server.info/icon.png\"")
                .contains("aria-current=\"page\"");
        assertThat(get("/rank/players").body()).contains("aria-current=\"page\"");
    }

    @Test
    void newServerShowsNotCheckedYetInSearch() throws Exception {
        addServer("새서버", "127.0.0.1", 1, false);
        cache.refresh();
        String html = get("/search?q=" + enc("새서버")).body();
        assertThat(html).contains("확인 전").doesNotContain("오프라인");
    }

    @Test
    void robotsAndSitemapListPublicPagesOnly() throws Exception {
        var robots = get("/robots.txt");
        assertThat(robots.statusCode()).isEqualTo(200);
        assertThat(robots.body()).contains("Disallow: /admin").contains("Sitemap: https://mc-server.info/sitemap.xml");

        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE name = '작은서버'").update();
        cache.refresh();
        var sitemap = get("/sitemap.xml");
        assertThat(sitemap.statusCode()).isEqualTo(200);
        assertThat(sitemap.headers().firstValue("Content-Type")).hasValueSatisfying(t -> assertThat(t).contains("xml"));
        assertThat(sitemap.body()).contains("<loc>https://mc-server.info/</loc>")
                .contains("<loc>https://mc-server.info/rank/peak/today</loc>")
                .contains("<loc>https://mc-server.info/server/" + enc("풀잎") + "</loc>")
                .doesNotContain(enc("작은서버"));
    }

    // ---------------------------------------------------------------- helpers

    private void visit(String path, String ip, String userAgent) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("CF-Connecting-IP", ip).header("User-Agent", userAgent).build();
        assertThat(http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
    }

    /**
     * 실제 Tomcat 에서 multipart 폼(배너 올리기)의 _csrf 값을 CSRF 검사가 읽는지.
     * 토큰이 맞으면 CSRF 검사를 지나 로그인 확인에서 /login 으로, 토큰이 없으면 403.
     */
    @Test
    void multipartFormsCarryTheCsrfToken() throws Exception {
        var page = get("/admin/login");
        String cookie = page.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        var m = java.util.regex.Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);

        assertThat(postMultipart("/me/servers/1/banner", cookie, token).statusCode()).isEqualTo(302);
        assertThat(postMultipart("/me/servers/1/banner", cookie, token).headers().firstValue("Location"))
                .hasValueSatisfying(l -> assertThat(l).endsWith("/login"));
        assertThat(postMultipart("/me/servers/1/banner", cookie, null).statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> postMultipart(String path, String cookie, String csrf) throws Exception {
        String boundary = "mcsi-test-boundary";
        var body = new StringBuilder();
        if (csrf != null) {
            body.append("--").append(boundary).append("\r\n")
                    .append("Content-Disposition: form-data; name=\"_csrf\"\r\n\r\n").append(csrf).append("\r\n");
        }
        body.append("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"banner\"; filename=\"b.png\"\r\n")
                .append("Content-Type: image/png\r\n\r\n").append("not really a png").append("\r\n")
                .append("--").append(boundary).append("--\r\n");
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "text/html,*/*;q=0.8")
                .header("Cookie", cookie)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void assertRedirect(String from, String to) throws Exception {
        var res = get(from);
        assertThat(res.statusCode()).as(from).isEqualTo(301);
        assertThat(res.headers().firstValue("Location")).as(from).hasValueSatisfying(l -> assertThat(l).endsWith(to));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpRequest request(String path) {
        // 브라우저처럼 HTML 을 원한다고 알린다 (없으면 오류 응답이 JSON 으로 온다)
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "text/html,*/*;q=0.8").build();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String status(int players, String motd, String favicon) {
        String fav = favicon == null ? "" : ", \"favicon\": \"" + favicon + "\"";
        return """
                {"version": {"name": "Paper 1.21.4", "protocol": 769},
                 "players": {"max": 100, "online": %d},
                 "description": %s%s}
                """.formatted(players, jsonString(motd), fav);
    }

    private static String jsonString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** setUp 뒤 시각(12-08 03:01Z)에서 30일 전 */
    static final Instant NOW_KST_MINUS_30D = Instant.parse("2026-11-08T03:01:00Z");

    private static Instant utc(String iso) {
        return Instant.parse(iso);
    }

    private void snapshot(long serverId, String utc, boolean online) {
        jdbc.sql("""
                INSERT INTO snapshots (server_id, checked_at, online, players, max_players, ping_ms)
                VALUES (:id, :at, :online, :players, :max, :ping)
                """)
                .param("id", serverId).param("at", utc).param("online", online)
                .param("players", online ? 100 : null).param("max", online ? 100 : null).param("ping", online ? 30 : null)
                .update();
    }

    private void addServer(String name, String host, int port) {
        addServer(name, host, port, false);
    }

    private void addServer(String name, String host, int port, boolean banned) {
        jdbc.sql("""
                INSERT INTO servers (name, host, port, banned, created_at) VALUES (:name, :host, :port, :banned, NOW())
                """)
                .param("name", name).param("host", host).param("port", port).param("banned", banned)
                .update();
    }
}
