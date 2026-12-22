package info.mcserver.web;

import java.text.Normalizer;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;
import info.mcserver.collector.CollectorService.RoundSummary;
import info.mcserver.web.SiteQueries.Peak;
import info.mcserver.web.SiteQueries.SeriesPoint;
import info.mcserver.web.SiteQueries.StatusRow;
import tools.jackson.databind.json.JsonMapper;

/**
 * 화면에 필요한 값을 수집 회차마다 한 번 계산해 메모리에 들고 있는다.
 * 데이터는 1분에 한 번만 바뀌므로, 방문자가 많아도 요청마다 DB 를 집계하지 않는다.
 */
@Component
public class SiteCache {

    private static final Logger log = LoggerFactory.getLogger(SiteCache.class);

    static final Duration CHART_RANGE = Duration.ofHours(24);
    static final Duration CHART_BUCKET = Duration.ofMinutes(5);
    static final int UPTIME_DAYS = 30;
    private static final int VERSION_SLICES = 7;
    static final int FREE_DAYS = 7;
    static final int PREMIUM_DAYS = 365;
    static final int HISTORY_LIMIT = 10;
    /** 요약 숫자·응답 속도 그래프 기간 */
    static final int SUMMARY_DAYS = 7;
    /** 요일별 최고·히트맵 기간: 무료 7일, 유료 4주. 히트맵(시간대별)은 유료만 */
    static final int HEAT_FREE_DAYS = 7;
    static final int HEAT_PREMIUM_DAYS = 28;
    /** 장애를 찾는 기간 (1분 기록 보관 기간) */
    static final int OUTAGE_SCAN_DAYS = 30;
    /** 끝난 장애 목록을 30일 전체에서 다시 찾는 간격. 그 사이에는 마지막 온라인 확인 이후만 찾는다 */
    static final Duration OUTAGE_FULL_SCAN_EVERY = Duration.ofHours(1);

    /** 장기 그래프 기간과 묶음 단위 */
    enum RangeType {
        WEEK("7d", "7일", 7, 1), MONTH("30d", "30일", 30, 4), YEAR("1y", "1년", 365, 24);

        final String key;
        final String label;
        final int days;
        final int bucketHours;

        RangeType(String key, String label, int days, int bucketHours) {
            this.key = key;
            this.label = label;
            this.days = days;
            this.bucketHours = bucketHours;
        }
    }

    private final SiteQueries queries;
    private final Clock clock;
    private final ZoneId zone;
    private final JsonMapper json;
    private final DateTimeFormatter hourMinute;

    private volatile Snapshot snapshot;
    /** 서버 상세 그래프. 회차가 바뀌면 비운다. */
    private final Map<Long, String> serverCharts = new ConcurrentHashMap<>();
    /** 서버 장기 그래프·버전/MOTD 기록. 회차가 바뀌면 비운다. 만든 회차(Snapshot)와 함께 둔다 */
    private final Map<Long, RoundEntry<LongTerm>> longTerms = new ConcurrentHashMap<>();
    /** 서버 상세 추가 통계. 회차가 바뀌면 비운다. 만든 회차(Snapshot)와 함께 둔다 */
    private final Map<Long, RoundEntry<ServerStats>> serverStats = new ConcurrentHashMap<>();
    /** 유료 분석 (유료 서버만). 회차가 바뀌면 비운다. 만든 회차(Snapshot)와 함께 둔다 */
    private final Map<Long, RoundEntry<PremiumAnalytics>> analytics = new ConcurrentHashMap<>();
    /**
     * 서버별 끝난 장애 목록. 끝난 장애는 바뀌지 않으므로 회차가 바뀌어도 비우지 않는다
     * (회차마다 1분 기록 30일치를 다시 훑지 않게). 1분 기록은 뒤에 붙기만 한다고 본다.
     */
    private final Map<Long, OutageScan> outageScans = new ConcurrentHashMap<>();

    public SiteCache(SiteQueries queries, Clock clock, McsiProperties props, JsonMapper json) {
        this.queries = queries;
        this.clock = clock;
        this.zone = props.zone();
        this.json = json;
        this.hourMinute = DateTimeFormatter.ofPattern("HH:mm").withZone(zone);
    }

    public Snapshot get() {
        Snapshot s = snapshot;
        return s != null ? s : loadIfAbsent();
    }

    /** 비어 있을 때 동시에 들어온 요청들이 차례로 다시 계산하지 않도록, 잠금 안에서 한 번 더 확인 */
    private synchronized Snapshot loadIfAbsent() {
        Snapshot s = snapshot;
        return s != null ? s : refresh();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.warn("initial site cache refresh failed; will retry on first request", e);
        }
    }

    @EventListener
    public void onRound(RoundSummary round) {
        refresh();
    }

    public synchronized Snapshot refresh() {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, zone);
        LocalDate yesterday = today.minusDays(1);

        List<StatusRow> rows = queries.servers();
        Map<Long, Peak> todayPeaks = queries.dailyPeaks(today);
        Map<Long, Peak> yesterdayPeaks = queries.dailyPeaks(yesterday);
        Map<Long, Double> uptime = queries.uptimeSince(today.minusDays(UPTIME_DAYS - 1));
        var latest = queries.latestGlobal();
        int totalPlayers = latest.map(SiteQueries.GlobalPoint::totalPlayers).orElse(0);

        List<ServerView> servers = new ArrayList<>(rows.size());
        for (StatusRow r : rows) {
            Peak todayPeak = todayPeaks.get(r.id());
            Peak yesterdayPeak = yesterdayPeaks.get(r.id());
            int players = r.online() && r.players() != null ? r.players() : 0;
            servers.add(new ServerView(
                    r.id(), r.name(), r.host(), r.port(), r.banned(),
                    r.lastCheckedAt() != null, r.online(),
                    r.online() ? r.players() : null, r.maxPlayers(), r.online() ? r.pingMs() : null,
                    r.version(), r.protocol(), MotdHtml.render(r.motd()), r.hasFavicon(), r.srvUsed(),
                    r.lastCheckedAt(), r.lastOnlineAt(),
                    r.allTimePeak(), todayPeak, yesterdayPeak,
                    uptime.get(r.id()), peakChange(todayPeak, yesterdayPeak),
                    // 밴 서버는 전체 합계에 들어가지 않으므로 비율도 0
                    !r.banned() && totalPlayers > 0 ? players / (double) totalPlayers : 0,
                    r.premiumUntil() != null && r.premiumUntil().isAfter(now),
                    r.premiumUntil() != null && r.premiumUntil().isAfter(now) ? r.premiumUntil() : null));
        }

        Map<String, ServerView> byName = new HashMap<>();
        servers.forEach(s -> byName.put(key(s.name()), s));

        var home = new Home(
                totalPlayers,
                latest.map(SiteQueries.GlobalPoint::onlineServers).orElse(0),
                servers.size(),
                queries.globalPeakAllTime().orElse(null),
                queries.globalPeak(startOf(today), startOf(today.plusDays(1))).orElse(null),
                queries.globalPeak(startOf(yesterday), startOf(today)).orElse(null),
                toJson(bucket(queries.globalSince(now.minus(CHART_RANGE)).stream()
                        .map(p -> new SeriesPoint(p.at(), p.totalPlayers())).toList(), now.minus(CHART_RANGE), now)),
                versions(servers),
                queries.activeNotices(),
                latest.map(SiteQueries.GlobalPoint::at).orElse(null),
                queries.firstRecordDate().orElse(null));

        Snapshot s = new Snapshot(List.copyOf(servers), Map.copyOf(byName), home, rankings(servers));
        snapshot = s;
        serverCharts.clear();
        longTerms.clear();
        serverStats.clear();
        analytics.clear();
        // 삭제된 서버의 장애 목록은 버린다
        outageScans.keySet().retainAll(Set.copyOf(servers.stream().map(ServerView::id).toList()));
        return s;
    }

    /** 서버 상세 접속자 그래프(JSON). 같은 회차 안에서는 한 번만 계산한다. */
    public String serverChart(long serverId) {
        return serverCharts.computeIfAbsent(serverId, id -> {
            Instant now = clock.instant();
            Instant from = now.minus(CHART_RANGE);
            return toJson(bucket(queries.serverSince(id, from), from, now));
        });
    }

    /** 장기 그래프와 버전·MOTD 기록. 무료 서버는 최근 7일까지만. server 는 snap 에서 찾은 값 */
    public LongTerm longTerm(Snapshot snap, ServerView server) {
        return perRound(longTerms, snap, server.id(), () -> buildLongTerm(server));
    }

    /**
     * 회차마다 한 번만 계산하는 서버별 값. 요청이 읽은 회차(snap)와 같은 회차에 만든 값만 돌려준다.
     * 요청이 옛 회차를 읽은 뒤 refresh 가 끼어들면, 옛 값으로 새 회차 칸을 채우지 않고 그 요청만을 위해 따로 계산한다.
     */
    private <T> T perRound(Map<Long, RoundEntry<T>> map, Snapshot snap, long id, Supplier<T> build) {
        RoundEntry<T> e = map.compute(id, (k, old) ->
                old != null && (old.snap() == snap || snap != snapshot) ? old : new RoundEntry<>(snap, build.get()));
        return e.snap() == snap ? e.value() : build.get();
    }

    private record RoundEntry<T>(Snapshot snap, T value) {
    }

    private LongTerm buildLongTerm(ServerView server) {
        Instant now = clock.instant();
        int allowedDays = server.premium() ? PREMIUM_DAYS : FREE_DAYS;
        List<SiteQueries.HourRow> hours = queries.hourlySince(server.id(), now.minus(Duration.ofDays(allowedDays)));

        List<Range> ranges = new ArrayList<>();
        for (RangeType type : RangeType.values()) {
            if (type.days > allowedDays) {
                ranges.add(new Range(type.key, type.label, true, null, null));
                continue;
            }
            Instant from = now.minus(Duration.ofDays(type.days));
            List<SiteQueries.HourRow> in = hours.stream().filter(h -> !h.at().isBefore(from)).toList();
            long checks = in.stream().mapToLong(SiteQueries.HourRow::checks).sum();
            long online = in.stream().mapToLong(SiteQueries.HourRow::onlineChecks).sum();
            ranges.add(new Range(type.key, type.label, false,
                    in.isEmpty() ? null : json.writeValueAsString(rollUp(in, type, now)),
                    checks > 0 ? online / (double) checks : null));
        }

        Instant since = now.minus(Duration.ofDays(allowedDays));
        List<HistoryEntry> versions = queries.history(server.id(), "VERSION", since, HISTORY_LIMIT).stream()
                .map(h -> new HistoryEntry(h.value(), h.firstSeen(), h.lastSeen())).toList();
        List<HistoryEntry> motds = queries.history(server.id(), "MOTD", since, HISTORY_LIMIT).stream()
                .map(h -> new HistoryEntry(MotdHtml.render(h.value()), h.firstSeen(), h.lastSeen())).toList();
        return new LongTerm(allowedDays, List.copyOf(ranges), versions, motds);
    }

    /**
     * 서버 상세 추가 통계 (요약 숫자, 히트맵, 일별 기록, 응답 속도, 장애). 같은 회차 안에서는 한 번만 계산한다.
     * server 는 snap 에서 찾은 값 (온라인 여부·순위가 같은 회차 기준이 되게)
     */
    public ServerStats serverStats(Snapshot snap, ServerView server) {
        return perRound(serverStats, snap, server.id(), () -> buildStats(snap, server));
    }

    private ServerStats buildStats(Snapshot snap, ServerView server) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, zone);
        int allowedDays = server.premium() ? PREMIUM_DAYS : FREE_DAYS;
        int heatDays = server.premium() ? HEAT_PREMIUM_DAYS : HEAT_FREE_DAYS;
        Instant summaryFrom = now.minus(Duration.ofDays(SUMMARY_DAYS));

        // 시간별 요약: 히트맵 기간과 요약 기간 중 긴 쪽만큼 한 번 읽는다
        List<SiteQueries.HourRow> hours = queries.hourlySince(server.id(),
                now.minus(Duration.ofDays(Math.max(heatDays, SUMMARY_DAYS))));
        List<SiteQueries.HourRow> week = hours.stream().filter(h -> !h.at().isBefore(summaryFrom)).toList();
        Instant heatFrom = now.minus(Duration.ofDays(heatDays));
        List<SiteQueries.HourRow> heatHours = hours.stream().filter(h -> !h.at().isBefore(heatFrom)).toList();
        String heatLabel = heatDays == HEAT_PREMIUM_DAYS ? "최근 4주" : "최근 7일";

        // 장애: 1분 기록이 남아 있는 30일 전체에서 찾는다 (연속 가동 시간 계산에도 씀)
        Instant scanFrom = now.minus(Duration.ofDays(OUTAGE_SCAN_DAYS));
        List<SiteQueries.Outage> outages = server.checked() ? outages(server.id(), now) : List.of();
        Instant firstRecord = server.checked() && server.online()
                ? queries.firstSnapshotSince(server.id(), scanFrom).orElse(null) : null;
        int outageDays = Math.min(allowedDays, OUTAGE_SCAN_DAYS);

        // 일별 기록: 볼 수 있는 기간만큼 한 번 읽어 기간별로 자른다
        List<SiteQueries.DayRow> dayRows = queries.dailySince(server.id(), today.minusDays(allowedDays - 1));
        List<ServerStats.DailyRange> daily = new ArrayList<>();
        for (RangeType type : RangeType.values()) {
            boolean dense = type.days > 31;
            if (type.days > allowedDays) {
                daily.add(new ServerStats.DailyRange(type.key, type.label, true, null, List.of(), null, dense));
                continue;
            }
            var data = ServerStats.daily(dayRows, today.minusDays(type.days - 1), today, zone);
            daily.add(new ServerStats.DailyRange(type.key, type.label, false,
                    data == null ? null : json.writeValueAsString(data.bars()),
                    data == null ? List.of() : data.days(), data == null ? null : data.uptimeSummary(), dense));
        }

        SiteCache.ChartData ping = ServerStats.pingSeries(week, now, zone);
        return new ServerStats(
                ServerStats.averagePlayers(week),
                ServerStats.busiestHour(week, zone),
                ServerStats.streak(server, outages, scanFrom, firstRecord, now, OUTAGE_SCAN_DAYS),
                ServerStats.downtime(outages, summaryFrom, now),
                liveRank(snap, server),
                ServerStats.weekdayPeaks(dayRows, today.minusDays(heatDays - 1), today, zone, heatLabel),
                // 시간대별 히트맵은 유료 서버만 (무료 서버는 계산도, 화면에 내보내지도 않는다)
                server.premium() ? ServerStats.heatmap(heatHours, zone, heatLabel) : null,
                List.copyOf(daily),
                ping == null ? null : json.writeValueAsString(ping),
                ServerStats.outageList(outages, now.minus(Duration.ofDays(outageDays)), now, ServerStats.OUTAGE_LIMIT),
                outageDays);
    }

    /**
     * 유료 분석 (순위 추이, 업데이트 효과, 성적표). 무료 서버는 null: 계산하지 않고 화면에도 숫자를 내보내지 않는다.
     * 같은 회차 안에서는 한 번만 계산한다. server 는 snap 에서 찾은 값
     */
    public PremiumAnalytics analytics(Snapshot snap, ServerView server) {
        if (!server.premium()) {
            return null;
        }
        return perRound(analytics, snap, server.id(), () -> buildAnalytics(server));
    }

    private PremiumAnalytics buildAnalytics(ServerView server) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, zone);
        // 성적표: 주는 월요일부터, 달은 1일부터 (서울 날짜)
        LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate prevWeek = weekStart.minusWeeks(1);
        LocalDate prevMonth = monthStart.minusMonths(1);
        LocalDate reportFrom = prevMonth.isBefore(prevWeek) ? prevMonth : prevWeek;

        // 순위: 1년치를 한 번 읽어 기간별로 자른다. 밴 서버는 순위에 없으므로 읽지 않는다
        List<SiteQueries.DayRank> ranks = server.banned() ? List.of()
                : queries.dailyRanks(server.id(), today.minusDays(PREMIUM_DAYS - 1));
        List<PremiumAnalytics.RankRange> rankRanges = new ArrayList<>();
        for (RangeType type : List.of(RangeType.MONTH, RangeType.YEAR)) {
            var data = PremiumAnalytics.rankData(ranks, today.minusDays(type.days - 1), today);
            rankRanges.add(new PremiumAnalytics.RankRange(type.key, type.label,
                    data == null ? null : json.writeValueAsString(data.chart()), data == null ? null : data.summary()));
        }

        // 업데이트 효과와 성적표에 필요한 시간별 요약을 한 번에 읽는다 (가장 이른 변경 7일 전 또는 지난달 1일부터)
        List<PremiumAnalytics.UpdateGroup> groups = PremiumAnalytics.groupChanges(
                queries.historyChanges(server.id(), now.minus(Duration.ofDays(PREMIUM_DAYS)),
                        PremiumAnalytics.CHANGE_FETCH),
                PremiumAnalytics.UPDATE_LIMIT);
        Instant hoursFrom = startOf(reportFrom);
        for (var g : groups) {
            Instant from = g.at().truncatedTo(java.time.temporal.ChronoUnit.HOURS).minus(PremiumAnalytics.EFFECT_WINDOW);
            if (from.isBefore(hoursFrom)) {
                hoursFrom = from;
            }
        }
        List<SiteQueries.HourRow> hours = queries.hourlySince(server.id(), hoursFrom);
        List<SiteQueries.DayRow> days = queries.dailySince(server.id(), reportFrom);

        List<PremiumAnalytics.UpdateEffect> updates = groups.stream()
                .map(g -> PremiumAnalytics.effect(g, hours, now)).toList();
        List<PremiumAnalytics.Report> reports = List.of(
                PremiumAnalytics.report("week", "주간", "지난 주", "이번 주", prevWeek, weekStart, 7,
                        today, now, hours, days, ranks, zone),
                PremiumAnalytics.report("month", "월간", "지난 달", "이번 달", prevMonth, monthStart,
                        today.lengthOfMonth(), today, now, hours, days, ranks, zone));
        return new PremiumAnalytics(List.copyOf(rankRanges), updates, reports);
    }

    /**
     * 최근 30일 장애 (순서 무관). 끝난 장애는 outageScans 에 두고, 마지막 온라인 확인 이후만 매번 다시 찾는다:
     * 온라인 확인 앞에서 끝난 장애는 더 바뀌지 않고, 그 뒤 장애는 온라인 확인부터 찾으면 통째로 잡힌다.
     */
    List<SiteQueries.Outage> outages(long serverId, Instant now) {
        Instant scanFrom = now.minus(Duration.ofDays(OUTAGE_SCAN_DAYS));
        OutageScan scan = outageScans.get(serverId);
        if (scan == null || now.isBefore(scan.builtAt()) || !now.isBefore(scan.builtAt().plus(OUTAGE_FULL_SCAN_EVERY))) {
            // 마지막 온라인 확인을 먼저 읽는다. 전체 검색 사이에 새로 끝난 장애는 거르고 꼬리 검색에서 잡는다
            Instant lastOnline = queries.lastOnlineSince(serverId, scanFrom).orElse(null);
            List<SiteQueries.Outage> closed = lastOnline == null ? List.of()
                    : queries.outagesSince(serverId, scanFrom).stream()
                            .filter(o -> o.end() != null && !o.end().isAfter(lastOnline)).toList();
            scan = new OutageScan(now, lastOnline, closed);
            outageScans.put(serverId, scan);
        }
        List<SiteQueries.Outage> out = new ArrayList<>(
                queries.outagesSince(serverId, scan.tailFrom() != null ? scan.tailFrom() : scanFrom));
        scan.closed().stream().filter(o -> o.end().isAfter(scanFrom)).forEach(out::add);
        return out;
    }

    /**
     * @param tailFrom 마지막 온라인 확인. 이 앞에서 끝난 장애는 closed 에 있다. 30일 내내 오프라인이면 null (매번 전체 검색)
     */
    private record OutageScan(Instant builtAt, Instant tailFrom, List<SiteQueries.Outage> closed) {
    }

    /** 실시간 접속자 순위. 밴 서버·오프라인 서버는 순위에 없다. server 와 같은 회차(snap)의 순위를 쓴다 */
    private static ServerStats.Rank liveRank(Snapshot snap, ServerView server) {
        List<RankEntry> live = snap.rankings().getOrDefault(RankType.PLAYERS, List.of());
        if (server.banned()) {
            return new ServerStats.Rank(null, live.size(), "순위 제외 서버");
        }
        if (!server.online()) {
            return new ServerStats.Rank(null, live.size(), "온라인일 때만 순위에 듭니다");
        }
        for (RankEntry e : live) {
            if (e.server().id() == server.id()) {
                return new ServerStats.Rank(e.rank(), live.size(), "온라인 " + live.size() + "개 중");
            }
        }
        return new ServerStats.Rank(null, live.size(), "순위 집계 전");
    }

    /**
     * 시간별 요약을 range 의 묶음 단위(1시간·4시간·하루, 서울 기준)로 합쳐 최고·평균 접속자를 낸다.
     * 첫 기록부터 지금까지 빠진 묶음(수집이 멈춘 시간)도 null 로 채워서, 그래프가 그 구간을 이어 그리지 않게 한다.
     */
    SeriesChart rollUp(List<SiteQueries.HourRow> hours, RangeType type, Instant now) {
        // 묶음별 [온라인 확인 수, 접속자 합, 최고 접속자]
        TreeMap<LocalDateTime, long[]> buckets = new TreeMap<>();
        for (SiteQueries.HourRow h : hours) {
            long[] a = buckets.computeIfAbsent(bucketStart(LocalDateTime.ofInstant(h.at(), zone), type), k -> new long[3]);
            a[0] += h.onlineChecks();
            a[1] += h.playersSum();
            a[2] = Math.max(a[2], h.playersMax());
        }
        DateTimeFormatter label = DateTimeFormatter.ofPattern(type.bucketHours == 24 ? "yy.MM.dd" : "MM/dd HH시");
        List<String> labels = new ArrayList<>();
        List<Number> max = new ArrayList<>();
        List<Number> avg = new ArrayList<>();
        if (buckets.isEmpty()) {
            return new SeriesChart(labels, List.of(new Series("최고", max), new Series("평균", avg)));
        }
        LocalDateTime last = bucketStart(LocalDateTime.ofInstant(now, zone), type);
        if (last.isBefore(buckets.lastKey())) {
            last = buckets.lastKey();
        }
        for (LocalDateTime at = buckets.firstKey(); !at.isAfter(last);
             at = type.bucketHours == 24 ? at.plusDays(1) : at.plusHours(type.bucketHours)) {
            long[] a = buckets.get(at);
            labels.add(label.format(at));
            boolean on = a != null && a[0] > 0; // 기록이 없거나 구간 내내 오프라인이면 그래프를 끊는다
            max.add(on ? a[2] : null);
            avg.add(on ? Math.round(a[1] * 10.0 / a[0]) / 10.0 : null);
        }
        return new SeriesChart(labels, List.of(new Series("최고", max), new Series("평균", avg)));
    }

    private static LocalDateTime bucketStart(LocalDateTime local, RangeType type) {
        LocalDateTime hour = local.truncatedTo(java.time.temporal.ChronoUnit.HOURS);
        return type.bucketHours == 24
                ? local.toLocalDate().atStartOfDay()
                : hour.withHour(hour.getHour() / type.bucketHours * type.bucketHours);
    }

    /**
     * 이름 비교용 키. 대소문자를 무시하고, 한글 자모 분리형(NFD, macOS 파일 이름에서 온 옛 데이터)과
     * 조합형(NFC, 사람이 입력한 글자)을 같은 글자로 본다.
     */
    static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- 계산

    private Instant startOf(LocalDate date) {
        return date.atStartOfDay(zone).toInstant();
    }

    /** 옛 사이트와 같은 계산: 오늘 최고 / 어제 최고 * 100 - 100 */
    private static Double peakChange(Peak today, Peak yesterday) {
        if (yesterday == null) {
            return null;
        }
        int t = today == null ? 0 : today.players();
        return t * 100.0 / yesterday.players() - 100;
    }

    private static Map<RankType, List<RankEntry>> rankings(List<ServerView> servers) {
        Map<RankType, List<RankEntry>> out = new EnumMap<>(RankType.class);
        List<ServerView> ranked = servers.stream().filter(s -> !s.banned()).toList();

        out.put(RankType.PLAYERS, rank(ranked.stream().filter(ServerView::online).toList(),
                s -> new Peak(Objects.requireNonNullElse(s.players(), 0), s.lastCheckedAt())));
        out.put(RankType.PEAK_ALL, rank(ranked, ServerView::allTimePeak));
        out.put(RankType.PEAK_TODAY, rank(ranked, ServerView::todayPeak));
        out.put(RankType.PEAK_YESTERDAY, rank(ranked, ServerView::yesterdayPeak));
        return out;
    }

    /** 값이 큰 순서, 같으면 먼저 달성한 서버, 그다음 이름 순 */
    static List<RankEntry> rank(List<ServerView> servers, Function<ServerView, Peak> value) {
        record Row(ServerView server, Peak peak) {
        }
        List<Row> rows = servers.stream()
                .map(s -> new Row(s, value.apply(s)))
                .filter(r -> r.peak() != null)
                .sorted(Comparator.comparingInt((Row r) -> r.peak().players()).reversed()
                        .thenComparing(r -> r.peak().at(), Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(r -> r.server().name()))
                .toList();
        List<RankEntry> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            out.add(new RankEntry(i + 1, rows.get(i).server(), rows.get(i).peak().players(), rows.get(i).peak().at()));
        }
        return List.copyOf(out);
    }

    /**
     * 온라인 서버의 버전 분포. 일반 서버는 프로토콜 기준 공식 버전(주인이 쓴 글자는 쓰지 않음),
     * 프록시(Velocity, BungeeCord 등)는 여러 버전을 받고 보내는 번호도 매번 달라서 한 줄로 묶는다.
     * 많은 순, 같으면 최신 버전 먼저. 몇 개만 보여주고 나머지는 "기타"
     */
    static List<VersionShare> versions(List<ServerView> servers) {
        // 밴 서버는 전체 합계(온라인 서버 수)에서 빠지므로 분포에서도 뺀다
        List<ServerView> online = servers.stream().filter(s -> s.online() && !s.banned()).toList();
        Map<Integer, Integer> counts = new HashMap<>();
        int proxies = 0;
        for (ServerView s : online) {
            if (s.proxy()) {
                proxies++;
            } else {
                // 음수 번호는 모두 "점검 중"이므로 한 칸으로 묶는다
                int key = s.protocol() == null ? NO_PROTOCOL : s.protocol() < 0 ? -1 : s.protocol();
                counts.merge(key, 1, Integer::sum);
            }
        }
        var sorted = counts.entrySet().stream()
                .sorted(Map.Entry.<Integer, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder())))
                .toList();
        int total = online.size();
        List<VersionShare> out = new ArrayList<>();
        int others = 0;
        for (int i = 0; i < sorted.size(); i++) {
            var e = sorted.get(i);
            if (i < VERSION_SLICES) {
                String name = ProtocolVersions.name(e.getKey() == NO_PROTOCOL ? null : e.getKey());
                out.add(new VersionShare(name, e.getValue(), false, percent(e.getValue(), total)));
            } else {
                others += e.getValue();
            }
        }
        if (others > 0) {
            out.add(new VersionShare("기타", others, false, percent(others, total)));
        }
        if (proxies > 0) {
            out.add(new VersionShare("프록시 (여러 버전)", proxies, true, percent(proxies, total)));
        }
        return List.copyOf(out);
    }

    /** 버전 분포에서 프로토콜 번호가 없는 서버를 모으는 칸 (음수 번호와 섞이지 않게) */
    private static final int NO_PROTOCOL = Integer.MIN_VALUE;

    private static int percent(int part, int whole) {
        return whole > 0 ? part * 100 / whole : 0;
    }

    /**
     * 1분 간격 기록을 5분 단위 최고값으로 줄인다. 구간 안에 값이 하나도 없으면(오프라인) null.
     * 기록이 아예 없는 구간(앱 재시작, DB 장애 등)도 null 로 채워서 그래프가 끊겨 보이게 한다.
     * 첫 기록 이전은 비워 두고(막 등록된 서버), from 이 걸친 첫 구간은 버린다(24시간이 288칸이 되게).
     */
    ChartData bucket(List<SeriesPoint> points, Instant from, Instant to) {
        long size = CHART_BUCKET.toSeconds();
        TreeMap<Long, Integer> buckets = new TreeMap<>();
        for (SeriesPoint p : points) {
            long b = Math.floorDiv(p.at().getEpochSecond(), size);
            Integer prev = buckets.get(b);
            if (p.players() == null) {
                buckets.putIfAbsent(b, null);
            } else if (prev == null || p.players() > prev) {
                buckets.put(b, p.players());
            }
        }
        List<String> labels = new ArrayList<>();
        List<Integer> values = new ArrayList<>();
        if (buckets.isEmpty()) {
            return new ChartData(labels, values);
        }
        long first = Math.max(Math.floorDiv(from.getEpochSecond(), size) + 1, buckets.firstKey());
        long last = Math.floorDiv(to.getEpochSecond(), size);
        for (long b = first; b <= last; b++) {
            labels.add(hourMinute.format(Instant.ofEpochSecond(b * size)));
            values.add(buckets.get(b));
        }
        return new ChartData(labels, values);
    }

    /** 그릴 칸이 하나도 없으면 null (화면에서 "기록 없음"으로 보여준다) */
    String toJson(ChartData data) {
        return data.labels().isEmpty() ? null : json.writeValueAsString(data);
    }

    // ---------------------------------------------------------------- 결과 타입

    public record Snapshot(List<ServerView> servers, Map<String, ServerView> byName, Home home,
                           Map<RankType, List<RankEntry>> rankings) {

        public ServerView find(String name) {
            return byName.get(key(name));
        }

        /** 이름 또는 주소에 검색어가 들어간 서버 (대소문자 무시) */
        public List<ServerView> search(String query) {
            String q = key(query);
            return servers.stream()
                    .filter(s -> key(s.name()).contains(q) || key(s.address()).contains(q))
                    .sorted(Comparator.comparing(ServerView::name))
                    .toList();
        }
    }

    /**
     * @param chartJson     최근 24시간 전체 동시 접속자 그래프. 기록이 없으면 null
     * @param versionShares 온라인 서버의 버전 분포 (프로토콜 기준, 프록시는 한 줄)
     * @param lastRound     마지막 수집 시각
     * @param recordingSince 가장 오래된 기록 날짜 (서울 기준)
     */
    public record Home(int totalPlayers, int onlineServers, int serverCount,
                       Peak peakAllTime, Peak peakToday, Peak peakYesterday,
                       String chartJson, List<VersionShare> versionShares, List<String> notices,
                       Instant lastRound, LocalDate recordingSince) {
    }

    /**
     * @param name    공식 버전 이름, 또는 "프록시 (여러 버전)"
     * @param proxy   프록시를 묶은 줄인지
     * @param percent 온라인 서버 중 비율 0~100
     */
    public record VersionShare(String name, int servers, boolean proxy, int percent) {
    }

    public record RankEntry(int rank, ServerView server, int value, Instant at) {
    }

    /**
     * @param allowedDays 볼 수 있는 기간 (무료 7, 유료 365)
     * @param versions    버전 기록 (최근에 본 순)
     * @param motds       MOTD 기록, value 는 안전한 HTML
     */
    public record LongTerm(int allowedDays, List<Range> ranges, List<HistoryEntry> versions,
                           List<HistoryEntry> motds) {
    }

    /**
     * @param locked    유료 전용이라 잠김
     * @param chartJson 그래프 데이터, 기록이 없으면 null
     * @param uptime    이 기간 가동률 0~1
     */
    public record Range(String key, String label, boolean locked, String chartJson, Double uptime) {
    }

    public record HistoryEntry(String value, Instant firstSeen, Instant lastSeen) {
    }

    /** 여러 선 그래프. values 의 null 은 끊김 */
    public record SeriesChart(List<String> labels, List<Series> series) {
    }

    public record Series(String label, List<Number> values) {
    }

    /** Chart.js 에 넘기는 형식. values 의 null 은 그래프에서 끊김으로 표시된다. */
    public record ChartData(List<String> labels, List<Integer> values) {
    }
}
