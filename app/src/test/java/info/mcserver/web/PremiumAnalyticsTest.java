package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import info.mcserver.web.PremiumAnalytics.Compare;
import info.mcserver.web.PremiumAnalytics.RankData;
import info.mcserver.web.PremiumAnalytics.Report;
import info.mcserver.web.PremiumAnalytics.UpdateEffect;
import info.mcserver.web.PremiumAnalytics.UpdateGroup;
import info.mcserver.web.SiteQueries.DayRank;
import info.mcserver.web.SiteQueries.DayRow;
import info.mcserver.web.SiteQueries.HistoryChange;
import info.mcserver.web.SiteQueries.HourRow;

/** 유료 분석 계산 (DB 없이) */
class PremiumAnalyticsTest {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 서울 2026-12-10(목) 12:00 */
    static final Instant NOW = Instant.parse("2026-12-10T03:00:00Z");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    // ---------------------------------------------------------------- 순위 추이

    @Test
    void rankDataStartsAtFirstRankedDayAndLeavesGaps() {
        List<DayRank> ranks = List.of(
                rank("2026-11-01", 9, 10, 40),   // 기간 밖
                rank("2026-12-07", 5, 30, 40),
                rank("2026-12-09", 3, 52, 41),
                rank("2026-12-10", 4, 45, 39));
        RankData data = PremiumAnalytics.rankData(ranks, TODAY.minusDays(29), TODAY);
        assertThat(data.chart().labels()).containsExactly("12월 7일", "12월 8일", "12월 9일", "12월 10일");
        assertThat(data.chart().values()).containsExactly(5, null, 3, 4);
        assertThat(data.chart().players()).containsExactly(30, null, 52, 45);
        assertThat(data.summary()).isEqualTo("최고 3위 (12월 9일, 52명) · 최근 4위 (12월 10일)");
    }

    @Test
    void rankDataBestTieGoesToEarlierDayAndEmptyIsNull() {
        List<DayRank> ranks = List.of(rank("2026-12-08", 2, 1200, 40), rank("2026-12-09", 2, 50, 40));
        assertThat(PremiumAnalytics.rankData(ranks, TODAY.minusDays(29), TODAY).summary())
                .startsWith("최고 2위 (12월 8일, 1,200명)");
        assertThat(PremiumAnalytics.rankData(List.of(), TODAY.minusDays(29), TODAY)).isNull();
        assertThat(PremiumAnalytics.rankData(List.of(rank("2026-11-01", 1, 5, 5)), TODAY.minusDays(29), TODAY)).isNull();
    }

    // ---------------------------------------------------------------- 업데이트 효과

    @Test
    void changesWithinAnHourAreOneUpdate() {
        List<HistoryChange> changes = List.of(
                change("VERSION", "Paper 1.21.5", "2026-12-01T12:20:00Z"),
                change("MOTD", "§a업데이트!", "2026-12-01T12:00:00Z"),
                change("MOTD", "새 시즌", "2026-11-20T00:00:00Z"));
        List<UpdateGroup> groups = PremiumAnalytics.groupChanges(changes, 5);
        assertThat(groups).containsExactly(
                new UpdateGroup(Instant.parse("2026-12-01T12:00:00Z"), "Paper 1.21.5", "§a업데이트!"),
                new UpdateGroup(Instant.parse("2026-11-20T00:00:00Z"), null, "새 시즌"));
    }

    @Test
    void groupKeepsLatestValueOfEachKindAndLimit() {
        List<HistoryChange> changes = new ArrayList<>();
        changes.add(change("VERSION", "b", "2026-12-01T00:30:00Z"));
        changes.add(change("VERSION", "a", "2026-12-01T00:00:00Z"));
        for (int i = 1; i <= 6; i++) {
            changes.add(change("MOTD", "m" + i, "2026-11-0" + i + "T00:00:00Z"));
        }
        List<UpdateGroup> groups = PremiumAnalytics.groupChanges(changes, 5);
        assertThat(groups).hasSize(5);
        assertThat(groups.getFirst()).isEqualTo(new UpdateGroup(Instant.parse("2026-12-01T00:00:00Z"), "b", null));
        assertThat(groups.getLast().motd()).isEqualTo("m3");
    }

    @Test
    void effectComparesSevenDaysBeforeAndAfterWithoutTheChangeHour() {
        Instant at = Instant.parse("2026-11-20T12:30:00Z");
        List<HourRow> hours = new ArrayList<>();
        hours.addAll(hours("2026-11-19T00:00:00Z", 30, 40, 60));
        hours.add(new HourRow(Instant.parse("2026-11-20T12:00:00Z"), 60, 60, 60 * 999, 999)); // 바뀐 시간은 뺀다
        hours.addAll(hours("2026-11-21T00:00:00Z", 30, 52, 80));
        hours.addAll(hours("2026-11-28T00:00:00Z", 30, 500, 900)); // 변경 후 7일 밖
        UpdateEffect e = PremiumAnalytics.effect(new UpdateGroup(at, "Paper 1.21.5", "§e이벤트"), hours, NOW);
        assertThat(e.compared()).isTrue();
        assertThat(e.avg()).isEqualTo(new Compare("평균", "40명", "52명", "+30%", PremiumAnalytics.GOOD));
        assertThat(e.peak()).isEqualTo(new Compare("최고", "60명", "80명", "+33%", PremiumAnalytics.GOOD));
        assertThat(e.lines()).containsExactly(e.avg(), e.peak());
        assertThat(e.note()).isEqualTo("전후 7일");
        assertThat(e.version()).isEqualTo("Paper 1.21.5");
        assertThat(e.motdHtml()).contains("이벤트").contains("motd-text");
    }

    @Test
    void effectWithLessThanADayOnEitherSideIsNotCompared() {
        Instant at = Instant.parse("2026-11-20T12:30:00Z");
        List<HourRow> hours = new ArrayList<>(hours("2026-11-19T00:00:00Z", 30, 40, 60));
        hours.addAll(hours("2026-11-21T00:00:00Z", 23, 52, 80));
        UpdateEffect e = PremiumAnalytics.effect(new UpdateGroup(at, "v", null), hours, NOW);
        assertThat(e.compared()).isFalse();
        assertThat(e.lines()).isEmpty();
        assertThat(e.note()).isEqualTo("비교할 기록 부족");
        assertThat(e.motdHtml()).isNull();

        // 내내 오프라인이었던 쪽도 비교하지 않는다
        List<HourRow> offline = new ArrayList<>(hours("2026-11-19T00:00:00Z", 30, 40, 60));
        for (int i = 0; i < 30; i++) {
            offline.add(new HourRow(Instant.parse("2026-11-21T00:00:00Z").plus(Duration.ofHours(i)), 60, 0, 0, 0));
        }
        assertThat(PremiumAnalytics.effect(new UpdateGroup(at, "v", null), offline, NOW).compared()).isFalse();
    }

    @Test
    void recentChangeComparesWhatIsThereSoFar() {
        Instant at = Instant.parse("2026-12-07T00:10:00Z");
        List<HourRow> hours = new ArrayList<>(hours("2026-12-05T00:00:00Z", 30, 20, 30));
        hours.addAll(hours("2026-12-07T01:00:00Z", 40, 10, 15));
        UpdateEffect e = PremiumAnalytics.effect(new UpdateGroup(at, "v", null), hours, NOW);
        assertThat(e.avg()).isEqualTo(new Compare("평균", "20명", "10명", "-50%", PremiumAnalytics.BAD));
        assertThat(e.note()).isEqualTo("변경 후 3일치 (진행 중)");
    }

    // ---------------------------------------------------------------- 성적표

    @Test
    void weeklyReportComparesLastWeekWithThisWeekSoFar() {
        LocalDate prev = LocalDate.of(2026, 11, 30);
        LocalDate cur = LocalDate.of(2026, 12, 7);
        List<HourRow> hours = new ArrayList<>(hours("2026-12-01T00:00:00Z", 10, 50, 70));
        hours.addAll(hours("2026-12-08T00:00:00Z", 10, 60, 90));
        List<DayRow> days = List.of(
                day("2026-12-01", 70, 1440, 1440), day("2026-12-02", 40, 1440, 1426),
                day("2026-12-08", 90, 1440, 1440), day("2026-12-10", 30, 720, 700),
                day("2026-11-29", 999, 1440, 0)); // 지난 주 앞 (일요일)
        List<DayRank> ranks = List.of(rank("2026-12-01", 5, 70, 40), rank("2026-12-02", 7, 40, 40),
                rank("2026-12-08", 3, 90, 40));
        Report r = PremiumAnalytics.report("week", "주간", "지난 주", "이번 주", prev, cur, 7, TODAY, NOW,
                hours, days, ranks, SEOUL);
        assertThat(r.note()).isEqualTo("지난 주 11월 30일~12월 6일 · 이번 주 12월 7일~오늘 (7일 중 4일째)");
        assertThat(r.rows()).containsExactly(
                new Compare("평균 접속자", "50명", "60명", "+20%", PremiumAnalytics.GOOD),
                new Compare("최고 접속자", "70명", "90명", "+29%", PremiumAnalytics.GOOD),
                // (1440 + 1426) / 2880 = 99.51% → 99.5%, (1440 + 700) / 2160 = 99.07% → 99.0%
                new Compare("가동률", "99.5%", "99.0%", "-0.5%p", PremiumAnalytics.BAD),
                new Compare("최고 순위", "5위", "3위", "2계단 상승", PremiumAnalytics.GOOD));
    }

    @Test
    void reportWithoutRecordsShowsDashes() {
        Report r = PremiumAnalytics.report("month", "월간", "지난 달", "이번 달", LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 12, 1), 31, TODAY, NOW, List.of(), List.of(), List.of(), SEOUL);
        assertThat(r.note()).isEqualTo("지난 달 11월 1일~11월 30일 · 이번 달 12월 1일~오늘 (31일 중 10일째)");
        assertThat(r.rows()).extracting(Compare::before).containsOnly("-");
        assertThat(r.rows()).extracting(Compare::change).containsOnly("-");
        assertThat(r.rows()).extracting(Compare::css).containsOnly("");
    }

    @Test
    void compareTexts() {
        assertThat(PremiumAnalytics.percentChange(40.0, 52.0)).isEqualTo("+30%");
        assertThat(PremiumAnalytics.percentChange(40.0, 40.1)).isEqualTo("0%");
        assertThat(PremiumAnalytics.percentChange(0.0, 5.0)).isEqualTo("-");
        assertThat(PremiumAnalytics.percentChange(null, 5.0)).isEqualTo("-");
        assertThat(PremiumAnalytics.avgCompare("평균", 3.5, 3.5)).isEqualTo(new Compare("평균", "3.5명", "3.5명", "0%", ""));
        assertThat(PremiumAnalytics.avgCompare("평균", 0.0, 2.0).css()).isEmpty();
        assertThat(PremiumAnalytics.countCompare("최고", 1000, 1500))
                .isEqualTo(new Compare("최고", "1,000명", "1,500명", "+50%", PremiumAnalytics.GOOD));
        assertThat(PremiumAnalytics.uptimeCompare("가동률", 99.0, 99.0).change()).isEqualTo("0%p");
        assertThat(PremiumAnalytics.uptimeCompare("가동률", 90.0, 99.5))
                .isEqualTo(new Compare("가동률", "90.0%", "99.5%", "+9.5%p", PremiumAnalytics.GOOD));
        assertThat(PremiumAnalytics.rankCompare("최고 순위", 3, 7))
                .isEqualTo(new Compare("최고 순위", "3위", "7위", "4계단 하락", PremiumAnalytics.BAD));
        assertThat(PremiumAnalytics.rankCompare("최고 순위", 3, 3).change()).isEqualTo("변동 없음");
        assertThat(PremiumAnalytics.rankCompare("최고 순위", null, 3))
                .isEqualTo(new Compare("최고 순위", "-", "3위", "-", ""));
    }

    @Test
    void periodHelpersUseOnlyDaysInRange() {
        LocalDate from = LocalDate.of(2026, 12, 1);
        LocalDate to = LocalDate.of(2026, 12, 6);
        List<DayRow> days = List.of(day("2026-12-01", 0, 1440, 0), day("2026-12-07", 99, 1440, 1440),
                day("2026-12-03", 0, 0, 0));
        assertThat(PremiumAnalytics.peak(days, from, to)).isZero(); // 확인은 했지만 0명
        assertThat(PremiumAnalytics.uptime(days, from, to)).isEqualTo(0.0);
        assertThat(PremiumAnalytics.peak(List.of(day("2026-12-03", 0, 0, 0)), from, to)).isNull();
        assertThat(PremiumAnalytics.uptime(List.of(), from, to)).isNull();
        assertThat(PremiumAnalytics.bestRank(List.of(rank("2026-12-07", 1, 5, 5)), from, to)).isNull();
    }

    // ---------------------------------------------------------------- helpers

    private static DayRank rank(String date, int rank, int players, int of) {
        return new DayRank(LocalDate.parse(date), rank, players, of);
    }

    private static HistoryChange change(String kind, String value, String at) {
        return new HistoryChange(kind, value, Instant.parse(at));
    }

    /** start 부터 n 시간, 시간마다 60번 모두 온라인, 평균 avg 명, 최고 max 명 */
    private static List<HourRow> hours(String start, int n, int avg, int max) {
        List<HourRow> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new HourRow(Instant.parse(start).plus(Duration.ofHours(i)), 60, 60, 60L * avg, max));
        }
        return out;
    }

    private static DayRow day(String date, int peak, int checks, int online) {
        return new DayRow(LocalDate.parse(date), peak, null, checks, online);
    }
}
