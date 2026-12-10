package info.mcserver.collector;

import static info.mcserver.support.DbTime.toDb;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import info.mcserver.McsiProperties;
import info.mcserver.collector.CollectorService.Collected;
import info.mcserver.ping.PingResult;

/** 수집 1회분 결과를 한 트랜잭션으로 저장한다. */
@Component
public class StatsWriter {

    private static final Logger log = LoggerFactory.getLogger(StatsWriter.class);

    /** 서버·종류(VERSION/MOTD)마다 남기는 기록 수. MOTD 에 시계 등을 넣어 매분 바뀌는 서버가 끝없이 쌓지 않도록 */
    public static final int HISTORY_KEEP = 100;

    private final JdbcClient jdbc;
    private final McsiProperties props;

    public StatsWriter(JdbcClient jdbc, McsiProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    /**
     * 확인 결과를 저장하고, 전체 합계(global_snapshots 에 넣은 값)를 돌려준다.
     * 순위 밴 서버도 상태·기록은 남기지만 전체 합계(접속자·온라인 서버 수·전체 최고)에는 넣지 않는다.
     * 핑하는 동안 삭제된 서버는 건너뛴다 (완전 삭제된 서버 때문에 회차 전체가 실패하지 않도록).
     */
    @Transactional
    public Totals save(Instant checkedAt, List<Collected> results) {
        LocalDate statDate = LocalDate.ofInstant(checkedAt, props.zone()); // "오늘"은 서울 기준
        Map<Long, Boolean> live = liveServers(results); // id → banned
        long totalPlayers = 0;
        int onlineServers = 0;

        for (Collected c : results) {
            long serverId = c.server().id();
            Boolean banned = live.get(serverId);
            if (banned == null) {
                log.info("skip saving deleted server: {} (id {})", c.server().name(), serverId);
                continue;
            }
            PingResult r = c.result();
            int players = r.online() && r.players() != null ? r.players() : 0;

            upsertStatus(serverId, r, players, checkedAt);
            insertSnapshot(serverId, r, checkedAt);
            upsertDaily(serverId, statDate, r.online(), players, checkedAt);
            upsertHourly(serverId, r, players, checkedAt);
            if (r.online()) {
                upsertHistory(serverId, "VERSION", r.version(), checkedAt);
                upsertHistory(serverId, "MOTD", r.motd(), checkedAt);
                if (!banned) {
                    onlineServers++;
                    totalPlayers += players;
                }
            }
        }

        var totals = new Totals(onlineServers, (int) Math.min(totalPlayers, Integer.MAX_VALUE));
        jdbc.sql("""
                INSERT INTO global_snapshots (checked_at, total_players, online_servers)
                VALUES (:at, :players, :online)
                """)
                .param("at", toDb(checkedAt))
                .param("players", totals.totalPlayers())
                .param("online", totals.onlineServers())
                .update();
        return totals;
    }

    /** 지금도 삭제되지 않은 서버와 그 순위 밴 여부 (저장 시점 기준) */
    private Map<Long, Boolean> liveServers(List<Collected> results) {
        Map<Long, Boolean> live = new HashMap<>();
        if (results.isEmpty()) {
            return live;
        }
        jdbc.sql("SELECT id, banned FROM servers WHERE id IN (:ids) AND deleted_at IS NULL")
                .param("ids", results.stream().map(c -> c.server().id()).toList())
                .query((rs, n) -> Map.entry(rs.getLong("id"), rs.getBoolean("banned")))
                .list()
                .forEach(e -> live.put(e.getKey(), e.getValue()));
        return live;
    }

    /** 한 회차의 전체 합계 (순위 밴 서버 제외) */
    public record Totals(int onlineServers, int totalPlayers) {
    }

    /**
     * 최신 상태. 오프라인이면 버전·MOTD·아이콘은 마지막으로 본 값을 남겨 둔다 (화면에 "마지막 정보"로 표시).
     * 역대 최고 접속자도 여기서 함께 갱신한다 (대입 순서 주의는 upsertDaily 설명과 같음).
     */
    private void upsertStatus(long serverId, PingResult r, int players, Instant at) {
        if (r.online()) {
            jdbc.sql("""
                    INSERT INTO server_status
                        (server_id, online, players, max_players, ping_ms, version, protocol, motd, favicon,
                         srv_used, last_checked_at, last_online_at, peak_players, peak_at)
                    VALUES (:id, TRUE, :players, :max, :ping, :version, :protocol, :motd, :favicon,
                            :srv, :at, :at, :peak, :peakAt)
                    ON DUPLICATE KEY UPDATE
                        peak_at = IF(VALUES(peak_players) > peak_players, VALUES(peak_at), peak_at),
                        peak_players = GREATEST(peak_players, VALUES(peak_players)),
                        online = TRUE, players = VALUES(players), max_players = VALUES(max_players),
                        ping_ms = VALUES(ping_ms), version = VALUES(version), protocol = VALUES(protocol),
                        motd = VALUES(motd), favicon = VALUES(favicon), srv_used = VALUES(srv_used),
                        last_checked_at = VALUES(last_checked_at), last_online_at = VALUES(last_online_at)
                    """)
                    .param("id", serverId)
                    .param("players", r.players())
                    .param("max", r.maxPlayers())
                    .param("ping", r.pingMs())
                    .param("version", r.version())
                    .param("protocol", r.protocol())
                    .param("motd", r.motd())
                    .param("favicon", r.favicon())
                    .param("srv", r.srvUsed())
                    .param("at", toDb(at))
                    .param("peak", players)
                    .param("peakAt", players > 0 ? toDb(at) : null)
                    .update();
        } else {
            jdbc.sql("""
                    INSERT INTO server_status (server_id, online, srv_used, last_checked_at)
                    VALUES (:id, FALSE, :srv, :at)
                    ON DUPLICATE KEY UPDATE
                        online = FALSE, players = NULL, ping_ms = NULL,
                        srv_used = VALUES(srv_used), last_checked_at = VALUES(last_checked_at)
                    """)
                    .param("id", serverId)
                    .param("srv", r.srvUsed())
                    .param("at", toDb(at))
                    .update();
        }
    }

    private void insertSnapshot(long serverId, PingResult r, Instant at) {
        jdbc.sql("""
                INSERT INTO snapshots (server_id, checked_at, online, players, max_players, ping_ms)
                VALUES (:id, :at, :online, :players, :max, :ping)
                """)
                .param("id", serverId)
                .param("at", toDb(at))
                .param("online", r.online())
                .param("players", r.players())
                .param("max", r.maxPlayers())
                .param("ping", r.pingMs())
                .update();
    }

    /**
     * 하루 요약. MariaDB 는 ON DUPLICATE KEY UPDATE 의 대입을 왼쪽부터 처리하므로
     * peak_at 을 peak_players 보다 먼저 갱신해야 "이전 최고값"과 비교할 수 있다.
     */
    private void upsertDaily(long serverId, LocalDate date, boolean online, int players, Instant at) {
        jdbc.sql("""
                INSERT INTO daily_stats (server_id, stat_date, peak_players, peak_at, checks, online_checks)
                VALUES (:id, :date, :players, :peakAt, 1, :onlineCheck)
                ON DUPLICATE KEY UPDATE
                    peak_at = IF(VALUES(peak_players) > peak_players, VALUES(peak_at), peak_at),
                    peak_players = GREATEST(peak_players, VALUES(peak_players)),
                    checks = checks + 1,
                    online_checks = online_checks + VALUES(online_checks)
                """)
                .param("id", serverId)
                .param("date", date)
                .param("players", players)
                .param("peakAt", players > 0 ? toDb(at) : null)
                .param("onlineCheck", online ? 1 : 0)
                .update();
    }

    /** 시간별 요약 (장기 그래프용). 평균은 온라인이었던 확인만으로 낸다 */
    private void upsertHourly(long serverId, PingResult r, int players, Instant at) {
        boolean pinged = r.online() && r.pingMs() != null;
        jdbc.sql("""
                INSERT INTO hourly_stats
                    (server_id, hour_at, checks, online_checks, players_sum, players_max, ping_sum, ping_checks)
                VALUES (:id, :hour, 1, :on, :players, :players, :ping, :pinged)
                ON DUPLICATE KEY UPDATE
                    checks = checks + 1,
                    online_checks = online_checks + VALUES(online_checks),
                    players_sum = players_sum + VALUES(players_sum),
                    players_max = GREATEST(players_max, VALUES(players_max)),
                    ping_sum = ping_sum + VALUES(ping_sum),
                    ping_checks = ping_checks + VALUES(ping_checks)
                """)
                .param("id", serverId)
                .param("hour", toDb(at.truncatedTo(ChronoUnit.HOURS)))
                .param("on", r.online() ? 1 : 0)
                .param("players", players)
                .param("ping", pinged ? r.pingMs() : 0)
                .param("pinged", pinged ? 1 : 0)
                .update();
    }

    /**
     * 버전·MOTD 기록. 같은 값이면 마지막으로 본 시각만 갱신한다.
     * 새 값이 들어오면 그 서버·종류의 기록을 최근 HISTORY_KEEP 개만 남긴다.
     */
    private void upsertHistory(long serverId, String kind, String value, Instant at) {
        if (value == null) {
            return;
        }
        int affected = jdbc.sql("""
                INSERT INTO server_history (server_id, kind, value_hash, value, first_seen, last_seen)
                VALUES (:id, :kind, UNHEX(SHA2(:value, 256)), :value, :at, :at)
                ON DUPLICATE KEY UPDATE last_seen = VALUES(last_seen)
                """)
                .param("id", serverId)
                .param("kind", kind)
                .param("value", value)
                .param("at", toDb(at))
                .update();
        if (affected == 1) { // 새 줄 (기존 줄 갱신은 2)
            trimHistory(serverId, kind);
        }
    }

    /**
     * 최근 HISTORY_KEEP 개보다 오래된 기록을 지운다 (ix_server_history_last 인덱스 사용).
     * 마지막으로 본 시각이 같은 줄이 겹치면 지우지 않고 조금 더 남긴다.
     */
    private void trimHistory(long serverId, String kind) {
        jdbc.sql("""
                SELECT last_seen FROM server_history
                WHERE server_id = :id AND kind = :kind
                ORDER BY last_seen DESC LIMIT 1 OFFSET :offset
                """)
                .param("id", serverId)
                .param("kind", kind)
                .param("offset", HISTORY_KEEP - 1)
                .query(LocalDateTime.class)
                .optional()
                .ifPresent(oldestKept -> jdbc.sql("""
                        DELETE FROM server_history
                        WHERE server_id = :id AND kind = :kind AND last_seen < :oldestKept
                        """)
                        .param("id", serverId)
                        .param("kind", kind)
                        .param("oldestKept", oldestKept)
                        .update());
    }
}
