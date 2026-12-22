package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import info.mcserver.McsiProperties;
import info.mcserver.web.SiteCache.RankEntry;
import info.mcserver.web.SiteCache.VersionShare;
import info.mcserver.web.SiteQueries.HourRow;
import info.mcserver.web.SiteQueries.Peak;
import info.mcserver.web.SiteQueries.SeriesPoint;
import info.mcserver.web.SiteQueries.StatusRow;
import tools.jackson.databind.json.JsonMapper;

/** SiteCache 의 계산 부분 (버전 분포, 순위, 그래프 묶음). DB 없이 확인한다 */
class SiteCacheCalcTest {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 서울 2026-12-08 09:00 */
    static final Instant T0 = Instant.parse("2026-12-08T00:00:00Z");

    private final SiteCache cache = newCache();

    private static SiteCache newCache() {
        McsiProperties props = mock(McsiProperties.class);
        when(props.zone()).thenReturn(SEOUL);
        return new SiteCache(mock(SiteQueries.class), Clock.fixed(T0, SEOUL), props, JsonMapper.builder().build());
    }

    // ---------------------------------------------------------------- 버전 분포

    @Test
    void versionsShowTopSevenThenOthersThenProxies() {
        List<ServerView> servers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            servers.add(server("a" + i, true, 760, "Paper", null));
        }
        for (int p = 761; p <= 768; p++) {
            servers.add(server("p" + p, true, p, "Paper", null));
        }
        servers.add(server("v1", true, 769, "Velocity 3.3", null));
        servers.add(server("v2", true, 773, "BungeeCord 1.21", null));
        servers.add(server("off", false, 769, "Paper", null)); // 오프라인은 세지 않는다

        List<VersionShare> rows = SiteCache.versions(servers);

        assertThat(rows).extracting(VersionShare::name).containsExactly(
                "1.19.1-1.19.2",                       // 3대로 가장 많음
                "1.21.2-1.21.3", "1.21-1.21.1", "1.20.5-1.20.6", "1.20.3-1.20.4", "1.20.2", "1.20-1.20.1",
                "기타",                                  // 762, 761 (같은 수면 최신 먼저라 오래된 두 개가 밀림)
                "프록시 (여러 버전)");
        assertThat(rows.get(0).servers()).isEqualTo(3);
        assertThat(rows.get(0).percent()).isEqualTo(3 * 100 / 13);
        assertThat(rows.get(7).servers()).isEqualTo(2);
        assertThat(rows.get(8).servers()).isEqualTo(2);
        assertThat(rows.get(8).proxy()).isTrue();
    }

    @Test
    void versionsLabelMaintenanceAndMissingProtocolsSeparately() {
        List<VersionShare> rows = SiteCache.versions(List.of(
                server("maint", true, -1, "점검 중", null),
                server("none", true, null, null, null)));
        assertThat(rows).extracting(VersionShare::name).containsExactlyInAnyOrder("점검 중", "알 수 없음");
    }

    @Test
    void versionsGroupAllNegativeProtocolsAsMaintenance() {
        List<VersionShare> rows = SiteCache.versions(List.of(
                server("m1", true, -1, "점검 중", null),
                server("m2", true, -2, "maintenance", null)));
        assertThat(rows).extracting(VersionShare::name).containsExactly("점검 중");
        assertThat(rows.get(0).servers()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- 전체 비율

    @Test
    void bannedServerHasNoShareOfTotal() {
        SiteQueries queries = mock(SiteQueries.class);
        McsiProperties props = mock(McsiProperties.class);
        when(props.zone()).thenReturn(SEOUL);
        // 전체 합계(100명)에는 밴 서버의 500명이 들어 있지 않다
        when(queries.latestGlobal()).thenReturn(Optional.of(new SiteQueries.GlobalPoint(T0, 100, 1)));
        when(queries.servers()).thenReturn(List.of(
                new StatusRow(1, "밴", "a.example.kr", 25565, true, true, 500, 1000, 1, "Paper", 769, "",
                        false, false, T0, T0, null, null),
                new StatusRow(2, "보통", "b.example.kr", 25565, false, true, 100, 1000, 1, "Paper", 769, "",
                        false, false, T0, T0, null, null)));
        var cache = new SiteCache(queries, Clock.fixed(T0, SEOUL), props, JsonMapper.builder().build());

        var snapshot = cache.refresh();

        assertThat(snapshot.byName().get(SiteCache.key("밴")).share()).isZero();
        assertThat(snapshot.byName().get(SiteCache.key("보통")).share()).isEqualTo(1.0);
    }

    @Test
    void versionsLeaveOutBannedServers() {
        ServerView banned = new ServerView(1, "밴", "example.kr", 25565, true,
                true, true, 1, 10, 1, "Paper", 769, "", false, false,
                T0, T0, null, null, null, null, null, 0, false, null);
        List<VersionShare> rows = SiteCache.versions(List.of(banned, server("ok", true, 768, "Paper", null)));
        assertThat(rows).extracting(VersionShare::name).containsExactly("1.21.2-1.21.3");
        assertThat(rows.get(0).servers()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 순위

    @Test
    void rankBreaksTiesByEarlierTimeThenName() {
        Instant nine = T0;
        Instant ten = T0.plus(Duration.ofHours(1));
        List<RankEntry> ranked = SiteCache.rank(List.of(
                server("나중", true, 769, "Paper", new Peak(50, ten)),
                server("먼저", true, 769, "Paper", new Peak(50, nine)),
                server("가나다", true, 769, "Paper", new Peak(50, ten)),
                server("최고", true, 769, "Paper", new Peak(80, ten)),
                server("기록없음", true, 769, "Paper", null)), ServerView::todayPeak);

        assertThat(ranked).extracting(e -> e.server().name()).containsExactly("최고", "먼저", "가나다", "나중");
        assertThat(ranked).extracting(RankEntry::rank).containsExactly(1, 2, 3, 4);
    }

    // ---------------------------------------------------------------- 5분 묶음

    @Test
    void bucketKeepsMaxAndFillsGapsWithNull() {
        List<SeriesPoint> points = List.of(
                new SeriesPoint(T0.plus(Duration.ofMinutes(1)), 99),  // from 이 걸친 첫 구간: 버림
                new SeriesPoint(T0.plus(Duration.ofMinutes(6)), null),
                new SeriesPoint(T0.plus(Duration.ofMinutes(7)), 5),   // null 과 값이 섞이면 값
                new SeriesPoint(T0.plus(Duration.ofMinutes(8)), 3),
                new SeriesPoint(T0.plus(Duration.ofMinutes(12)), null)); // 오프라인만 있으면 null
        // 15~30분은 기록이 아예 없음 (앱 재시작 등)

        var chart = cache.bucket(points, T0, T0.plus(Duration.ofMinutes(30)));

        assertThat(chart.labels()).containsExactly("09:05", "09:10", "09:15", "09:20", "09:25", "09:30");
        assertThat(chart.values()).containsExactly(5, null, null, null, null, null);
    }

    @Test
    void bucketStartsAtFirstRecordAndHas288SlotsFor24Hours() {
        Instant to = T0.plus(SiteCache.CHART_RANGE);
        List<SeriesPoint> all = new ArrayList<>();
        for (Instant t = T0; t.isBefore(to); t = t.plus(Duration.ofMinutes(1))) {
            all.add(new SeriesPoint(t, 1));
        }
        var full = cache.bucket(all, T0, to);
        assertThat(full.labels()).hasSize(288);
        assertThat(full.labels().getFirst()).isNotEqualTo(full.labels().getLast());

        // 막 등록된 서버: 첫 기록 전은 비워 둔다
        var fresh = cache.bucket(List.of(new SeriesPoint(to.minus(Duration.ofMinutes(9)), 4)), T0, to);
        assertThat(fresh.values()).containsExactly(4, null, null);

        assertThat(cache.bucket(List.of(), T0, to).labels()).isEmpty();
    }

    @Test
    void emptyChartBecomesNullSoThePageShowsNoData() {
        Instant to = T0.plus(SiteCache.CHART_RANGE);
        assertThat(cache.toJson(cache.bucket(List.of(), T0, to))).isNull();
        assertThat(cache.toJson(cache.bucket(List.of(new SeriesPoint(to.minus(Duration.ofMinutes(4)), 4)), T0, to)))
                .contains("\"values\":[4,");
    }

    // ---------------------------------------------------------------- 장기 그래프 묶음

    @Test
    void dayRollUpFollowsSeoulMidnightAndFillsMissingDays() {
        List<HourRow> hours = List.of(
                new HourRow(Instant.parse("2026-12-07T14:00:00Z"), 60, 60, 600, 20), // 서울 12-07 23시
                new HourRow(Instant.parse("2026-12-07T15:00:00Z"), 60, 0, 0, 0));    // 서울 12-08 0시, 내내 오프라인
        Instant now = Instant.parse("2026-12-08T18:00:00Z"); // 서울 12-09 03시

        var chart = cache.rollUp(hours, SiteCache.RangeType.YEAR, now);

        assertThat(chart.labels()).containsExactly("26.12.07", "26.12.08", "26.12.09");
        assertThat(chart.series().get(0).values()).isEqualTo(Arrays.asList(20L, null, null));
        assertThat(chart.series().get(1).values()).isEqualTo(Arrays.asList(10.0, null, null));
    }

    @Test
    void fourHourRollUpLeavesGapForMissingRows() {
        List<HourRow> hours = List.of(
                new HourRow(Instant.parse("2026-12-07T16:00:00Z"), 60, 60, 120, 3),  // 서울 12-08 01시
                new HourRow(Instant.parse("2026-12-08T00:00:00Z"), 60, 60, 300, 7)); // 서울 12-08 09시
        Instant now = Instant.parse("2026-12-08T01:30:00Z"); // 서울 10:30

        var chart = cache.rollUp(hours, SiteCache.RangeType.MONTH, now);

        assertThat(chart.labels()).containsExactly("12/08 00시", "12/08 04시", "12/08 08시");
        assertThat(chart.series().get(0).values()).isEqualTo(Arrays.asList(3L, null, 7L));
    }

    // ---------------------------------------------------------------- helpers

    private static ServerView server(String name, boolean online, Integer protocol, String version, Peak today) {
        return new ServerView(name.hashCode(), name, "example.kr", 25565, false,
                true, online, online ? 1 : null, 10, 1,
                version, protocol, "", false, false,
                T0, T0, null, today, null,
                null, null, 0, false, null);
    }
}
