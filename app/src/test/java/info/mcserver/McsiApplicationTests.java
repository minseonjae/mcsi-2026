package info.mcserver;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 기본 설정으로 앱이 뜨고 Flyway 마이그레이션이 모두 성공하는지 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class McsiApplicationTests {

    @Autowired
    JdbcClient jdbc;

    @Test
    void flywayCreatesSchema() {
        var tables = jdbc.sql("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = DATABASE()
                """)
                .query(String.class)
                .list();

        assertThat(tables).contains(
                "servers", "server_status", "snapshots",
                "daily_stats", "global_snapshots", "notices",
                "visitor_daily", "hourly_stats", "server_history",
                "users", "user_logins");
    }

    @Test
    void everyMigrationSucceeded() {
        long applied = jdbc.sql("SELECT COUNT(*) FROM flyway_schema_history WHERE version IS NOT NULL")
                .query(Long.class).single();
        long failed = jdbc.sql("SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0")
                .query(Long.class).single();

        assertThat(applied).isPositive();
        assertThat(failed).isZero();
    }
}
