package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import info.mcserver.web.ServerStats.BusyHour;
import info.mcserver.web.ServerStats.Downtime;
import info.mcserver.web.ServerStats.HeatCell;
import info.mcserver.web.ServerStats.Heatmap;
import info.mcserver.web.ServerStats.OutageEntry;
import info.mcserver.web.ServerStats.Streak;
import info.mcserver.web.ServerStats.StreakKind;
import info.mcserver.web.ServerStats.UptimeDay;
import info.mcserver.web.ServerStats.WeekdayPeak;
import info.mcserver.web.ServerStats.WeekdayPeaks;
import info.mcserver.web.SiteQueries.DayRow;
import info.mcserver.web.SiteQueries.HourRow;
import info.mcserver.web.SiteQueries.Outage;

/** 서버 상세 추가 통계 계산 (DB 없이) */
class ServerStatsTest {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 서울 2026-12-08(화) 12:00 */
    static final Instant NOW = Instant.parse("2026-12-08T03:00:00Z");

    // ---------------------------------------------------------------- 평균, 붐비는 시간

    @Test
    void averageCountsOnlyOnlineChecks() {
        // 60번 확인 중 30번 온라인, 접속자 합 300 → 평균 10 (오프라인 확인은 평균을 낮추지 않는다)
        List<HourRow> hours = List.of(hour("2026-12-08T00:00:00Z", 60, 30, 300), hour("2026-12-08T01:00:00Z", 60, 0, 0));
        assertThat(ServerStats.averagePlayers(hours)).isEqualTo(10.0);
        assertThat(ServerStats.averagePlayers(List.of())).isNull();
        assertThat(ServerStats.averagePlayers(List.of(hour("2026-12-08T00:00:00Z", 60, 0, 0)))).isNull();
    }

    @Test
    void busiestHourIsSeoulHourWithHighestAverageAcrossDays() {
        List<HourRow> hours = List.of(
                hour("2026-12-07T12:00:00Z", 60, 60, 60 * 30),   // 서울 21시, 30명
                hour("2026-12-08T12:00:00Z", 60, 60, 60 * 50),   // 다음 날 21시, 50명 → 21시 평균 40
                hour("2026-12-08T01:00:00Z", 60, 60, 60 * 39));  // 서울 10시, 39명
        BusyHour busy = ServerStats.busiestHour(hours, SEOUL);
        assertThat(busy.hour()).isEqualTo(21);
        assertThat(busy.avg()).isEqualTo(40.0);
        assertThat(ServerStats.busiestHour(List.of(), SEOUL)).isNull();
    }

    @Test
    void busiestHourTieGoesToEarlierHour() {
        List<HourRow> hours = List.of(hour("2026-12-08T05:00:00Z", 60, 60, 600), hour("2026-12-08T01:00:00Z", 60, 60, 600));
        assertThat(ServerStats.busiestHour(hours, SEOUL).hour()).isEqualTo(10);
    }

    // ---------------------------------------------------------------- 히트맵

    @Test
    void heatLevelSplitsRangeIntoFiveSteps() {
        assertThat(ServerStats.heatLevel(0, 0, 100)).isEqualTo(1);
        assertThat(ServerStats.heatLevel(19.9, 0, 100)).isEqualTo(1);
        assertThat(ServerStats.heatLevel(20, 0, 100)).isEqualTo(2);
        assertThat(ServerStats.heatLevel(59, 0, 100)).isEqualTo(3);
        assertThat(ServerStats.heatLevel(99, 0, 100)).isEqualTo(5);
        assertThat(ServerStats.heatLevel(100, 0, 100)).isEqualTo(5);
        assertThat(ServerStats.heatLevel(15, 10, 20)).isEqualTo(3);
        // 모든 칸이 같으면: 0명은 가장 옅게, 아니면 가장 진하게
        assertThat(ServerStats.heatLevel(0, 0, 0)).isEqualTo(1);
        assertThat(ServerStats.heatLevel(7, 7, 7)).isEqualTo(5);
    }

    @Test
    void heatmapPlacesHoursBySeoulWeekdayAndMarksMissingCells() {
        List<HourRow> hours = List.of(
                hour("2026-12-08T12:00:00Z", 60, 60, 60 * 37),  // 화 21시, 37명
                hour("2026-12-07T15:00:00Z", 60, 60, 0),        // UTC 월 15시 = 서울 화 0시, 0명 (기록 있음)
                hour("2026-12-06T03:00:00Z", 60, 0, 0));        // 일 12시, 내내 오프라인 → 기록 없음
        Heatmap heat = ServerStats.heatmap(hours, SEOUL, "최근 7일");

        assertThat(heat.rows()).hasSize(7);
        assertThat(heat.rows().get(0).day()).isEqualTo("월");
        assertThat(heat.rows()).allSatisfy(r -> assertThat(r.cells()).hasSize(24));
        HeatCell busy = heat.rows().get(1).cells().get(21);
        assertThat(busy.css()).isEqualTo("heat-5");
        assertThat(busy.title()).isEqualTo("화 21시 · 평균 37명");
        HeatCell zero = heat.rows().get(1).cells().get(0);
        assertThat(zero.css()).isEqualTo("heat-1");         // 0명도 기록은 기록
        assertThat(zero.title()).isEqualTo("화 0시 · 평균 0.0명");
        HeatCell none = heat.rows().get(6).cells().get(12);
        assertThat(none.css()).isEqualTo("heat-none");
        assertThat(none.title()).isEqualTo("일 12시 · 기록 없음");
        assertThat(heat.min()).isEqualTo(0.0);
        assertThat(heat.max()).isEqualTo(37.0);
        assertThat(heat.summary()).contains("화요일 21시").contains("평균 37명");
        assertThat(heat.empty()).isFalse();
    }

    @Test
    void emptyHeatmapHasNoRange() {
        Heatmap heat = ServerStats.heatmap(List.of(), SEOUL, "최근 4주");
        assertThat(heat.empty()).isTrue();
        assertThat(heat.rows()).hasSize(7);
        assertThat(heat.rows().get(3).cells()).allSatisfy(c -> assertThat(c.css()).isEqualTo("heat-none"));
        assertThat(heat.summary()).contains("기록이 없습니다");
    }

    // ---------------------------------------------------------------- 장애, 연속 가동

    @Test
    void downtimeClipsOutagesToWindowAndCountsOngoingUntilNow() {
        Instant from = NOW.minus(Duration.ofDays(7));
        List<Outage> outages = List.of(
                new Outage(NOW.minus(Duration.ofMinutes(10)), null),                                 // 진행 중 10분
                new Outage(NOW.minus(Duration.ofDays(2)), NOW.minus(Duration.ofDays(2)).plusSeconds(3600)), // 1시간
                new Outage(from.minus(Duration.ofMinutes(30)), from.plus(Duration.ofMinutes(10))),   // 걸친 10분만
                new Outage(from.minus(Duration.ofHours(2)), from.minus(Duration.ofHours(1))));       // 구간 밖
        Downtime d = ServerStats.downtime(outages, from, NOW);
        assertThat(d.count()).isEqualTo(3);
        assertThat(d.total()).isEqualTo(Duration.ofMinutes(80));
        assertThat(ServerStats.downtime(List.of(), from, NOW)).isEqualTo(new Downtime(0, Duration.ZERO));
    }

    @Test
    void outageListIsNewestFirstLimitedAndInWindow() {
        List<Outage> outages = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            Instant start = NOW.minus(Duration.ofHours(i * 2L));
            outages.add(new Outage(start, start.plus(Duration.ofMinutes(i))));
        }
        outages.add(new Outage(NOW.minus(Duration.ofDays(20)), NOW.minus(Duration.ofDays(20)).plusSeconds(120)));
        List<OutageEntry> list = ServerStats.outageList(outages, NOW.minus(Duration.ofDays(7)), NOW, 10);
        assertThat(list).hasSize(10);
        assertThat(list.get(0).duration()).isEqualTo(Duration.ofMinutes(1));
        assertThat(list.get(0).ongoing()).isFalse();

        List<OutageEntry> ongoing = ServerStats.outageList(
                List.of(new Outage(NOW.minus(Duration.ofMinutes(5)), null)), NOW.minus(Duration.ofDays(7)), NOW, 10);
        assertThat(ongoing.get(0).ongoing()).isTrue();
        assertThat(ongoing.get(0).duration()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void outageListClipsOutagesStartedBeforeWindow() {
        Instant from = NOW.minus(Duration.ofDays(7));
        // 20일 전에 시작해 6일 전에 끝난 장애: 무료 서버(7일)에는 기간 안 부분만, 이전부터로 표시
        Outage longOne = new Outage(NOW.minus(Duration.ofDays(20)), NOW.minus(Duration.ofDays(6)));
        OutageEntry e = ServerStats.outageList(List.of(longOne), from, NOW, 10).get(0);
        assertThat(e.start()).isEqualTo(from);
        assertThat(e.duration()).isEqualTo(Duration.ofDays(1));
        assertThat(e.clipped()).isTrue();
        // 기록 구간 앞부터 이어진 장애(SQL 이 표시)도 이전부터로
        OutageEntry atScan = ServerStats.outageList(
                List.of(new Outage(NOW.minus(Duration.ofDays(3)), null, true)), from, NOW, 10).get(0);
        assertThat(atScan.clipped()).isTrue();
        assertThat(atScan.duration()).isEqualTo(Duration.ofDays(3));
        // 기간 안에서 시작한 장애는 그대로
        assertThat(ServerStats.outageList(List.of(new Outage(NOW.minus(Duration.ofDays(1)), NOW)), from, NOW, 10)
                .get(0).clipped()).isFalse();
    }

    @Test
    void streakCountsFromLastFinishedOutage() {
        Instant scanFrom = NOW.minus(Duration.ofDays(30));
        List<Outage> outages = List.of(
                new Outage(NOW.minus(Duration.ofDays(5)), NOW.minus(Duration.ofDays(5)).plusSeconds(300)),
                new Outage(NOW.minus(Duration.ofDays(2)), NOW.minus(Duration.ofHours(45))));
        Streak s = ServerStats.streak(server(true, true, null), outages, scanFrom, scanFrom, NOW, 30);
        assertThat(s.kind()).isEqualTo(StreakKind.UP);
        assertThat(s.duration()).isEqualTo(Duration.ofHours(45));
        assertThat(s.note()).isEqualTo("마지막 장애 이후");
    }

    @Test
    void streakWithoutOutagesIsOverWindowOrSinceFirstRecord() {
        Instant scanFrom = NOW.minus(Duration.ofDays(30));
        Streak over = ServerStats.streak(server(true, true, null), List.of(), scanFrom,
                scanFrom.plusSeconds(30), NOW, 30);
        assertThat(over.kind()).isEqualTo(StreakKind.UP_OVER);
        assertThat(over.note()).isEqualTo("최근 30일 장애 없음");

        Streak recent = ServerStats.streak(server(true, true, null), List.of(), scanFrom,
                NOW.minus(Duration.ofHours(3)), NOW, 30);
        assertThat(recent.kind()).isEqualTo(StreakKind.UP);
        assertThat(recent.duration()).isEqualTo(Duration.ofHours(3));
        assertThat(recent.note()).isEqualTo("기록 시작 이후");
    }

    @Test
    void streakWhenOfflineOrUnchecked() {
        Instant scanFrom = NOW.minus(Duration.ofDays(30));
        Streak down = ServerStats.streak(server(true, false, NOW.minus(Duration.ofHours(5))), List.of(), scanFrom,
                null, NOW, 30);
        assertThat(down.kind()).isEqualTo(StreakKind.DOWN);
        assertThat(down.duration()).isEqualTo(Duration.ofHours(5));
        assertThat(ServerStats.streak(server(true, false, null), List.of(), scanFrom, null, NOW, 30).note())
                .isEqualTo("온라인 기록 없음");
        assertThat(ServerStats.streak(server(false, false, null), List.of(), scanFrom, null, NOW, 30).kind())
                .isEqualTo(StreakKind.NONE);
    }

    // ---------------------------------------------------------------- 요일별 최고

    @Test
    void weekdayPeaksPickHighestDayPerSeoulWeekdayWithSeoulTime() {
        LocalDate today = LocalDate.of(2026, 12, 8); // 화
        List<DayRow> rows = List.of(
                // 화요일 두 번: 12-01 80명 < 12-08 120명 (서울 12-08 00:30 = UTC 12-07 15:30)
                new DayRow(LocalDate.of(2026, 12, 1), 80, Instant.parse("2026-12-01T12:00:00Z"), 1440, 1440),
                new DayRow(today, 120, Instant.parse("2026-12-07T15:30:00Z"), 720, 720),
                // 토요일 52명, 서울 21:14
                new DayRow(LocalDate.of(2026, 12, 5), 52, Instant.parse("2026-12-05T12:14:00Z"), 1440, 1440),
                // 월요일 0명 (시각 없음) 도 기록
                new DayRow(LocalDate.of(2026, 12, 7), 0, null, 1440, 0));
        WeekdayPeaks wd = ServerStats.weekdayPeaks(rows, today.minusDays(27), today, SEOUL, "최근 4주");

        assertThat(wd.label()).isEqualTo("최근 4주");
        assertThat(wd.rows()).extracting(WeekdayPeak::day).containsExactly("월", "화", "수", "목", "금", "토", "일");
        WeekdayPeak tue = wd.rows().get(1);
        assertThat(tue.players()).isEqualTo(120);
        assertThat(tue.date()).isEqualTo(today);
        assertThat(tue.when()).isEqualTo("12월 8일 (화) 00:30");
        assertThat(tue.bar()).isEqualTo("wd-bar-20");
        assertThat(tue.top()).isTrue();

        WeekdayPeak sat = wd.rows().get(5);
        assertThat(sat.when()).isEqualTo("12월 5일 (토) 21:14");
        assertThat(sat.bar()).isEqualTo("wd-bar-9");     // 52 / 120 = 43% → 9단계
        assertThat(sat.top()).isFalse();

        WeekdayPeak mon = wd.rows().get(0);
        assertThat(mon.players()).isZero();
        assertThat(mon.when()).isEqualTo("12월 7일 (월)");
        assertThat(mon.bar()).isEqualTo("wd-bar-0");

        // 기록 없는 요일
        WeekdayPeak wed = wd.rows().get(2);
        assertThat(wed.players()).isNull();
        assertThat(wed.when()).isNull();
        assertThat(wed.bar()).isEqualTo("wd-bar-0");
        assertThat(wed.top()).isFalse();
        assertThat(wd.empty()).isFalse();
    }

    @Test
    void weekdayPeaksTieKeepsEarlierDateAndHighlightsAllTopDays() {
        LocalDate today = LocalDate.of(2026, 12, 8);
        List<DayRow> rows = List.of(
                new DayRow(LocalDate.of(2026, 12, 8), 50, Instant.parse("2026-12-08T01:00:00Z"), 720, 720),
                new DayRow(LocalDate.of(2026, 12, 1), 50, Instant.parse("2026-12-01T11:00:00Z"), 1440, 1440),
                new DayRow(LocalDate.of(2026, 12, 6), 50, Instant.parse("2026-12-06T02:00:00Z"), 1440, 1440));
        WeekdayPeaks wd = ServerStats.weekdayPeaks(rows, today.minusDays(27), today, SEOUL, "최근 4주");
        assertThat(wd.rows().get(1).when()).isEqualTo("12월 1일 (화) 20:00"); // 같은 값이면 먼저 세운 기록
        assertThat(wd.rows()).filteredOn(WeekdayPeak::top).extracting(WeekdayPeak::day).containsExactly("화", "일");
    }

    @Test
    void weekdayPeaksOnlyUseDaysInWindow() {
        LocalDate today = LocalDate.of(2026, 12, 8);
        List<DayRow> rows = List.of(
                new DayRow(LocalDate.of(2026, 12, 1), 300, Instant.parse("2026-12-01T12:00:00Z"), 1440, 1440), // 8일 전
                new DayRow(LocalDate.of(2026, 12, 2), 10, Instant.parse("2026-12-02T12:00:00Z"), 1440, 1440),  // 7일 창 첫날
                new DayRow(LocalDate.of(2026, 12, 3), 99, null, 0, 0),                                       // 확인 없음
                new DayRow(LocalDate.of(2026, 12, 9), 500, Instant.parse("2026-12-09T12:00:00Z"), 10, 10));  // 미래
        WeekdayPeaks wd = ServerStats.weekdayPeaks(rows, today.minusDays(6), today, SEOUL, "최근 7일");
        assertThat(wd.rows().get(1).players()).isNull();         // 화요일: 12-01 은 창 밖, 12-08 은 기록 없음
        assertThat(wd.rows().get(2).players()).isEqualTo(10);   // 수요일 12-02
        assertThat(wd.rows().get(2).top()).isTrue();
        assertThat(wd.rows().get(3).players()).isNull();
        assertThat(ServerStats.weekdayPeaks(List.of(), today.minusDays(6), today, SEOUL, "최근 7일").empty()).isTrue();
    }

    @Test
    void weekdayBarStepsAreQuantizedAndNonZeroForAnyPlayers() {
        assertThat(ServerStats.barStep(0, 100)).isZero();
        assertThat(ServerStats.barStep(1, 1000)).isEqualTo(1);
        assertThat(ServerStats.barStep(50, 100)).isEqualTo(10);
        assertThat(ServerStats.barStep(100, 100)).isEqualTo(20);
        assertThat(ServerStats.barStep(0, 0)).isZero();
    }

    // ---------------------------------------------------------------- 일별 기록

    @Test
    void dailyStartsAtFirstRecordAndLeavesMissingDaysEmpty() {
        LocalDate today = LocalDate.of(2026, 12, 8);
        List<DayRow> rows = List.of(
                new DayRow(LocalDate.of(2026, 12, 5), 52, Instant.parse("2026-12-05T12:14:00Z"), 1440, 1440),
                new DayRow(LocalDate.of(2026, 12, 7), 0, null, 1000, 950),
                new DayRow(today, 10, Instant.parse("2026-12-08T01:00:00Z"), 720, 500));
        var data = ServerStats.daily(rows, today.minusDays(6), today, SEOUL);

        assertThat(data.bars().labels()).containsExactly("12월 5일", "12월 6일", "12월 7일", "12월 8일");
        assertThat(data.bars().values()).containsExactly(52, null, 0, 10);
        assertThat(data.bars().times()).containsExactly("21:14", null, null, "10:00");
        assertThat(data.days()).extracting(UptimeDay::css).containsExactly("up-good", "up-none", "up-warn", "up-bad");
        assertThat(data.days().get(0).title()).isEqualTo("12월 5일 가동률 100.0%");
        assertThat(data.days().get(1).title()).isEqualTo("12월 6일 기록 없음");
        assertThat(data.days().get(2).title()).isEqualTo("12월 7일 가동률 95.0%");
        assertThat(data.uptimeSummary()).isEqualTo("일별 가동률: 99% 이상 1일, 90% 이상 1일, 90% 미만 1일, 기록 없음 1일");

        assertThat(ServerStats.daily(List.of(), today.minusDays(6), today, SEOUL)).isNull();
    }

    @Test
    void uptimeThresholds() {
        assertThat(ServerStats.uptimeCss(99.0)).isEqualTo("up-good");
        assertThat(ServerStats.uptimeCss(98.9)).isEqualTo("up-warn");
        assertThat(ServerStats.uptimeCss(90.0)).isEqualTo("up-warn");
        assertThat(ServerStats.uptimeCss(50.0)).isEqualTo("up-bad");
        assertThat(ServerStats.uptimeCss(null)).isEqualTo("up-none");
    }

    @Test
    void uptimeColorAndLabelUseTheSameTruncatedPercent() {
        // 98.96% 는 99.0% 로 반올림하지 않는다 (색은 99% 미만인데 글자는 99.0% 가 되지 않게)
        assertThat(ServerStats.uptimePercent(9896, 10000)).isEqualTo(98.9);
        assertThat(ServerStats.uptimePercent(1440, 1440)).isEqualTo(100.0);
        assertThat(ServerStats.uptimePercent(990, 1000)).isEqualTo(99.0);
        LocalDate today = LocalDate.of(2026, 12, 8);
        var data = ServerStats.daily(List.of(new DayRow(today, 5, null, 10000, 9896)), today, today, SEOUL);
        assertThat(data.days().get(0).css()).isEqualTo("up-warn");
        assertThat(data.days().get(0).title()).isEqualTo("12월 8일 가동률 98.9%");
    }

    // ---------------------------------------------------------------- 응답 속도

    @Test
    void pingSeriesAveragesPerHourAndFillsGaps() {
        List<HourRow> hours = List.of(
                new HourRow(Instant.parse("2026-12-08T00:00:00Z"), 60, 60, 0, 0, 60 * 30, 60),
                new HourRow(Instant.parse("2026-12-08T02:00:00Z"), 60, 60, 0, 0, 1000, 40));
        var chart = ServerStats.pingSeries(hours, NOW, SEOUL);
        assertThat(chart.labels()).containsExactly("12/08 09시", "12/08 10시", "12/08 11시", "12/08 12시");
        assertThat(chart.values()).containsExactly(30, null, 25, null);
        assertThat(ServerStats.pingSeries(List.of(hour("2026-12-08T00:00:00Z", 60, 0, 0)), NOW, SEOUL)).isNull();
    }

    // ---------------------------------------------------------------- helpers

    private static HourRow hour(String at, int checks, int online, long playersSum) {
        return new HourRow(Instant.parse(at), checks, online, playersSum, 0);
    }

    private static ServerView server(boolean checked, boolean online, Instant lastOnline) {
        return new ServerView(1, "풀잎", "example.kr", 25565, false,
                checked, online, online ? 1 : null, 10, 1,
                "Paper", 769, "", false, false,
                checked ? NOW : null, lastOnline, null, null, null,
                null, null, 0, false, null);
    }
}
