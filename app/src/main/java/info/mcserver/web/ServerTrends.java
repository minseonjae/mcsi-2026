package info.mcserver.web;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import info.mcserver.web.ReportCard.Compare;
import info.mcserver.web.ReportCard.Window;
import info.mcserver.web.SiteQueries.DayRank;
import info.mcserver.web.SiteQueries.HistoryChange;
import info.mcserver.web.SiteQueries.HourRow;

/**
 * 서버 상세 화면의 순위 추이와 업데이트 효과. 온라인 서버가 적어 아직 보여 줄 내용이 없어서 숨겨 둔다.
 * {@code mcsi.show-trends} 를 true 로 바꾸면 모든 서버 화면에 나온다. 숨긴 동안에는 계산하지 않는다 (SiteCache.trends).
 * 아래 static 함수들은 DB 없이 계산만 한다 (테스트하기 쉽게).
 *
 * @param ranks   날짜별 최고 접속자 순위 (30일, 1년)
 * @param updates 최근 버전·MOTD 변경과 그 전후 7일 비교 (최근 순, 최대 5개)
 */
public record ServerTrends(List<RankRange> ranks, List<UpdateEffect> updates) {

    static final int UPDATE_LIMIT = 5;
    /** 묶기 전에 읽는 변경 기록 수. 함께 바뀐 것끼리 묶이므로 UPDATE_LIMIT 보다 넉넉히 (종류별 최대 100줄이라 싸다) */
    static final int CHANGE_FETCH = 50;
    /** 변경 전후로 비교하는 기간 */
    static final Duration EFFECT_WINDOW = Duration.ofDays(7);
    /** 이 간격 안에 함께 바뀐 버전·MOTD 는 업데이트 한 번으로 본다 (재시작하며 둘 다 바꾸는 경우) */
    static final Duration MERGE_GAP = Duration.ofHours(1);
    /** 비교에 필요한 최소 기록: 변경 전·후 각각 기록이 있는 시간 수 (하루치) */
    static final int MIN_HOURS = 24;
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

    /** 함께 바뀐 버전·MOTD 묶음. 값은 그 묶음에서 가장 최근 값 */
    record UpdateGroup(Instant at, String version, String motd) {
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
        String summary = "최고 " + best.rank() + "위 (" + DAY_LABEL.format(best.date()) + ", " + ReportCard.num(best.players())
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
        Window before = ReportCard.window(hours, changeHour.minus(EFFECT_WINDOW), changeHour);
        Instant afterFrom = changeHour.plus(Duration.ofHours(1));
        Instant afterTo = afterFrom.plus(EFFECT_WINDOW);
        boolean partial = now.isBefore(afterTo);
        Window after = ReportCard.window(hours, afterFrom, partial ? now : afterTo);
        String motd = g.motd() == null ? null : MotdHtml.render(g.motd());
        if (before.hours() < MIN_HOURS || after.hours() < MIN_HOURS
                || before.avg() == null || after.avg() == null) {
            return new UpdateEffect(g.at(), g.version(), motd, null, null, "비교할 기록 부족");
        }
        String note = partial
                ? "변경 후 " + Math.max(1, Duration.between(afterFrom, now).toDays()) + "일치 (진행 중)"
                : "전후 7일";
        return new UpdateEffect(g.at(), g.version(), motd,
                ReportCard.avgCompare("평균", before.avg(), after.avg()),
                ReportCard.countCompare("최고", before.playersMax(), after.playersMax()),
                note);
    }
}
