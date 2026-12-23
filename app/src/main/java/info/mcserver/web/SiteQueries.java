package info.mcserver.web;

import static info.mcserver.support.DbTime.fromDb;
import static info.mcserver.support.DbTime.toDb;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 화면용 조회 SQL 모음. 쓰기는 collector 패키지에서만 한다. */
@Repository
public class SiteQueries {

    private final JdbcClient jdbc;

    public SiteQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 삭제되지 않은 모든 서버와 최신 상태. 아직 한 번도 확인 안 된 서버는 상태 칸이 비어 있다.
     * 이름은 조합형(NFC)으로 바꿔서 돌려준다. 옛 데이터의 자모 분리형(NFD) 이름이 링크·제목·정렬에 그대로 나오지 않게.
     */
    public List<StatusRow> servers() {
        return jdbc.sql("""
                SELECT s.id, s.name, s.host, s.port, s.banned,
                       st.online, st.players, st.max_players, st.ping_ms, st.version, st.protocol, st.motd,
                       st.favicon IS NOT NULL AS has_favicon, st.srv_used,
                       st.last_checked_at, st.last_online_at, st.peak_players, st.peak_at
                FROM servers s
                LEFT JOIN server_status st ON st.server_id = s.id
                WHERE s.deleted_at IS NULL
                ORDER BY s.id
                """)
                .query((rs, n) -> new StatusRow(
                        rs.getLong("id"), nfc(rs.getString("name")), rs.getString("host"), rs.getInt("port"),
                        rs.getBoolean("banned"),
                        rs.getBoolean("online"),
                        intOrNull(rs, "players"), intOrNull(rs, "max_players"), intOrNull(rs, "ping_ms"),
                        rs.getString("version"), intOrNull(rs, "protocol"), rs.getString("motd"),
                        rs.getBoolean("has_favicon"), rs.getBoolean("srv_used"),
                        time(rs, "last_checked_at"), time(rs, "last_online_at"),
                        peak(rs.getInt("peak_players"), time(rs, "peak_at"))))
                .list();
    }

    /** 특정 날짜(서울 기준)의 서버별 최고 접속자 */
    public Map<Long, Peak> dailyPeaks(LocalDate date) {
        Map<Long, Peak> out = new HashMap<>();
        jdbc.sql("SELECT server_id, peak_players, peak_at FROM daily_stats WHERE stat_date = :d")
                .param("d", date)
                .query(rs -> {
                    Peak p = peak(rs.getInt("peak_players"), time(rs, "peak_at"));
                    if (p != null) {
                        out.put(rs.getLong("server_id"), p);
                    }
                });
        return out;
    }

    /** from 이후(포함) 서버별 가동률 0~1 */
    public Map<Long, Double> uptimeSince(LocalDate from) {
        Map<Long, Double> out = new HashMap<>();
        jdbc.sql("""
                SELECT server_id, SUM(online_checks) AS on_checks, SUM(checks) AS all_checks
                FROM daily_stats WHERE stat_date >= :from GROUP BY server_id
                """)
                .param("from", from)
                .query(rs -> {
                    long all = rs.getLong("all_checks");
                    if (all > 0) {
                        out.put(rs.getLong("server_id"), rs.getLong("on_checks") / (double) all);
                    }
                });
        return out;
    }

    /** 가장 최근 회차의 전체 합계 */
    public Optional<GlobalPoint> latestGlobal() {
        return jdbc.sql("""
                SELECT checked_at, total_players, online_servers
                FROM global_snapshots ORDER BY checked_at DESC LIMIT 1
                """)
                .query(SiteQueries::globalPoint).optional();
    }

    public List<GlobalPoint> globalSince(Instant from) {
        return jdbc.sql("""
                SELECT checked_at, total_players, online_servers
                FROM global_snapshots WHERE checked_at >= :from ORDER BY checked_at
                """)
                .param("from", toDb(from))
                .query(SiteQueries::globalPoint).list();
    }

    /** [from, to) 구간 전체 합계의 최고값. 같은 값이면 먼저 나온 시각 */
    public Optional<Peak> globalPeak(Instant from, Instant to) {
        return jdbc.sql("""
                SELECT total_players, checked_at FROM global_snapshots
                WHERE checked_at >= :from AND checked_at < :to
                ORDER BY total_players DESC, checked_at LIMIT 1
                """)
                .param("from", toDb(from)).param("to", toDb(to))
                .query((rs, n) -> peak(rs.getInt("total_players"), time(rs, "checked_at")))
                .optional();
    }

    /** 전체 합계의 역대 최고값. V6 의 ix_global_snapshots_peak (total_players DESC, checked_at) 로 정렬 없이 첫 줄만 읽는다 */
    public Optional<Peak> globalPeakAllTime() {
        return jdbc.sql("""
                SELECT total_players, checked_at FROM global_snapshots
                ORDER BY total_players DESC, checked_at LIMIT 1
                """)
                .query((rs, n) -> peak(rs.getInt("total_players"), time(rs, "checked_at")))
                .optional();
    }

    /** 서버 접속자 기록. 오프라인이었던 시점은 players 가 null */
    public List<SeriesPoint> serverSince(long serverId, Instant from) {
        return jdbc.sql("""
                SELECT checked_at, players FROM snapshots
                WHERE server_id = :id AND checked_at >= :from ORDER BY checked_at
                """)
                .param("id", serverId).param("from", toDb(from))
                .query((rs, n) -> new SeriesPoint(time(rs, "checked_at"), intOrNull(rs, "players")))
                .list();
    }

    /** 서버 시간별 요약 (from 이후, 시간순) */
    public List<HourRow> hourlySince(long serverId, Instant from) {
        return jdbc.sql("""
                SELECT hour_at, checks, online_checks, players_sum, players_max, ping_sum, ping_checks
                FROM hourly_stats
                WHERE server_id = :id AND hour_at >= :from ORDER BY hour_at
                """)
                .param("id", serverId).param("from", toDb(from))
                .query((rs, n) -> new HourRow(time(rs, "hour_at"), rs.getInt("checks"), rs.getInt("online_checks"),
                        rs.getLong("players_sum"), rs.getInt("players_max"),
                        rs.getLong("ping_sum"), rs.getInt("ping_checks")))
                .list();
    }

    /** 서버 날짜별 요약 (서울 기준 from 이후, 날짜순) */
    public List<DayRow> dailySince(long serverId, LocalDate from) {
        return jdbc.sql("""
                SELECT stat_date, peak_players, peak_at, checks, online_checks FROM daily_stats
                WHERE server_id = :id AND stat_date >= :from ORDER BY stat_date
                """)
                .param("id", serverId).param("from", from)
                .query((rs, n) -> new DayRow(rs.getObject("stat_date", LocalDate.class), rs.getInt("peak_players"),
                        time(rs, "peak_at"), rs.getInt("checks"), rs.getInt("online_checks")))
                .list();
    }

    /**
     * 장애 기록 (from 이후, 최근에 시작한 순). 장애 = 연속 2회 이상 오프라인 (한 번 놓친 핑은 잡음으로 본다).
     * 1분 기록을 Java 로 가져오지 않고, 오프라인이 이어진 묶음을 SQL 창 함수로 찾는다:
     * 전체 순번 - 온라인/오프라인별 순번은 같은 상태가 이어지는 동안 같은 값이 된다.
     * 끝 시각은 마지막 오프라인 다음 확인(= 처음 다시 온라인이 된 확인). 아직 이어지는 중이면 null.
     * 찾는 구간의 첫 확인부터 오프라인이었고 그 확인이 from 무렵(1시간 이내)이면, 실제로는 그 전부터 이어진 장애라
     * 시작 시각을 알 수 없다 (clipped).
     * 첫 확인 시각은 따로 한 번만 찾는다. 창 함수 MIN(...) OVER () 로 구하면 MariaDB 가 줄마다 구간 전체를 다시 훑어
     * 줄 수의 제곱으로 느려진다 (30일치에 45초). 그냥 MIN(...) 은 from 의 1ms 아래 자리를 버리고 찾아서 from 보다 앞선 줄이 나올 수 있다.
     */
    public List<Outage> outagesSince(long serverId, Instant from) {
        return jdbc.sql("""
                SELECT MIN(checked_at) AS start_at, MAX(next_at) AS end_at, SUM(next_at IS NULL) AS open_rows,
                       MIN(checked_at) = (SELECT checked_at FROM snapshots
                                          WHERE server_id = :id AND checked_at >= :from
                                          ORDER BY checked_at LIMIT 1) AS at_scan_start
                FROM (
                    SELECT checked_at, online,
                           LEAD(checked_at) OVER (ORDER BY checked_at) AS next_at,
                           CAST(ROW_NUMBER() OVER (ORDER BY checked_at) AS SIGNED)
                               - CAST(ROW_NUMBER() OVER (PARTITION BY online ORDER BY checked_at) AS SIGNED) AS grp
                    FROM snapshots
                    WHERE server_id = :id AND checked_at >= :from
                ) runs
                WHERE NOT online
                GROUP BY grp
                HAVING COUNT(*) >= :minChecks
                ORDER BY start_at DESC
                """)
                .param("id", serverId).param("from", toDb(from)).param("minChecks", OUTAGE_MIN_CHECKS)
                .query((rs, n) -> {
                    Instant start = time(rs, "start_at");
                    boolean clipped = rs.getBoolean("at_scan_start") && start.isBefore(from.plus(Duration.ofHours(1)));
                    return new Outage(start, rs.getLong("open_rows") > 0 ? null : time(rs, "end_at"), clipped);
                })
                .list();
    }

    /** from 이후 마지막 온라인 확인 시각. 그 전에 끝난 장애는 더 바뀌지 않는다 */
    public Optional<Instant> lastOnlineSince(long serverId, Instant from) {
        return jdbc.sql("""
                SELECT checked_at FROM snapshots
                WHERE server_id = :id AND checked_at >= :from AND online ORDER BY checked_at DESC LIMIT 1
                """)
                .param("id", serverId).param("from", toDb(from))
                .query((rs, n) -> time(rs, "checked_at"))
                .optional();
    }

    /** 장애로 보는 연속 오프라인 확인 수 */
    public static final int OUTAGE_MIN_CHECKS = 2;

    /** from 이후 첫 1분 기록 시각 (기록이 언제부터 있는지) */
    public Optional<Instant> firstSnapshotSince(long serverId, Instant from) {
        return jdbc.sql("""
                SELECT checked_at FROM snapshots
                WHERE server_id = :id AND checked_at >= :from ORDER BY checked_at LIMIT 1
                """)
                .param("id", serverId).param("from", toDb(from))
                .query((rs, n) -> time(rs, "checked_at"))
                .optional();
    }

    /** 버전 또는 MOTD 기록. since 이후에 본 값만, 최근에 본 순서로 limit 개 */
    public List<HistoryRow> history(long serverId, String kind, Instant since, int limit) {
        return jdbc.sql("""
                SELECT value, first_seen, last_seen FROM server_history
                WHERE server_id = :id AND kind = :kind AND last_seen >= :since
                ORDER BY last_seen DESC, first_seen DESC LIMIT :limit
                """)
                .param("id", serverId).param("kind", kind).param("since", toDb(since)).param("limit", limit)
                .query((rs, n) -> new HistoryRow(rs.getString("value"), time(rs, "first_seen"), time(rs, "last_seen")))
                .list();
    }

    /**
     * 서버의 날짜별 최고 접속자 순위 (서울 기준 from 이후, 날짜순). 순위 화면(일별 최고)과 같은 규칙:
     * 밴·삭제되지 않은 서버 중 그날 최고 접속자가 1명 이상인 서버끼리, 많은 순, 같으면 먼저 달성한 서버,
     * 그것도 같으면(같은 회차) 이름순으로 한 줄씩 매긴다 (SiteCache.rank 와 같게 공동 순위 없음).
     * 이름은 바이트(코드 포인트) 순 — 자바 문자열 비교와 같다. 이 서버가 기록을 남긴 날짜만 창 함수로 줄 세운다 (ix_daily_stats_date_peak 로 날짜별로 읽음).
     */
    public List<DayRank> dailyRanks(long serverId, LocalDate from) {
        return jdbc.sql("""
                SELECT stat_date, peak_players, rnk, ranked FROM (
                    SELECT d.server_id, d.stat_date, d.peak_players,
                           ROW_NUMBER() OVER (PARTITION BY d.stat_date
                                              ORDER BY d.peak_players DESC, d.peak_at, CAST(s.name AS BINARY)) AS rnk,
                           COUNT(*) OVER (PARTITION BY d.stat_date) AS ranked
                    FROM daily_stats d
                    JOIN servers s ON s.id = d.server_id
                    WHERE d.stat_date >= :from AND d.peak_players > 0 AND d.peak_at IS NOT NULL
                      AND NOT s.banned AND s.deleted_at IS NULL
                      AND d.stat_date IN (SELECT m.stat_date FROM daily_stats m
                                          WHERE m.server_id = :id AND m.stat_date >= :from AND m.peak_players > 0)
                ) r
                WHERE r.server_id = :id
                ORDER BY stat_date
                """)
                .param("id", serverId).param("from", from)
                .query((rs, n) -> new DayRank(rs.getObject("stat_date", LocalDate.class), rs.getInt("rnk"),
                        rs.getInt("peak_players"), rs.getInt("ranked")))
                .list();
    }

    /**
     * 버전·MOTD 가 바뀐 때 (최근 순, limit 개). 종류별 맨 처음 기록된 값은 바뀐 것이 아니라 기록 시작이라 뺀다.
     * server_history 는 값마다 한 줄(처음·마지막으로 본 때)이라 순서대로 다시 짤 수 없으므로, 이렇게 센다:
     * 새 값이 1시간 넘게 쓰였고, 그보다 먼저 나온 값들이 새 값이 나오고 1시간 안에 모두 사라졌을 때만 "바뀜".
     * 돌아가며 바뀌는 MOTD 나 접속자 수가 든 MOTD 는 옛 값이 계속 다시 보이므로 빠진다.
     * 옛 값으로 되돌린 경우(1.21 → 1.20)는 옛 줄을 다시 쓰므로 잡지 못하고, 그 사이 값도 빠진다.
     */
    public List<HistoryChange> historyChanges(long serverId, Instant since, int limit) {
        return jdbc.sql("""
                SELECT kind, value, first_seen FROM (
                    SELECT kind, value, first_seen, last_seen,
                           ROW_NUMBER() OVER (PARTITION BY kind ORDER BY first_seen, value_hash) AS nth
                    FROM server_history WHERE server_id = :id
                ) h
                WHERE nth > 1 AND first_seen >= :since AND last_seen >= first_seen + INTERVAL 1 HOUR
                  AND NOT EXISTS (SELECT 1 FROM server_history e
                                  WHERE e.server_id = :id AND e.kind = h.kind AND e.first_seen < h.first_seen
                                    AND e.last_seen > h.first_seen + INTERVAL 1 HOUR)
                ORDER BY first_seen DESC LIMIT :limit
                """)
                .param("id", serverId).param("since", toDb(since)).param("limit", limit)
                .query((rs, n) -> new HistoryChange(rs.getString("kind"), rs.getString("value"), time(rs, "first_seen")))
                .list();
    }

    /** 가장 오래된 날짜별 기록 (수집 시작일) */
    public Optional<LocalDate> firstRecordDate() {
        return jdbc.sql("SELECT MIN(stat_date) FROM daily_stats").query(LocalDate.class).optional();
    }

    /** 서버 아이콘. 삭제된 서버의 아이콘은 내보내지 않는다 */
    public Optional<String> favicon(long serverId) {
        return jdbc.sql("""
                SELECT st.favicon FROM server_status st
                JOIN servers s ON s.id = st.server_id
                WHERE st.server_id = :id AND s.deleted_at IS NULL AND st.favicon IS NOT NULL
                """)
                .param("id", serverId).query(String.class).optional();
    }

    public List<String> activeNotices() {
        return jdbc.sql("SELECT message FROM notices WHERE active ORDER BY created_at DESC, id DESC")
                .query(String.class).list();
    }

    // ---------------------------------------------------------------- 매핑

    private static GlobalPoint globalPoint(ResultSet rs, int n) throws SQLException {
        return new GlobalPoint(time(rs, "checked_at"), rs.getInt("total_players"), rs.getInt("online_servers"));
    }

    private static Instant time(ResultSet rs, String column) throws SQLException {
        return fromDb(rs.getObject(column, LocalDateTime.class));
    }

    private static String nfc(String s) {
        return s == null ? null : Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    private static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    /** 0명이거나 시각이 없는 최고값은 "기록 없음"으로 본다 */
    private static Peak peak(int players, Instant at) {
        return players > 0 && at != null ? new Peak(players, at) : null;
    }

    public record StatusRow(long id, String name, String host, int port, boolean banned,
                            boolean online, Integer players, Integer maxPlayers, Integer pingMs,
                            String version, Integer protocol, String motd, boolean hasFavicon, boolean srvUsed,
                            Instant lastCheckedAt, Instant lastOnlineAt, Peak allTimePeak) {
    }

    public record Peak(int players, Instant at) {
    }

    public record GlobalPoint(Instant at, int totalPlayers, int onlineServers) {
    }

    public record SeriesPoint(Instant at, Integer players) {
    }

    /** @param at 그 시간의 시작 시각 */
    public record HourRow(Instant at, int checks, int onlineChecks, long playersSum, int playersMax,
                          long pingSum, int pingChecks) {

        public HourRow(Instant at, int checks, int onlineChecks, long playersSum, int playersMax) {
            this(at, checks, onlineChecks, playersSum, playersMax, 0, 0);
        }
    }

    /**
     * @param date   서울 기준 날짜
     * @param peakAt 최고 접속자 시각, 0명이면 null
     */
    public record DayRow(LocalDate date, int peakPlayers, Instant peakAt, int checks, int onlineChecks) {
    }

    /**
     * @param end     다시 온라인이 된 시각, 아직 이어지는 중이면 null
     * @param clipped 기록 구간 앞부터 이어진 장애라 실제 시작은 start 보다 이름
     */
    public record Outage(Instant start, Instant end, boolean clipped) {

        public Outage(Instant start, Instant end) {
            this(start, end, false);
        }
    }

    public record HistoryRow(String value, Instant firstSeen, Instant lastSeen) {
    }

    /**
     * @param date    서울 기준 날짜
     * @param rank    그날 최고 접속자 순위
     * @param players 그날 최고 접속자
     * @param of      그날 순위에 든 서버 수
     */
    public record DayRank(LocalDate date, int rank, int players, int of) {
    }

    /** @param kind "VERSION" 또는 "MOTD", at 처음 본 시각 (바뀐 때) */
    public record HistoryChange(String kind, String value, Instant at) {
    }
}
