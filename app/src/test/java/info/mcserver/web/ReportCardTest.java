package info.mcserver.web;

import static info.mcserver.web.ServerTrendsTest.NOW;
import static info.mcserver.web.ServerTrendsTest.TODAY;
import static info.mcserver.web.ServerTrendsTest.hours;
import static info.mcserver.web.ServerTrendsTest.rank;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import info.mcserver.web.ReportCard.Compare;
import info.mcserver.web.SiteQueries.DayRank;
import info.mcserver.web.SiteQueries.DayRow;
import info.mcserver.web.SiteQueries.HourRow;

/** 성적표 계산 (DB 없이). 지금은 서울 2026-12-10(목) 12:00 */
class ReportCardTest {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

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
        ReportCard r = ReportCard.of("week", "주간", "지난 주", "이번 주", prev, cur, 7, TODAY, NOW,
                hours, days, ranks, SEOUL);
        assertThat(r.note()).isEqualTo("지난 주 11월 30일~12월 6일 · 이번 주 12월 7일~오늘 (7일 중 4일째)");
        assertThat(r.rows()).containsExactly(
                new Compare("평균 접속자", "50명", "60명", "+20%", ReportCard.GOOD),
                new Compare("최고 접속자", "70명", "90명", "+29%", ReportCard.GOOD),
                // (1440 + 1426) / 2880 = 99.51% → 99.5%, (1440 + 700) / 2160 = 99.07% → 99.0%
                new Compare("가동률", "99.5%", "99.0%", "-0.5%p", ReportCard.BAD),
                new Compare("최고 순위", "5위", "3위", "2계단 상승", ReportCard.GOOD));
    }

    @Test
    void reportWithoutRecordsShowsDashes() {
        ReportCard r = ReportCard.of("month", "월간", "지난 달", "이번 달", LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 12, 1), 31, TODAY, NOW, List.of(), List.of(), List.of(), SEOUL);
        assertThat(r.note()).isEqualTo("지난 달 11월 1일~11월 30일 · 이번 달 12월 1일~오늘 (31일 중 10일째)");
        assertThat(r.rows()).extracting(Compare::before).containsOnly("-");
        assertThat(r.rows()).extracting(Compare::change).containsOnly("-");
        assertThat(r.rows()).extracting(Compare::css).containsOnly("");
    }

    @Test
    void compareTexts() {
        assertThat(ReportCard.percentChange(40.0, 52.0)).isEqualTo("+30%");
        assertThat(ReportCard.percentChange(40.0, 40.1)).isEqualTo("0%");
        assertThat(ReportCard.percentChange(0.0, 5.0)).isEqualTo("-");
        assertThat(ReportCard.percentChange(null, 5.0)).isEqualTo("-");
        assertThat(ReportCard.avgCompare("평균", 3.5, 3.5)).isEqualTo(new Compare("평균", "3.5명", "3.5명", "0%", ""));
        assertThat(ReportCard.avgCompare("평균", 0.0, 2.0).css()).isEmpty();
        assertThat(ReportCard.countCompare("최고", 1000, 1500))
                .isEqualTo(new Compare("최고", "1,000명", "1,500명", "+50%", ReportCard.GOOD));
        assertThat(ReportCard.uptimeCompare("가동률", 99.0, 99.0).change()).isEqualTo("0%p");
        assertThat(ReportCard.uptimeCompare("가동률", 90.0, 99.5))
                .isEqualTo(new Compare("가동률", "90.0%", "99.5%", "+9.5%p", ReportCard.GOOD));
        assertThat(ReportCard.rankCompare("최고 순위", 3, 7))
                .isEqualTo(new Compare("최고 순위", "3위", "7위", "4계단 하락", ReportCard.BAD));
        assertThat(ReportCard.rankCompare("최고 순위", 3, 3).change()).isEqualTo("변동 없음");
        assertThat(ReportCard.rankCompare("최고 순위", null, 3))
                .isEqualTo(new Compare("최고 순위", "-", "3위", "-", ""));
    }

    @Test
    void periodHelpersUseOnlyDaysInRange() {
        LocalDate from = LocalDate.of(2026, 12, 1);
        LocalDate to = LocalDate.of(2026, 12, 6);
        List<DayRow> days = List.of(day("2026-12-01", 0, 1440, 0), day("2026-12-07", 99, 1440, 1440),
                day("2026-12-03", 0, 0, 0));
        assertThat(ReportCard.peak(days, from, to)).isZero(); // 확인은 했지만 0명
        assertThat(ReportCard.uptime(days, from, to)).isEqualTo(0.0);
        assertThat(ReportCard.peak(List.of(day("2026-12-03", 0, 0, 0)), from, to)).isNull();
        assertThat(ReportCard.uptime(List.of(), from, to)).isNull();
        assertThat(ReportCard.bestRank(List.of(rank("2026-12-07", 1, 5, 5)), from, to)).isNull();
    }

    private static DayRow day(String date, int peak, int checks, int online) {
        return new DayRow(LocalDate.parse(date), peak, null, checks, online);
    }
}
