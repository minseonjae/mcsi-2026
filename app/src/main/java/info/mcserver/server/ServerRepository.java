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
                SELECT id, name, host, port, banned
                FROM servers
                WHERE deleted_at IS NULL
                ORDER BY id
                """)
                .query(ServerTarget.class)
                .list();
    }

    /**
     * 평소 온라인 서버 수: 최근 저장한 10회차 중 가장 많았을 때 (순위 밴 서버 제외). 기록이 없으면 0.
     * 우리 쪽 인터넷이 끊겼는지 볼 때 지금 온라인 수와 견준다 (CollectorService). 직전 회차 하나만 보면,
     * 끊긴 회차가 한 번 저장된 뒤로는 평소가 0 이 되어 그다음 회차도 모두 저장해 버린다.
     */
    public int usualOnlineCount() {
        return jdbc.sql("""
                SELECT COALESCE(MAX(online_servers), 0)
                FROM (SELECT online_servers FROM global_snapshots ORDER BY checked_at DESC LIMIT 10) recent
                """)
                .query(Integer.class)
                .single();
    }

    /** @param banned 순위 밴. 수집은 하지만 온라인 서버 수 같은 전체 합계에는 넣지 않는다 */
    public record ServerTarget(long id, String name, String host, int port, boolean banned) {
    }
}
