package info.mcserver.web;

import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import info.mcserver.web.SiteQueries.DayRank;
import info.mcserver.web.SiteQueries.DayRow;
import info.mcserver.web.SiteQueries.HistoryChange;
import info.mcserver.web.SiteQueries.HourRow;

/**
 * 서버 상세 화면의 유료 분석 (순위 추이, 업데이트 효과, 성적표). 유료 서버만 SiteCache 가 회차마다 한 번 만든다
 * (무료 서버는 계산도, 화면에 내보내지도 않는다). 아래 static 함수들은 DB 없이 계산만 한다 (테스트하기 쉽게).
 *
 * @param ranks   날짜별 최고 접속자 순위 (30일, 1년)
 * @param updates 최근 버전·MOTD 변경과 그 전후 7일 비교 (최근 순, 최대 5개)
 * @param reports 성적표 (주간, 월간)
 */
public record PremiumAnalytics(List<RankRange> ranks, List<UpdateEffect> updates, List<Report> reports) {

    static final int UPDATE_LIMIT = 5;
    /** 묶기 전에 읽는 변경 기록 수. 함께 바뀐 것끼리 묶이므로 UPDATE_LIMIT 보다 넉넉히 (종류별 최대 100줄이라 싸다) */
    static final int CHANGE_FETCH = 50;
    /** 변경 전후로 비교하는 기간 */
    static final Duration EFFECT_WINDOW = Duration.ofDays(7);
    /** 이 간격 안에 함께 바뀐 버전·MOTD 는 업데이트 한 번으로 본다 (재시작하며 둘 다 바꾸는 경우) */
    static final Duration MERGE_GAP = Duration.ofHours(1);
    /** 비교에 필요한 최소 기록: 변경 전·후 각각 기록이 있는 시간 수 (하루치) */
    static final int MIN_HOURS = 24;
    static final String GOOD = "chg-good";
    static final String BAD = "chg-bad";
    private static final DateTimeFormatter DAY_LABEL = DateTimeFormatter.ofPattern("M월 d일");

    // ---------------------------------------------------------------- 결과 타입

    /**
     * @param chartJson 순위 그래프 (RankChart), 기록이 없으면 null
     * @param summary   "최고 3위 (12월 9일) · 최근 5위 (12월 11일)", 기록이 없으면 null
     */
    public record RankRange(String key, String label, String chartJson, String summary) {
    }

    /** 순위 그래프 데이터. values 는 순위(null 은 순위에 없던 날), players 는 그날 최고 접속자 */
    public record RankChart(List<String> labels, List<Integer> values, List<Integer> players) {
    }

    record RankData(RankChart chart, String summary) {
    }

    /**
     * 두 기간 비교 한 줄.
     *
     * @param before 앞 기간 값 ("40명", "99.5%", "3위"), 기록 없으면 "-"
     * @param change "+30%", "-0.5%p", "2계단 상승", 비교할 수 없으면 "-"
     * @param css    좋아졌으면 chg-good, 나빠졌으면 chg-bad, 그 외 ""
     */
    public record Compare(String label, String before, String after, String change, String css) {
    }

    /**
     * @param at       바뀐 시각 (함께 바뀐 것 중 가장 이른 시각)
     * @param version  새 버전 글자, 버전은 그대로면 null
     * @param motdHtml 새 MOTD (안전한 HTML), MOTD 는 그대로면 null
     * @param avg      평균 접속자 전후 비교, 기록이 부족하면 null
     * @param peak     최고 접속자 전후 비교, 기록이 부족하면 null
     * @param note     "전후 7일", "변경 후 3일치 (진행 중)", "비교할 기록 부족"
     */
    public record UpdateEffect(Instant at, String version, String motdHtml, Compare avg, Compare peak, String note) {

        public boolean compared() {
            return avg != null;
        }

        /** 화면에 차례로 보여줄 비교 줄 (평균, 최고). 기록이 부족하면 비어 있음 */
        public List<Compare> lines() {
            return avg == null ? List.of() : List.of(avg, peak);
        }
    }

    /**
     * @param previousLabel "지난 주" / "지난 달"
     * @param currentLabel  "이번 주" / "이번 달"
     * @param note          두 기간의 날짜와 진행 정도
     * @param rows          평균 접속자, 최고 접속자, 가동률, 최고 순위
     */
    public record Report(String key, String label, String previousLabel, String currentLabel, String note,
                         List<Compare> rows) {
    }

    /** 함께 바뀐 버전·MOTD 묶음. 값은 그 묶음에서 가장 최근 값 */
    record UpdateGroup(Instant at, String version, String motd) {
    }

    /** 시간별 요약을 합친 값. hours 는 확인 기록이 있는 시간 수 */
    record Window(long onlineChecks, long playersSum, int playersMax, int hours) {

        Double avg() {
            return onlineChecks > 0 ? playersSum / (double) onlineChecks : null;
        }
    }

    // ---------------------------------------------------------------- 순위 추이

    /**
     * from~today (서울 날짜) 순위 그래프. 첫 순위 기록 이전 날짜는 빼고, 그 뒤로 순위에 없던 날은 null (그래프가 끊김).
     * 기간 안에 순위 기록이 없으면 null.
     */
    static RankData rankData(List<DayRank> ranks, LocalDate from, LocalDate today) {
        Map<LocalDate, DayRank> byDate = new HashMap<>();
        LocalDate first = null;
        DayRank best = null;
        DayRank latest = null;
        for (DayRank r : ranks) {
            if (r.date().isBefore(from) || r.date().isAfter(today)) {
                continue;
            }
            byDate.put(r.date(), r);
            if (first == null || r.date().isBefore(first)) {
                first = r.date();
            }
            // 같은 순위면 먼저 세운 기록
            if (best == null || r.rank() < best.rank() || (r.rank() == best.rank() && r.date().isBefore(best.date()))) {
                best = r;
            }
            if (latest == null || r.date().isAfter(latest.date())) {
                latest = r;
            }
        }
        if (first == null) {
            return null;
        }
        List<String> labels = new ArrayList<>();
        List<Integer> values = new ArrayList<>();
        List<Integer> players = new ArrayList<>();
        for (LocalDate d = first; !d.isAfter(today); d = d.plusDays(1)) {
            DayRank r = byDate.get(d);
            labels.add(DAY_LABEL.format(d));
            values.add(r == null ? null : r.rank());
            players.add(r == null ? null : r.players());
        }
        String summary = "최고 " + best.rank() + "위 (" + DAY_LABEL.format(best.date()) + ", " + num(best.players())
                + "명) · 최근 " + latest.rank() + "위 (" + DAY_LABEL.format(latest.date()) + ")";
        return new RankData(new RankChart(labels, values, players), summary);
    }

    // ---------------------------------------------------------------- 업데이트 효과

    /**
     * 바뀐 기록(최근 순)을 MERGE_GAP 안에서 함께 바뀐 것끼리 묶어 최근 limit 개.
     * 묶음 시각은 가장 이른 변경, 값은 종류별로 가장 최근 값.
     */
    static List<UpdateGroup> groupChanges(List<HistoryChange> changes, int limit) {
        List<HistoryChange> sorted = changes.stream()
                .sorted((a, b) -> b.at().compareTo(a.at()))
                .toList();
        List<UpdateGroup> out = new ArrayList<>();
        UpdateGroup cur = null;
        for (HistoryChange c : sorted) {
            boolean version = "VERSION".equals(c.kind());
            if (cur != null && !cur.at().minus(MERGE_GAP).isAfter(c.at())) {
                cur = new UpdateGroup(c.at(),
                        cur.version() != null || !version ? cur.version() : c.value(),
                        cur.motd() != null || version ? cur.motd() : c.value());
                out.set(out.size() - 1, cur);
                continue;
            }
            if (out.size() == limit) {
                break;
            }
            cur = new UpdateGroup(c.at(), version ? c.value() : null, version ? null : c.value());
            out.add(cur);
        }
        return List.copyOf(out);
    }

    /**
     * 변경 전 7일과 후 7일의 평균·최고 접속자. 바뀐 시간(한 시간)은 앞뒤가 섞여 있어 뺀다.
     * 변경 후 7일이 아직 안 지났으면 지금까지로 비교하고, 어느 쪽이든 기록이 하루치(24시간)보다 적거나
     * 내내 오프라인이었으면 "비교할 기록 부족".
     */
    static UpdateEffect effect(UpdateGroup g, List<HourRow> hours, Instant now) {
        Instant changeHour = g.at().truncatedTo(ChronoUnit.HOURS);
        Window before = window(hours, changeHour.minus(EFFECT_WINDOW), changeHour);
        Instant afterFrom = changeHour.plus(Duration.ofHours(1));
        Instant afterTo = afterFrom.plus(EFFECT_WINDOW);
        boolean partial = now.isBefore(afterTo);
        Window after = window(hours, afterFrom, partial ? now : afterTo);
        String motd = g.motd() == null ? null : MotdHtml.render(g.motd());
        if (before.hours() < MIN_HOURS || after.hours() < MIN_HOURS
                || before.avg() == null || after.avg() == null) {
            return new UpdateEffect(g.at(), g.version(), motd, null, null, "비교할 기록 부족");
        }
        String note = partial
                ? "변경 후 " + Math.max(1, Duration.between(afterFrom, now).toDays()) + "일치 (진행 중)"
                : "전후 7일";
        return new UpdateEffect(g.at(), g.version(), motd,
                avgCompare("평균", before.avg(), after.avg()),
                countCompare("최고", before.playersMax(), after.playersMax()),
                note);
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

    // ---------------------------------------------------------------- 성적표

    /**
     * 지난 기간 [prevFrom, curFrom) 과 이번 기간 [curFrom, today] (서울 날짜) 비교. 이번 기간은 진행 중이라 오늘까지.
     *
     * @param curDays 이번 기간 전체 날짜 수 (주 7, 달은 그달 날짜 수)
     */
    static Report report(String key, String label, String prevLabel, String curLabel,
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
        return new Report(key, label, prevLabel, curLabel, note, rows);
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

    private static String num(int n) {
        return NumberFormat.getIntegerInstance(Locale.KOREA).format(n);
    }
}
