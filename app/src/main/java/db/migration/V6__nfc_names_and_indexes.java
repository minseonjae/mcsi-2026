package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * V6.
 * <ol>
 *   <li>옛 사이트에서 가져온 서버 이름·회원 별명 중 풀어쓴 한글(NFD, 자모 분리)을 보통 한글(NFC)로 바꾼다.
 *       바꾼 이름이 다른 서버 이름과 겹치면 먼저 등록된 서버가 이름을 갖고, 나중 서버 이름 뒤에 _2, _3 … 을 붙인다 (로그에 남김).</li>
 *   <li>전체 합계 역대 최고값을 정렬 없이 찾는 인덱스 (total_players 내림차순, 같은 값이면 이른 시각).</li>
 *   <li>버전·MOTD 기록 보관 기간 정리(last_seen 기준)용 인덱스.</li>
 * </ol>
 * 다시 실행해도 결과가 같도록 만들었다 (이미 NFC 인 이름은 건드리지 않고, 인덱스는 IF NOT EXISTS).
 * 인덱스 추가는 MariaDB 가 테이블을 잠그지 않고(온라인) 처리한다.
 */
public class V6__nfc_names_and_indexes extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V6__nfc_names_and_indexes.class);

    /** servers.name 컬럼 길이 (V1: VARCHAR(32)) */
    static final int NAME_COLUMN_MAX = 32;

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        normalizeServerNames(c);
        normalizeNicknames(c);
        try (Statement st = c.createStatement()) {
            st.execute("CREATE INDEX IF NOT EXISTS ix_global_snapshots_peak "
                    + "ON global_snapshots (total_players DESC, checked_at)");
            st.execute("CREATE INDEX IF NOT EXISTS ix_server_history_last_seen ON server_history (last_seen)");
        }
    }

    private record Row(long id, String name, Timestamp createdAt) {
        boolean olderThan(Row other) {
            int byTime = createdAt.compareTo(other.createdAt);
            return byTime != 0 ? byTime < 0 : id < other.id;
        }
    }

    /** 삭제된 서버도 이름 유일 키에 포함되므로 모든 줄을 본다. 테스트에서도 부르므로 public */
    public static void normalizeServerNames(Connection c) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id FROM servers ORDER BY created_at, id")) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        for (long id : ids) {
            Row row = find(c, id).orElseThrow(); // 앞에서 이름이 바뀌었을 수 있어 매번 다시 읽는다
            String nfc = Normalizer.normalize(row.name(), Normalizer.Form.NFC);
            if (nfc.equals(row.name())) {
                continue;
            }
            Optional<Row> twin = sameName(c, nfc, row.id());
            if (twin.isPresent() && twin.get().olderThan(row)) {
                String renamed = uniqueName(c, nfc);
                rename(c, row.id(), renamed);
                log.warn("server name collision after NFC: id {} renamed to '{}' (id {} keeps '{}')",
                        row.id(), renamed, twin.get().id(), nfc);
                continue;
            }
            if (twin.isPresent()) {
                String renamed = uniqueName(c, nfc);
                rename(c, twin.get().id(), renamed);
                log.warn("server name collision after NFC: id {} renamed to '{}' (older id {} keeps '{}')",
                        twin.get().id(), renamed, row.id(), nfc);
            }
            rename(c, row.id(), nfc);
            log.info("server name normalized to NFC: id {} -> '{}'", row.id(), nfc);
        }
    }

    /** 회원 별명은 유일하지 않으므로 그대로 바꾸기만 한다. 테스트에서도 부르므로 public */
    public static void normalizeNicknames(Connection c) throws SQLException {
        List<Object[]> changes = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, nickname FROM users")) {
            while (rs.next()) {
                String name = rs.getString(2);
                String nfc = Normalizer.normalize(name, Normalizer.Form.NFC);
                if (!nfc.equals(name)) {
                    changes.add(new Object[] {rs.getLong(1), nfc});
                }
            }
        }
        try (PreparedStatement update = c.prepareStatement("UPDATE users SET nickname = ? WHERE id = ?")) {
            for (Object[] change : changes) {
                update.setString(1, (String) change[1]);
                update.setLong(2, (Long) change[0]);
                update.executeUpdate();
            }
        }
    }

    private static Optional<Row> find(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name, created_at FROM servers WHERE id = ?")) {
            ps.setLong(1, id);
            return first(ps);
        }
    }

    /** 이름 유일 키와 같은 규칙(컬럼 콜레이션: 대소문자 무시)으로 겹치는 다른 서버 */
    private static Optional<Row> sameName(Connection c, String name, long exceptId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, created_at FROM servers WHERE name = ? AND id <> ? LIMIT 1")) {
            ps.setString(1, name);
            ps.setLong(2, exceptId);
            return first(ps);
        }
    }

    private static Optional<Row> first(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            return rs.next()
                    ? Optional.of(new Row(rs.getLong(1), rs.getString(2), rs.getTimestamp(3)))
                    : Optional.empty();
        }
    }

    /** base_2, base_3 … 중 아직 없는 이름. 길이가 넘치면 base 를 줄인다 */
    static String uniqueName(Connection c, String base) throws SQLException {
        for (int n = 2; ; n++) {
            String suffix = "_" + n;
            String candidate = truncate(base, NAME_COLUMN_MAX - suffix.length()) + suffix;
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM servers WHERE name = ?")) {
                ps.setString(1, candidate);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return candidate;
                    }
                }
            }
        }
    }

    private static String truncate(String s, int maxCodePoints) {
        if (s.codePointCount(0, s.length()) <= maxCodePoints) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, maxCodePoints));
    }

    private static void rename(Connection c, long id, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE servers SET name = ? WHERE id = ?")) {
            ps.setString(1, name);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }
}
