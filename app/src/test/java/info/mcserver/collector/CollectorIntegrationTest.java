package info.mcserver.collector;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

import db.migration.V6__nfc_names_and_indexes;
import info.mcserver.McsiProperties;
import info.mcserver.MutableClock;
import info.mcserver.TestcontainersConfig;
import info.mcserver.collector.CollectorService.Collected;
import info.mcserver.ping.FakeMinecraftServer;
import info.mcserver.ping.FakeMinecraftServer.Mode;
import info.mcserver.ping.PingResult;
import info.mcserver.server.ServerRepository.ServerTarget;

@SpringBootTest(properties = {
        "mcsi.collector.enabled=false",
        "mcsi.collector.timeout=PT0.3S"
})
@Import({TestcontainersConfig.class, CollectorIntegrationTest.ClockConfig.class})
class CollectorIntegrationTest {

    /** 2026-12-08 23:59:30 (서울) = 14:59:30 UTC : 자정 직전 */
    static final Instant BEFORE_MIDNIGHT_KST = Instant.parse("2026-12-08T14:59:30Z");

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(BEFORE_MIDNIGHT_KST);
        }
    }

    @Autowired CollectorService collector;
    @Autowired JdbcClient jdbc;
    @Autowired MutableClock clock;
    @Autowired StatsWriter writer;
    @Autowired McsiProperties props;
    @Autowired DataSource dataSource;

    @BeforeEach
    void reset() {
        jdbc.sql("DELETE FROM global_snapshots").update();
        jdbc.sql("DELETE FROM servers").update(); // 나머지 테이블은 FK CASCADE
        clock.set(BEFORE_MIDNIGHT_KST);
    }

    @Test
    void recordsStatusSnapshotsDailyAndGlobal() throws IOException {
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(5))) {
            long online = addServer("풀잎", "127.0.0.1", mc.port());
            long offline = addServer("꺼짐", "127.0.0.1", closedPort());

            var summary = collector.collectOnce();

            assertThat(summary.servers()).isEqualTo(2);
            assertThat(summary.onlineServers()).isEqualTo(1);
            assertThat(summary.totalPlayers()).isEqualTo(5);

            Map<String, Object> on = status(online);
            assertThat(on.get("online")).isEqualTo(true);
            assertThat(on.get("players")).isEqualTo(5);
            assertThat(on.get("version")).isEqualTo("Paper 1.21.4");
            assertThat(status(offline).get("online")).isEqualTo(false);

            assertThat(count("snapshots")).isEqualTo(2);

            var daily = daily(online, LocalDate.of(2026, 12, 8));
            assertThat(daily.get("peak_players")).isEqualTo(5);
            assertThat(daily.get("checks")).isEqualTo(1);
            assertThat(daily.get("online_checks")).isEqualTo(1);
            assertThat(daily(offline, LocalDate.of(2026, 12, 8)).get("online_checks")).isEqualTo(0);

            var global = jdbc.sql("SELECT total_players, online_servers FROM global_snapshots")
                    .query().singleRow();
            assertThat(global.get("total_players")).isEqualTo(5);
            assertThat(global.get("online_servers")).isEqualTo(1);
        }
    }

    @Test
    void dailyPeakKeepsHighestValueAndItsTime() throws IOException {
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(5))) {
            long id = addServer("풀잎", "127.0.0.1", mc.port());
            clock.set(Instant.parse("2026-12-08T03:00:00Z"));

            collector.collectOnce();                                        // 5명
            mc.setStatusJson(status(9));
            clock.advance(Duration.ofMinutes(1));
            Instant peakTime = clock.instant();
            collector.collectOnce();                                        // 9명 (최고)
            mc.setStatusJson(status(3));
            clock.advance(Duration.ofMinutes(1));
            collector.collectOnce();                                        // 3명

            var daily = daily(id, LocalDate.of(2026, 12, 8));
            assertThat(daily.get("peak_players")).isEqualTo(9);
            LocalDateTime peakAt = jdbc.sql("SELECT peak_at FROM daily_stats WHERE server_id = :id")
                    .param("id", id).query(LocalDateTime.class).single();
            assertThat(peakAt).isEqualTo(LocalDateTime.ofInstant(peakTime, ZoneOffset.UTC)); // 9명일 때 시각
            assertThat(daily.get("checks")).isEqualTo(3);

            // 서버별 역대 최고도 같은 규칙 (peak_at 을 peak_players 보다 먼저 대입해야 함)
            assertThat(status(id).get("peak_players")).isEqualTo(9);
            LocalDateTime allTimeAt = jdbc.sql("SELECT peak_at FROM server_status WHERE server_id = :id")
                    .param("id", id).query(LocalDateTime.class).single();
            assertThat(allTimeAt).isEqualTo(LocalDateTime.ofInstant(peakTime, ZoneOffset.UTC));
        }
    }

    @Test
    void dayBoundaryFollowsSeoulTime() throws IOException {
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(5))) {
            long id = addServer("풀잎", "127.0.0.1", mc.port());

            collector.collectOnce();                       // 서울 12/08 23:59:30
            clock.advance(Duration.ofMinutes(1));
            collector.collectOnce();                       // 서울 12/09 00:00:30

            assertThat(daily(id, LocalDate.of(2026, 12, 8)).get("checks")).isEqualTo(1);
            assertThat(daily(id, LocalDate.of(2026, 12, 9)).get("checks")).isEqualTo(1);
        }
    }

    @Test
    void offlineKeepsLastKnownVersionAndMotd() throws IOException {
        long id;
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(5))) {
            id = addServer("풀잎", "127.0.0.1", mc.port());
            collector.collectOnce();
        } // 서버 종료

        clock.advance(Duration.ofMinutes(1));
        collector.collectOnce();

        Map<String, Object> s = status(id);
        assertThat(s.get("online")).isEqualTo(false);
        assertThat(s.get("players")).isNull();
        assertThat(s.get("version")).isEqualTo("Paper 1.21.4");
        assertThat(s.get("motd")).isEqualTo("§a풀잎");
        assertThat(s.get("last_online_at")).isNotNull();
    }

    @Test
    void hourlyStatsSumAveragesAndMaxPerHour() throws IOException {
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(4))) {
            long id = addServer("풀잎", "127.0.0.1", mc.port());
            clock.set(Instant.parse("2026-12-08T03:10:00Z"));
            collector.collectOnce();                                        // 4명
            mc.setStatusJson(status(10));
            clock.advance(Duration.ofMinutes(1));
            collector.collectOnce();                                        // 10명
            clock.set(Instant.parse("2026-12-08T04:00:00Z"));
            collector.collectOnce();                                        // 다음 시간

            var hour = jdbc.sql("SELECT * FROM hourly_stats WHERE server_id = :id AND hour_at = :h")
                    .param("id", id).param("h", LocalDateTime.of(2026, 12, 8, 3, 0))
                    .query().singleRow();
            assertThat(hour.get("checks")).isEqualTo(2);
            assertThat(hour.get("online_checks")).isEqualTo(2);
            assertThat(((Number) hour.get("players_sum")).longValue()).isEqualTo(14);
            assertThat(hour.get("players_max")).isEqualTo(10);
            assertThat(count("hourly_stats")).isEqualTo(2);
        }
    }

    @Test
    void historyKeepsOneRowPerValueWithFirstAndLastSeen() throws IOException {
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(4))) {
            long id = addServer("풀잎", "127.0.0.1", mc.port());
            Instant first = clock.instant();
            collector.collectOnce();
            clock.advance(Duration.ofMinutes(1));
            collector.collectOnce();                                        // 같은 값: 줄이 늘지 않음
            mc.setStatusJson(status(4).replace("Paper 1.21.4", "Paper 1.21.5"));
            clock.advance(Duration.ofMinutes(1));
            Instant changed = clock.instant();
            collector.collectOnce();

            var versions = jdbc.sql("""
                    SELECT value, first_seen, last_seen FROM server_history
                    WHERE server_id = :id AND kind = 'VERSION' ORDER BY first_seen
                    """).param("id", id).query().listOfRows();
            assertThat(versions).hasSize(2);
            assertThat(versions.get(0).get("value")).isEqualTo("Paper 1.21.4");
            assertThat(((java.sql.Timestamp) versions.get(0).get("first_seen")).toLocalDateTime()).isEqualTo(LocalDateTime.ofInstant(first, ZoneOffset.UTC));
            assertThat(((java.sql.Timestamp) versions.get(0).get("last_seen")).toLocalDateTime())
                    .isEqualTo(LocalDateTime.ofInstant(first.plus(Duration.ofMinutes(1)), ZoneOffset.UTC));
            assertThat(versions.get(1).get("value")).isEqualTo("Paper 1.21.5");
            assertThat(((java.sql.Timestamp) versions.get(1).get("first_seen")).toLocalDateTime()).isEqualTo(LocalDateTime.ofInstant(changed, ZoneOffset.UTC));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM server_history WHERE kind = 'MOTD'")
                    .query(Long.class).single()).isEqualTo(1);
        }
    }

    @Test
    void deletedServersAreNotCollected() throws IOException {
        long id = addServer("삭제됨", "127.0.0.1", closedPort());
        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE id = :id").param("id", id).update();

        assertThat(collector.collectOnce().servers()).isZero();
    }

    @Test
    void bannedServersAreRecordedButLeftOutOfGlobalTotals() throws IOException {
        try (var normal = new FakeMinecraftServer(Mode.MODERN, status(5));
             var banned = new FakeMinecraftServer(Mode.MODERN, status(50))) {
            addServer("풀잎", "127.0.0.1", normal.port());
            long bannedId = addServer("밴서버", "127.0.0.1", banned.port());
            jdbc.sql("UPDATE servers SET banned = TRUE WHERE id = :id").param("id", bannedId).update();

            var summary = collector.collectOnce();

            assertThat(summary.servers()).isEqualTo(2);
            assertThat(summary.onlineServers()).isEqualTo(1);
            assertThat(summary.totalPlayers()).isEqualTo(5);
            var global = jdbc.sql("SELECT total_players, online_servers FROM global_snapshots").query().singleRow();
            assertThat(global.get("total_players")).isEqualTo(5);
            assertThat(global.get("online_servers")).isEqualTo(1);
            // 밴 서버 자신의 상태·기록은 그대로 남는다
            assertThat(status(bannedId).get("players")).isEqualTo(50);
            assertThat(daily(bannedId, LocalDate.of(2026, 12, 8)).get("peak_players")).isEqualTo(50);
        }
    }

    @Test
    void implausiblePlayerCountIsStoredAsOffline() throws IOException {
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(2_000_000))) {
            long id = addServer("가짜", "127.0.0.1", mc.port());

            var summary = collector.collectOnce();

            assertThat(summary.totalPlayers()).isZero();
            assertThat(status(id).get("online")).isEqualTo(false);
            assertThat(status(id).get("peak_players")).isEqualTo(0);
        }
    }

    @Test
    void serverDeletedDuringRoundIsSkippedWithoutLosingOthers() throws IOException {
        long kept = addServer("남음", "127.0.0.1", closedPort());
        long gone = addServer("지움", "127.0.0.1", closedPort());
        var online = new PingResult(true, 3, 10, 5, "Paper 1.21.4", 769, "x", null, false, PingResult.Method.MODERN);
        var results = List.of(
                new Collected(new ServerTarget(kept, "남음", "127.0.0.1", 1), online),
                new Collected(new ServerTarget(gone, "지움", "127.0.0.1", 1), online));
        jdbc.sql("DELETE FROM servers WHERE id = :id").param("id", gone).update(); // 핑하는 사이 완전 삭제

        var totals = writer.save(clock.instant(), results);

        assertThat(totals.totalPlayers()).isEqualTo(3);
        assertThat(status(kept).get("players")).isEqualTo(3);
        assertThat(count("global_snapshots")).isEqualTo(1);
    }

    @Test
    void historyKeepsOnlyRecentValuesPerServer() throws IOException {
        try (var mc = new FakeMinecraftServer(Mode.MODERN, status(1))) {
            long id = addServer("시계", "127.0.0.1", mc.port());
            // 이미 HISTORY_KEEP 개의 서로 다른 MOTD 가 쌓여 있다고 가정 (가장 오래된 것이 "old-0")
            for (int i = 0; i < StatsWriter.HISTORY_KEEP; i++) {
                LocalDateTime seen = LocalDateTime.of(2026, 12, 1, 0, 0).plusMinutes(i);
                jdbc.sql("""
                        INSERT INTO server_history (server_id, kind, value_hash, value, first_seen, last_seen)
                        VALUES (:id, 'MOTD', UNHEX(SHA2(:v, 256)), :v, :at, :at)
                        """).param("id", id).param("v", "old-" + i).param("at", seen).update();
            }

            collector.collectOnce(); // 새 MOTD 한 줄 추가 → 가장 오래된 한 줄 삭제

            List<String> motds = jdbc.sql("SELECT value FROM server_history WHERE server_id = :id AND kind = 'MOTD'")
                    .param("id", id).query(String.class).list();
            assertThat(motds).hasSize(StatsWriter.HISTORY_KEEP).contains("§a풀잎", "old-1").doesNotContain("old-0");
        }
    }

    @Test
    void purgeDeletesOnlyRowsPastRetention() {
        long id = addServer("오래됨", "127.0.0.1", 1);
        Instant now = clock.instant();
        Instant snapshotCutoff = now.minus(props.collector().snapshotRetention());
        Instant historyCutoff = now.minus(props.collector().historyRetention());
        Duration day = Duration.ofDays(1);

        insertSnapshot(id, snapshotCutoff.minus(day));
        insertSnapshot(id, snapshotCutoff.plus(day));
        insertHourly(id, historyCutoff.minus(day));
        insertHourly(id, historyCutoff.plus(day));
        insertHistory(id, "old", historyCutoff.minus(day));
        insertHistory(id, "new", historyCutoff.plus(day));
        jdbc.sql("INSERT INTO daily_stats (server_id, stat_date) VALUES (:id, '2020-01-01')").param("id", id).update();
        jdbc.sql("INSERT INTO global_snapshots (checked_at, total_players, online_servers) VALUES ('2020-01-01', 1, 1)")
                .update();

        new CollectorScheduler(collector, jdbc, clock, props).purgeOldSnapshots();

        assertThat(jdbc.sql("SELECT checked_at FROM snapshots").query(LocalDateTime.class).list())
                .containsExactly(db(snapshotCutoff.plus(day)));
        assertThat(jdbc.sql("SELECT hour_at FROM hourly_stats").query(LocalDateTime.class).list())
                .containsExactly(db(historyCutoff.plus(day)));
        assertThat(jdbc.sql("SELECT value FROM server_history").query(String.class).list()).containsExactly("new");
        assertThat(count("daily_stats")).isEqualTo(1);       // 영구 보관
        assertThat(count("global_snapshots")).isEqualTo(1);  // 영구 보관
    }

    @Test
    void migrationV6NormalizesDecomposedHangulNames() throws SQLException {
        String nfd = Normalizer.normalize("풀잎", Normalizer.Form.NFD);
        long older = insertServer(nfd, 1001, "2020-01-01 00:00:00");
        long alone = insertServer(Normalizer.normalize("새싹", Normalizer.Form.NFD), 1002, "2020-01-02 00:00:00");
        Long newerTwin;
        try {
            newerTwin = insertServer("풀잎", 1003, "2021-01-01 00:00:00"); // NFC 로 같은 이름 (콜레이션에 따라 이미 막힐 수 있음)
        } catch (DataIntegrityViolationException e) {
            newerTwin = null;
        }
        jdbc.sql("INSERT INTO users (nickname, created_at, last_login_at) VALUES (:n, NOW(), NOW())")
                .param("n", Normalizer.normalize("별명", Normalizer.Form.NFD)).update();

        try (Connection c = dataSource.getConnection()) {
            V6__nfc_names_and_indexes.normalizeServerNames(c);
            V6__nfc_names_and_indexes.normalizeNicknames(c);
            V6__nfc_names_and_indexes.normalizeServerNames(c); // 다시 실행해도 그대로
        }

        assertThat(serverName(older)).isEqualTo("풀잎");    // 먼저 등록된 서버가 이름을 갖는다
        assertThat(serverName(alone)).isEqualTo("새싹");
        if (newerTwin != null) {
            assertThat(serverName(newerTwin)).isEqualTo("풀잎_2");
        }
        assertThat(jdbc.sql("SELECT nickname FROM users").query(String.class).list()).contains("별명");
        jdbc.sql("DELETE FROM users").update();
    }

    @Test
    void migrationV8DropsNaverOnlyMembers() throws SQLException {
        jdbc.sql("DELETE FROM users").update();
        long naverOnly = insertUser("네이버 별명");
        long both = insertUser("Google 회원");
        long googleOnly = insertUser("Google 회원");
        insertLogin("naver", "n-1", naverOnly);
        insertLogin("naver", "n-2", both);
        insertLogin("google", "g-2", both);
        insertLogin("google", "g-3", googleOnly);

        runMigration("V8__drop_naver_members.sql");
        runMigration("V8__drop_naver_members.sql"); // 다시 실행해도 그대로

        assertThat(jdbc.sql("SELECT id FROM users ORDER BY id").query(Long.class).list())
                .containsExactly(both, googleOnly);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM user_logins WHERE provider = 'naver'").query(Long.class).single())
                .isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM users WHERE nickname LIKE '%네이버%'").query(Long.class).single())
                .isZero();
        jdbc.sql("DELETE FROM users").update();
    }

    @Test
    void migrationV9CleansImplausibleCountsAndBannedTotals() throws SQLException {
        long good = addServer("보통", "211.234.10.1", 25565);
        long bogus = addServer("조작", "211.234.10.2", 25565);
        long banned = addServer("밴", "211.234.10.3", 25565);
        jdbc.sql("UPDATE servers SET banned = TRUE WHERE id = :id").param("id", banned).update();
        String at = "2026-12-08 00:00:00";
        jdbc.sql("""
                INSERT INTO snapshots (server_id, checked_at, online, players) VALUES
                    (:g, :at, TRUE, 10), (:x, :at, TRUE, 5000000), (:b, :at, TRUE, 300)
                """).param("g", good).param("x", bogus).param("b", banned).param("at", at).update();
        jdbc.sql("""
                INSERT INTO global_snapshots (checked_at, total_players, online_servers) VALUES
                    (:at, 5000310, 3), ('2025-01-01 00:00:00', 2000000, 1), ('2025-01-02 00:00:00', 50, 1)
                """).param("at", at).update();
        jdbc.sql("""
                INSERT INTO daily_stats (server_id, stat_date, peak_players, peak_at) VALUES
                    (:x, '2026-12-08', 5000000, :at), (:x, '2026-12-07', 40, '2026-12-07 01:00:00')
                """).param("x", bogus).param("at", at).update();
        jdbc.sql("""
                INSERT INTO hourly_stats (server_id, hour_at, online_checks, players_sum, players_max) VALUES
                    (:x, :at, 1, 5000000, 5000000), (:x, '2026-12-07 01:00:00', 1, 40, 40)
                """).param("x", bogus).param("at", at).update();
        jdbc.sql("""
                INSERT INTO server_status (server_id, online, players, last_checked_at, peak_players, peak_at)
                VALUES (:x, TRUE, 5000000, :at, 5000000, :at)
                """).param("x", bogus).param("at", at).update();

        runMigration("V9__clean_implausible_counts.sql");

        assertThat(jdbc.sql("SELECT CONCAT(total_players, '/', online_servers) FROM global_snapshots WHERE checked_at = :at")
                .param("at", at).query(String.class).single()).isEqualTo("10/1");
        assertThat(jdbc.sql("SELECT MAX(total_players) FROM global_snapshots").query(Integer.class).single())
                .isEqualTo(50); // 1분 기록이 없는 이상한 전체 기록은 지워짐
        assertThat(jdbc.sql("SELECT COUNT(*) FROM snapshots WHERE players > 1000000").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT MAX(players_max) FROM hourly_stats WHERE server_id = :x").param("x", bogus)
                .query(Integer.class).single()).isEqualTo(40);
        assertThat(jdbc.sql("SELECT MAX(peak_players) FROM daily_stats WHERE server_id = :x").param("x", bogus)
                .query(Integer.class).single()).isEqualTo(40);
        Map<String, Object> st = status(bogus);
        assertThat(st.get("online")).isEqualTo(false);
        assertThat(st.get("players")).isNull();
        assertThat(st.get("peak_players")).isEqualTo(40);
        assertThat(jdbc.sql("SELECT peak_at FROM server_status WHERE server_id = :x").param("x", bogus)
                .query(LocalDateTime.class).single()).isEqualTo(LocalDateTime.of(2026, 12, 7, 1, 0));
    }

    // ---------------------------------------------------------------- helpers

    private void runMigration(String file) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new ClassPathResource("db/migration/" + file));
        }
    }

    private long insertUser(String nickname) {
        jdbc.sql("INSERT INTO users (nickname, created_at, last_login_at) VALUES (:n, NOW(), NOW())")
                .param("n", nickname).update();
        return jdbc.sql("SELECT MAX(id) FROM users").query(Long.class).single();
    }

    private void insertLogin(String provider, String subject, long userId) {
        jdbc.sql("INSERT INTO user_logins (provider, subject, user_id, created_at) VALUES (:p, :s, :u, NOW())")
                .param("p", provider).param("s", subject).param("u", userId).update();
    }

    private long insertServer(String name, int port, String createdAt) {
        jdbc.sql("INSERT INTO servers (name, host, port, created_at) VALUES (:name, '127.0.0.1', :port, :at)")
                .param("name", name).param("port", port).param("at", createdAt).update();
        return jdbc.sql("SELECT id FROM servers WHERE host = '127.0.0.1' AND port = :port").param("port", port)
                .query(Long.class).single();
    }

    private String serverName(long id) {
        return jdbc.sql("SELECT name FROM servers WHERE id = :id").param("id", id).query(String.class).single();
    }

    private void insertSnapshot(long id, Instant at) {
        jdbc.sql("INSERT INTO snapshots (server_id, checked_at, online) VALUES (:id, :at, FALSE)")
                .param("id", id).param("at", db(at)).update();
    }

    private void insertHourly(long id, Instant at) {
        jdbc.sql("INSERT INTO hourly_stats (server_id, hour_at) VALUES (:id, :at)")
                .param("id", id).param("at", db(at)).update();
    }

    private void insertHistory(long id, String value, Instant at) {
        jdbc.sql("""
                INSERT INTO server_history (server_id, kind, value_hash, value, first_seen, last_seen)
                VALUES (:id, 'VERSION', UNHEX(SHA2(:v, 256)), :v, :at, :at)
                """).param("id", id).param("v", value).param("at", db(at)).update();
    }

    private static LocalDateTime db(Instant at) {
        return LocalDateTime.ofInstant(at, ZoneOffset.UTC);
    }

    private static String status(int players) {
        return """
                {"version": {"name": "Paper 1.21.4", "protocol": 769},
                 "players": {"max": 100, "online": %d},
                 "description": {"text": "풀잎", "color": "green"}}
                """.formatted(players);
    }

    private long addServer(String name, String host, int port) {
        jdbc.sql("""
                INSERT INTO servers (name, host, port, created_at) VALUES (:name, :host, :port, NOW())
                """)
                .param("name", name).param("host", host).param("port", port)
                .update();
        return jdbc.sql("SELECT id FROM servers WHERE name = :name").param("name", name)
                .query(Long.class).single();
    }

    private Map<String, Object> status(long serverId) {
        return jdbc.sql("SELECT * FROM server_status WHERE server_id = :id").param("id", serverId)
                .query().singleRow();
    }

    private Map<String, Object> daily(long serverId, LocalDate date) {
        return jdbc.sql("SELECT * FROM daily_stats WHERE server_id = :id AND stat_date = :d")
                .param("id", serverId).param("d", date)
                .query().singleRow();
    }

    private long count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    private static int closedPort() throws IOException {
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }
}
