package info.mcserver.server;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ServerRepository {

    private final JdbcClient jdbc;

    public ServerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 수집 대상: 삭제되지 않은 모든 서버 (순위 밴 서버도 상태는 계속 기록) */
    public List<ServerTarget> findCollectTargets() {
        return jdbc.sql("""
                SELECT id, name, host, port
                FROM servers
                WHERE deleted_at IS NULL
                ORDER BY id
                """)
                .query(ServerTarget.class)
                .list();
    }

    public record ServerTarget(long id, String name, String host, int port) {
    }
}
