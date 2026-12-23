package info.mcserver.web;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import info.mcserver.web.SiteQueries.DayRow;
import info.mcserver.web.SiteQueries.HourRow;
import info.mcserver.web.SiteQueries.Outage;

/**
 * 서버 상세 화면의 추가 통계 (요약 숫자, 요일별 최고·시간대 히트맵, 일별 기록, 응답 속도, 장애 기록).
 * 수집 회차마다 SiteCache 가 서버별로 한 번 만든다. 화면의 각 칸은 서로 독립이라 필요 없는 건 따로 뺄 수 있다.
 * 아래 static 함수들은 DB 없이 계산만 한다 (테스트하기 쉽게).
 *
 * @param avgPlayers 최근 7일, 온라인일 때 평균 접속자. 기록 없으면 null
 * @param busyHour   최근 7일 평균 접속자가 가장 많은 시간대 (서울 기준). 기록 없으면 null
 * @param streak     연속 가동 / 오프라인 지속 시간
 * @param week       최근 7일 장애 수와 총 중단 시간
 * @param rank       실시간 접속자 순위
 * @param weekdays   요일별 하루 최고 접속자와 그 시각
 * @param heatmap    요일·시간대별 평균 접속자
 * @param daily      일별 최고 접속자·가동률 (기간별)
 * @param pingJson   최근 7일 시간별 평균 응답 속도 그래프. 기록 없으면 null
 * @param outages    최근 outageDays 일 장애 목록 (최근 순, 최대 10개)
 * @param outageCount 최근 outageDays 일의 장애 수. 목록보다 많으면 화면에 "N건 중 최근 10건" 으로 적는다
 */
public record ServerStats(Double avgPlayers, BusyHour busyHour, Streak streak, Downtime week, Rank rank,
                          WeekdayPeaks weekdays, Heatmap heatmap, List<DailyRange> daily, String pingJson,
                          List<OutageEntry> outages, int outageDays, int outageCount) {

    static final int HEAT_LEVELS = 5;
    /** 요일별 막대 길이 단계 (5% 단위, wd-bar-0 ~ wd-bar-20) */
    static final int BAR_STEPS = 20;
    static final int OUTAGE_LIMIT = 10;
    private static final String[] DAY_NAMES = {"월", "화", "수", "목", "금", "토", "일"};
    private static final DateTimeFormatter DAY_LABEL = DateTimeFormatter.ofPattern("M월 d일");
    private static final DateTimeFormatter HOUR_LABEL = DateTimeFormatter.ofPattern("MM/dd HH시");

    // ---------------------------------------------------------------- 결과 타입

    /** @param avg 그 시간대 평균 접속자 */
    public record BusyHour(int hour, double avg) {
    }

    public enum StreakKind {
        /** 확인 전이거나 알 수 없음 */
        NONE,
        /** 온라인. duration 은 마지막 장애(또는 기록 시작) 이후 */
        UP,
        /** 온라인. 1분 기록이 남아 있는 기간(30일) 내내 장애가 없었음 */
        UP_OVER,
        /** 오프라인. duration 은 마지막 온라인 이후 (모르면 null) */
        DOWN
    }

    /** @param note 작은 글씨 설명 (DOWN 은 화면에서 "N시간째" 로 바꿔 보여준다) */
    public record Streak(StreakKind kind, Duration duration, String note) {
    }

    /** @param count 장애 수, total 총 중단 시간 (구간 밖으로 걸친 부분은 뺌) */
    public record Downtime(int count, Duration total) {
    }

    /** @param rank 순위, 순위에 없으면 null. of 는 순위에 든 온라인 서버 수 */
    public record Rank(Integer rank, int of, String note) {
    }

    /**
     * @param label   "최근 4주"
     * @param rows    월~일 7줄, 줄마다 0~23시 24칸
     * @param min     기록이 있는 칸 중 가장 낮은 평균, 없으면 null
     * @param max     가장 높은 평균, 없으면 null
     * @param summary 화면 낭독기용 요약
     */
    public record Heatmap(String label, List<HeatRow> rows, Double min, Double max, String summary) {

        public boolean empty() {
            return max == null;
        }
    }

    public record HeatRow(String day, List<HeatCell> cells) {
    }

    /**
     * @param label "최근 4주"
     * @param rows  월~일 7줄
     */
    public record WeekdayPeaks(String label, List<WeekdayPeak> rows) {

        public boolean empty() {
            return rows.stream().allMatch(r -> r.players() == null);
        }
    }

    /**
     * @param day     "월" ~ "일"
     * @param players 그 요일 날짜들의 하루 최고 접속자 중 가장 큰 값, 기록 없으면 null
     * @param date    그 기록의 날짜 (서울), 기록 없으면 null
     * @param when    "12월 9일 (화) 21:14". 0명이라 시각이 없으면 날짜만, 기록 없으면 null
     * @param bar     막대 길이 wd-bar-0 ~ wd-bar-20 (가장 많은 요일 대비, 5% 단위)
     * @param top     가장 많은 요일 (같으면 모두, 0명뿐이면 없음)
     */
    public record WeekdayPeak(String day, Integer players, LocalDate date, String when, String bar, boolean top) {
    }

    /** @param css heat-none (기록 없음) 또는 heat-1 ~ heat-5 */
    public record HeatCell(int hour, Double avg, String css, String title) {
    }

    /**
     * @param chartJson 일별 최고 접속자 막대 그래프, 기록 없으면 null
     * @param days      일별 가동률 칸 (그래프와 같은 날짜들)
     * @param uptimeSummary 가동률 칸 요약 (화면 낭독기용)
     * @param dense     1년처럼 칸이 많아 여러 줄로 감싸는지
     */
    public record DailyRange(String key, String label, String chartJson, List<UptimeDay> days,
                             String uptimeSummary, boolean dense) {
    }

    /** @param css up-good (99% 이상) / up-warn (90% 이상) / up-bad / up-none (기록 없음) */
    public record UptimeDay(String css, String title) {
    }

    /** 막대 그래프 데이터. values 의 null 은 기록 없는 날, times 는 최고 접속자 시각 (HH:mm) */
    public record BarData(List<String> labels, List<Integer> values, List<String> times) {
    }

    /**
     * @param end     다시 온라인이 된 시각, 진행 중이면 null
     * @param clipped 보여주는 기간(또는 기록) 앞부터 이어진 장애. start 는 기간 시작, duration 은 기간 안 부분만
     */
    public record OutageEntry(Instant start, Instant end, Duration duration, boolean clipped) {

        public boolean ongoing() {
            return end == null;
        }
    }

    // ---------------------------------------------------------------- 계산

    /** 온라인일 때 평균 접속자 = 접속자 합 / 온라인 확인 수 */
    static Double averagePlayers(List<HourRow> hours) {
        long sum = 0;
        long online = 0;
        for (HourRow h : hours) {
            sum += h.playersSum();
            online += h.onlineChecks();
        }
        return online > 0 ? sum / (double) online : null;
    }

    /** 서울 기준 시(0~23)별 평균 접속자가 가장 높은 시간대. 같으면 이른 시간 */
    static BusyHour busiestHour(List<HourRow> hours, ZoneId zone) {
        long[] sum = new long[24];
        long[] online = new long[24];
        for (HourRow h : hours) {
            int hour = LocalDateTime.ofInstant(h.at(), zone).getHour();
            sum[hour] += h.playersSum();
            online[hour] += h.onlineChecks();
        }
        BusyHour best = null;
        for (int hour = 0; hour < 24; hour++) {
            if (online[hour] == 0) {
                continue;
            }
            double avg = sum[hour] / (double) online[hour];
            if (best == null || avg > best.avg()) {
                best = new BusyHour(hour, avg);
            }
        }
        return best;
    }

    /**
     * 히트맵 칸 단계 1~5 (기록이 있는 칸의 최저~최고를 5등분). 모든 칸이 같으면 0명일 땐 1, 아니면 5
     */
    static int heatLevel(double value, double min, double max) {
        if (max <= min) {
            return value > 0 ? HEAT_LEVELS : 1;
        }
        double ratio = (value - min) / (max - min);
        return 1 + Math.clamp((int) (ratio * HEAT_LEVELS), 0, HEAT_LEVELS - 1);
    }

    /** 요일(월~일) × 시(0~23) 평균 접속자 히트맵. 서울 기준. 온라인 기록이 없는 칸은 "기록 없음" */
    static Heatmap heatmap(List<HourRow> hours, ZoneId zone, String label) {
        long[][] sum = new long[7][24];
        long[][] online = new long[7][24];
        for (HourRow h : hours) {
            LocalDateTime local = LocalDateTime.ofInstant(h.at(), zone);
            int d = local.getDayOfWeek().getValue() - 1;
            sum[d][local.getHour()] += h.playersSum();
            online[d][local.getHour()] += h.onlineChecks();
        }
        Double min = null;
        Double max = null;
        int bestDay = -1;
        int bestHour = -1;
        for (int d = 0; d < 7; d++) {
            for (int hour = 0; hour < 24; hour++) {
                if (online[d][hour] == 0) {
                    continue;
                }
                double avg = sum[d][hour] / (double) online[d][hour];
                min = min == null ? avg : Math.min(min, avg);
                if (max == null || avg > max) {
                    max = avg;
                    bestDay = d;
                    bestHour = hour;
                }
            }
        }
        List<HeatRow> rows = new ArrayList<>(7);
        for (int d = 0; d < 7; d++) {
            List<HeatCell> cells = new ArrayList<>(24);
            for (int hour = 0; hour < 24; hour++) {
                String slot = DAY_NAMES[d] + " " + hour + "시";
                if (online[d][hour] == 0) {
                    cells.add(new HeatCell(hour, null, "heat-none", slot + " · 기록 없음"));
                } else {
                    double avg = sum[d][hour] / (double) online[d][hour];
                    cells.add(new HeatCell(hour, avg, "heat-" + heatLevel(avg, min, max),
                            slot + " · 평균 " + Fmt.avgText(avg) + "명"));
                }
            }
            rows.add(new HeatRow(DAY_NAMES[d], List.copyOf(cells)));
        }
        String summary = max == null
                ? label + " 요일·시간대별 접속자 기록이 없습니다."
                : label + " 요일·시간대별 평균 접속자. 가장 붐비는 때는 " + DAY_NAMES[bestDay] + "요일 " + bestHour
                        + "시 (평균 " + Fmt.avgText(max) + "명), 가장 한산한 시간대 평균은 " + Fmt.avgText(min) + "명입니다.";
        return new Heatmap(label, List.copyOf(rows), min, max, summary);
    }

    /**
     * 요일(월~일)별 하루 최고 접속자의 최댓값과 그 날짜·시각. from~today (서울 날짜) 일별 기록에서 고른다.
     * 요일은 stat_date(서울 날짜) 기준, 시각은 peak_at 을 서울 시각으로. 같은 값이면 먼저 세운 기록.
     */
    static WeekdayPeaks weekdayPeaks(List<DayRow> rows, LocalDate from, LocalDate today, ZoneId zone, String label) {
        DayRow[] best = new DayRow[7];
        for (DayRow r : rows) {
            if (r.date().isBefore(from) || r.date().isAfter(today) || r.checks() <= 0) {
                continue;
            }
            int d = r.date().getDayOfWeek().getValue() - 1;
            DayRow b = best[d];
            if (b == null || r.peakPlayers() > b.peakPlayers()
                    || (r.peakPlayers() == b.peakPlayers() && r.date().isBefore(b.date()))) {
                best[d] = r;
            }
        }
        int max = 0;
        for (DayRow b : best) {
            if (b != null) {
                max = Math.max(max, b.peakPlayers());
            }
        }
        DateTimeFormatter hhmm = DateTimeFormatter.ofPattern("HH:mm").withZone(zone);
        List<WeekdayPeak> out = new ArrayList<>(7);
        for (int d = 0; d < 7; d++) {
            DayRow b = best[d];
            if (b == null) {
                out.add(new WeekdayPeak(DAY_NAMES[d], null, null, null, "wd-bar-0", false));
                continue;
            }
            String when = DAY_LABEL.format(b.date()) + " (" + DAY_NAMES[d] + ")"
                    + (b.peakAt() == null ? "" : " " + hhmm.format(b.peakAt()));
            out.add(new WeekdayPeak(DAY_NAMES[d], b.peakPlayers(), b.date(), when,
                    "wd-bar-" + barStep(b.peakPlayers(), max), max > 0 && b.peakPlayers() == max));
        }
        return new WeekdayPeaks(label, List.copyOf(out));
    }

    /** 막대 길이 단계 0~20. 1명이라도 있으면 최소 1단계 (0명과 구분) */
    static int barStep(int value, int max) {
        if (value <= 0 || max <= 0) {
            return 0;
        }
        return Math.clamp(Math.round(value * (float) BAR_STEPS / max), 1, BAR_STEPS);
    }

    /**
     * [from, now] 구간의 장애 수와 총 중단 시간. 구간 앞으로 걸친 장애는 걸친 만큼만 센다.
     * 진행 중인 장애는 지금까지로 계산한다.
     */
    static Downtime downtime(List<Outage> outages, Instant from, Instant now) {
        int count = 0;
        Duration total = Duration.ZERO;
        for (Outage o : outages) {
            Instant end = o.end() == null ? now : o.end();
            if (!end.isAfter(from)) {
                continue;
            }
            Instant start = o.start().isBefore(from) ? from : o.start();
            count++;
            total = total.plus(Duration.between(start, end));
        }
        return new Downtime(count, total);
    }

    /**
     * 연속 가동 시간. 온라인이면 마지막으로 끝난 장애 이후 (한 번 놓친 핑은 장애가 아님).
     * 기록 기간 안에 장애가 없으면, 기록이 기간 처음부터 있었을 땐 "기간 이상", 아니면 첫 기록 이후.
     * 오프라인이면 마지막 온라인 이후.
     *
     * @param outages     scanFrom 이후 장애 (순서 무관)
     * @param firstRecord scanFrom 이후 첫 1분 기록, 없으면 null
     */
    static Streak streak(ServerView s, List<Outage> outages, Instant scanFrom, Instant firstRecord, Instant now,
                         int scanDays) {
        if (!s.checked()) {
            return new Streak(StreakKind.NONE, null, "확인 전");
        }
        if (!s.online()) {
            return s.lastOnlineAt() == null
                    ? new Streak(StreakKind.DOWN, null, "온라인 기록 없음")
                    : new Streak(StreakKind.DOWN, Duration.between(s.lastOnlineAt(), now), null);
        }
        Instant lastEnd = outages.stream().map(Outage::end).filter(e -> e != null)
                .max(Instant::compareTo).orElse(null);
        if (lastEnd != null) {
            return new Streak(StreakKind.UP, Duration.between(lastEnd, now), "마지막 장애 이후");
        }
        // 기록이 구간 시작 무렵(1시간 이내)부터 있었다면 구간 내내 장애가 없었던 것
        if (firstRecord == null || firstRecord.isBefore(scanFrom.plus(Duration.ofHours(1)))) {
            return new Streak(StreakKind.UP_OVER, null, "최근 " + scanDays + "일 장애 없음");
        }
        return new Streak(StreakKind.UP, Duration.between(firstRecord, now), "기록 시작 이후");
    }

    /**
     * 장애 목록: [from, now] 와 겹치는 것, 최근 시작 순, 최대 limit 개.
     * downtime() 과 같이 from 앞으로 걸친 장애는 from 부터로 자르고 clipped 로 표시한다
     * (요약 숫자의 총 중단 시간과 맞게)
     */
    static List<OutageEntry> outageList(List<Outage> outages, Instant from, Instant now, int limit) {
        return outages.stream()
                .filter(o -> o.end() == null || o.end().isAfter(from))
                .sorted((a, b) -> b.start().compareTo(a.start()))
                .limit(limit)
                .map(o -> {
                    boolean cut = o.start().isBefore(from);
                    Instant start = cut ? from : o.start();
                    return new OutageEntry(start, o.end(), Duration.between(start, o.end() == null ? now : o.end()),
                            cut || o.clipped());
                })
                .toList();
    }

    /**
     * 가동률(%) 소수 한 자리, 버림. 칸 색과 설명 글자가 같은 값을 쓴다
     * (반올림하면 98.96% 가 "99.0%" 로 보이면서 색은 99% 미만이 된다)
     */
    static double uptimePercent(int onlineChecks, int checks) {
        return onlineChecks * 1000L / checks / 10.0;
    }

    /** 가동률 칸 색 단계. percent 는 uptimePercent() 값 */
    static String uptimeCss(Double percent) {
        if (percent == null) {
            return "up-none";
        }
        return percent >= 99 ? "up-good" : percent >= 90 ? "up-warn" : "up-bad";
    }

    /**
     * from~today (서울 날짜) 일별 최고 접속자 막대와 가동률 칸. 첫 기록 이전 날짜는 빼고(막 등록된 서버),
     * 그 뒤로 기록이 없는 날은 막대를 비우고(0 이 아님) 가동률 칸은 "기록 없음".
     * 기록이 하나도 없으면 null.
     */
    static DailyData daily(List<DayRow> rows, LocalDate from, LocalDate today, ZoneId zone) {
        Map<LocalDate, DayRow> byDate = new HashMap<>();
        LocalDate first = null;
        for (DayRow r : rows) {
            if (r.date().isBefore(from) || r.date().isAfter(today) || r.checks() <= 0) {
                continue;
            }
            byDate.put(r.date(), r);
            if (first == null || r.date().isBefore(first)) {
                first = r.date();
            }
        }
        if (first == null) {
            return null;
        }
        DateTimeFormatter hhmm = DateTimeFormatter.ofPattern("HH:mm").withZone(zone);
        List<String> labels = new ArrayList<>();
        List<Integer> values = new ArrayList<>();
        List<String> times = new ArrayList<>();
        List<UptimeDay> days = new ArrayList<>();
        for (LocalDate d = first; !d.isAfter(today); d = d.plusDays(1)) {
            String label = DAY_LABEL.format(d);
            DayRow r = byDate.get(d);
            labels.add(label);
            values.add(r == null ? null : r.peakPlayers());
            times.add(r == null || r.peakAt() == null ? null : hhmm.format(r.peakAt()));
            Double pct = r == null ? null : uptimePercent(r.onlineChecks(), r.checks());
            days.add(new UptimeDay(uptimeCss(pct), pct == null
                    ? label + " 기록 없음"
                    : label + " 가동률 " + String.format(Locale.ROOT, "%.1f%%", pct)));
        }
        return new DailyData(new BarData(labels, values, times), List.copyOf(days), uptimeSummary(days));
    }

    /** 화면 낭독기용 가동률 칸 요약: "가동률 99% 이상 5일, 90% 이상 1일, 90% 미만 0일, 기록 없음 1일" */
    static String uptimeSummary(List<UptimeDay> days) {
        Map<String, Integer> counts = new HashMap<>();
        days.forEach(d -> counts.merge(d.css(), 1, Integer::sum));
        return "일별 가동률: 99% 이상 " + counts.getOrDefault("up-good", 0) + "일, 90% 이상 "
                + counts.getOrDefault("up-warn", 0) + "일, 90% 미만 " + counts.getOrDefault("up-bad", 0)
                + "일, 기록 없음 " + counts.getOrDefault("up-none", 0) + "일";
    }

    record DailyData(BarData bars, List<UptimeDay> days, String uptimeSummary) {
    }

    /**
     * 최근 시간별 평균 응답 속도(ms). 첫 기록부터 지금까지 한 시간씩, 응답 기록이 없는 시간은 null (그래프가 끊김).
     * 응답 기록이 하나도 없으면 null.
     */
    static SiteCache.ChartData pingSeries(List<HourRow> hours, Instant now, ZoneId zone) {
        TreeMap<LocalDateTime, Integer> byHour = new TreeMap<>();
        boolean any = false;
        for (HourRow h : hours) {
            LocalDateTime local = LocalDateTime.ofInstant(h.at(), zone).truncatedTo(ChronoUnit.HOURS);
            Integer ms = h.pingChecks() > 0 ? (int) Math.round(h.pingSum() / (double) h.pingChecks()) : null;
            byHour.put(local, ms);
            any |= ms != null;
        }
        if (!any) {
            return null;
        }
        LocalDateTime last = LocalDateTime.ofInstant(now, zone).truncatedTo(ChronoUnit.HOURS);
        if (last.isBefore(byHour.lastKey())) {
            last = byHour.lastKey();
        }
        List<String> labels = new ArrayList<>();
        List<Integer> values = new ArrayList<>();
        for (LocalDateTime at = byHour.firstKey(); !at.isAfter(last); at = at.plusHours(1)) {
            labels.add(HOUR_LABEL.format(at));
            values.add(byHour.get(at));
        }
        return new SiteCache.ChartData(labels, values);
    }
}
