package info.mcserver.web;

import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

import info.mcserver.web.SiteQueries.DayRank;
import info.mcserver.web.SiteQueries.DayRow;
import info.mcserver.web.SiteQueries.HourRow;

/**
 * 성적표: 이번 주·이번 달을 지난 기간과 비교한다. 접속자가 줄어든 것까지 그대로 나오므로
 * 그 서버의 인증된 주인에게만 보여 준다 (주인의 서버 관리 화면, OwnerController).
 * 회차마다 SiteCache 가 서버별로 한 번 만든다. 아래 static 함수들은 DB 없이 계산만 한다 (테스트하기 쉽게).
 *
 * @param key           "week" / "month"
 * @param previousLabel "지난 주" / "지난 달"
 * @param currentLabel  "이번 주" / "이번 달"
 * @param note          두 기간의 날짜와 진행 정도
 * @param rows          평균 접속자, 최고 접속자, 가동률, 최고 순위
 */
public record ReportCard(String key, String label, String previousLabel, String currentLabel, String note,
                         List<Compare> rows) {

    static final String GOOD = "chg-good";
    static final String BAD = "chg-bad";
    private static final DateTimeFormatter DAY_LABEL = DateTimeFormatter.ofPattern("M월 d일");

    // ---------------------------------------------------------------- 결과 타입

    /**
     * 두 기간 비교 한 줄.
     *
     * @param before 앞 기간 값 ("40명", "99.5%", "3위"), 기록 없으면 "-"
     * @param change "+30%", "-0.5%p", "2계단 상승", 비교할 수 없으면 "-"
     * @param css    좋아졌으면 chg-good, 나빠졌으면 chg-bad, 그 외 ""
     */
    public record Compare(String label, String before, String after, String change, String css) {
    }

    /** 시간별 요약을 합친 값. hours 는 확인 기록이 있는 시간 수 */
    record Window(long onlineChecks, long playersSum, int playersMax, int hours) {

        Double avg() {
            return onlineChecks > 0 ? playersSum / (double) onlineChecks : null;
        }
    }

    // ---------------------------------------------------------------- 만들기

    /**
     * 지난 기간 [prevFrom, curFrom) 과 이번 기간 [curFrom, today] (서울 날짜) 비교. 이번 기간은 진행 중이라 오늘까지.
     *
     * @param curDays 이번 기간 전체 날짜 수 (주 7, 달은 그달 날짜 수)
     */
    static ReportCard of(String key, String label, String prevLabel, String curLabel,
                         LocalDate prevFrom, LocalDate curFrom, int curDays, LocalDate today, Instant now,
                         List<HourRow> hours, List<DayRow> days, List<DayRank> ranks, ZoneId zone) {
        Instant prevStart = prevFrom.atStartOfDay(zone).toInstant();
        Instant curStart = curFrom.atStartOfDay(zone).toInstant();
        LocalDate prevTo = curFrom.minusDays(1);

        List<Compare> rows = List.of(
                avgCompare("평균 접속자", window(hours, prevStart, curStart).avg(),
                        window(hours, curStart, now.plus(Duration.ofHours(1))).avg()),
                countCompare("최고 접속자", peak(days, prevFrom, prevTo), peak(days, curFrom, today)),
                uptimeCompare("가동률", uptime(days, prevFrom, prevTo), uptime(days, curFrom, today)),
                rankCompare("최고 순위", bestRank(ranks, prevFrom, prevTo), bestRank(ranks, curFrom, today)));

        long dayNo = ChronoUnit.DAYS.between(curFrom, today) + 1;
        String note = prevLabel + " " + DAY_LABEL.format(prevFrom) + "~" + DAY_LABEL.format(prevTo)
                + " · " + curLabel + " " + DAY_LABEL.format(curFrom) + "~오늘 (" + curDays + "일 중 " + dayNo + "일째)";
        return new ReportCard(key, label, prevLabel, curLabel, note, rows);
    }

    /** 기간 안 하루 최고 접속자 중 가장 큰 값. 확인 기록이 없으면 null */
    static Integer peak(List<DayRow> days, LocalDate from, LocalDate to) {
        Integer max = null;
        for (DayRow d : days) {
            if (!d.date().isBefore(from) && !d.date().isAfter(to) && d.checks() > 0) {
                max = max == null ? d.peakPlayers() : Math.max(max, d.peakPlayers());
            }
        }
        return max;
    }

    /** 기간 가동률(%) 소수 한 자리 버림 (일별 가동률 칸과 같은 계산). 확인 기록이 없으면 null */
    static Double uptime(List<DayRow> days, LocalDate from, LocalDate to) {
        long checks = 0;
        long online = 0;
        for (DayRow d : days) {
            if (!d.date().isBefore(from) && !d.date().isAfter(to)) {
                checks += d.checks();
                online += d.onlineChecks();
            }
        }
        return checks > 0 ? online * 1000 / checks / 10.0 : null;
    }

    /** 기간 안 가장 높은 순위 (숫자가 가장 작은). 순위에 든 날이 없으면 null */
    static Integer bestRank(List<DayRank> ranks, LocalDate from, LocalDate to) {
        Integer best = null;
        for (DayRank r : ranks) {
            if (!r.date().isBefore(from) && !r.date().isAfter(to)) {
                best = best == null ? r.rank() : Math.min(best, r.rank());
            }
        }
        return best;
    }

    /** [from, to) 시간별 요약 합계 */
    static Window window(List<HourRow> hours, Instant from, Instant to) {
        long online = 0;
        long sum = 0;
        int max = 0;
        int n = 0;
        for (HourRow h : hours) {
            if (h.at().isBefore(from) || !h.at().isBefore(to) || h.checks() <= 0) {
                continue;
            }
            online += h.onlineChecks();
            sum += h.playersSum();
            max = Math.max(max, h.playersMax());
            n++;
        }
        return new Window(online, sum, max, n);
    }

    // ---------------------------------------------------------------- 비교 글자

    static Compare avgCompare(String label, Double before, Double after) {
        return new Compare(label, before == null ? "-" : Fmt.avgText(before) + "명",
                after == null ? "-" : Fmt.avgText(after) + "명", percentChange(before, after), tone(before, after));
    }

    static Compare countCompare(String label, Integer before, Integer after) {
        Double b = before == null ? null : before.doubleValue();
        Double a = after == null ? null : after.doubleValue();
        return new Compare(label, before == null ? "-" : num(before) + "명", after == null ? "-" : num(after) + "명",
                percentChange(b, a), tone(b, a));
    }

    /** 가동률은 % 끼리의 차이라 %p 로 */
    static Compare uptimeCompare(String label, Double before, Double after) {
        String change = "-";
        String css = "";
        if (before != null && after != null) {
            double diff = Math.round((after - before) * 10) / 10.0;
            change = diff == 0 ? "0%p" : String.format(Locale.ROOT, "%+.1f%%p", diff);
            css = diff > 0 ? GOOD : diff < 0 ? BAD : "";
        }
        return new Compare(label, before == null ? "-" : pctText(before), after == null ? "-" : pctText(after),
                change, css);
    }

    /** 순위는 숫자가 작아질수록 좋아진 것 */
    static Compare rankCompare(String label, Integer before, Integer after) {
        String change = "-";
        String css = "";
        if (before != null && after != null) {
            int diff = before - after;
            change = diff == 0 ? "변동 없음" : Math.abs(diff) + "계단 " + (diff > 0 ? "상승" : "하락");
            css = diff > 0 ? GOOD : diff < 0 ? BAD : "";
        }
        return new Compare(label, before == null ? "-" : before + "위", after == null ? "-" : after + "위", change, css);
    }

    /** 변화율(%) 반올림: "+30%", "-12%", "0%". 앞 값이 없거나 0 이면 "-" */
    static String percentChange(Double before, Double after) {
        if (before == null || after == null || before <= 0) {
            return "-";
        }
        long pct = Math.round((after - before) * 100 / before);
        return pct == 0 ? "0%" : (pct > 0 ? "+" : "") + pct + "%";
    }

    /** 늘었으면 좋음, 줄었으면 나쁨. 반올림한 변화율이 0% 면 색 없음 */
    private static String tone(Double before, Double after) {
        String pct = percentChange(before, after);
        return pct.startsWith("+") ? GOOD : pct.startsWith("-") && !pct.equals("-") ? BAD : "";
    }

    private static String pctText(double percent) {
        return String.format(Locale.ROOT, "%.1f%%", percent);
    }

    static String num(int n) {
        return NumberFormat.getIntegerInstance(Locale.KOREA).format(n);
    }
}
