package info.mcserver;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.mariadb.MariaDBContainer;

/**
 * 테스트용 MariaDB를 Docker로 띄워 Spring에 연결한다. 운영과 같은 버전을 쓴다.
 *
 * <p>컨테이너는 테스트 실행 전체에서 하나만 띄운다. 대신 Spring 컨텍스트마다 빈 데이터베이스를 새로 만들어 준다.
 * 캐시된 다른 컨텍스트의 예약 작업(방문자 수 저장 등)이 서로의 데이터를 건드리지 않게 하기 위해서다.
 * 컨테이너는 테스트가 끝나면 Testcontainers 가 정리한다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {

    private static final MariaDBContainer MARIADB = new MariaDBContainer("mariadb:12.3");
    private static final AtomicInteger DATABASES = new AtomicInteger();

    @Bean
    DynamicPropertyRegistrar mariadbProperties() {
        String database = createDatabase();
        return registry -> {
            registry.add("spring.datasource.url", () -> jdbcUrl(database));
            registry.add("spring.datasource.username", MARIADB::getUsername);
            registry.add("spring.datasource.password", MARIADB::getPassword);
        };
    }

    /** 컨테이너를 (처음 한 번) 띄우고, 이 컨텍스트 전용 데이터베이스를 만든다 */
    private static synchronized String createDatabase() {
        if (!MARIADB.isRunning()) {
            MARIADB.start();
        }
        String database = "mcsi_test_" + DATABASES.incrementAndGet();
        // Testcontainers 는 root 비밀번호를 일반 사용자 비밀번호와 같게 설정한다
        try (Connection c = DriverManager.getConnection(jdbcUrl(""), "root", MARIADB.getPassword());
             Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + database);
            s.execute("GRANT ALL PRIVILEGES ON " + database + ".* TO '" + MARIADB.getUsername() + "'@'%'");
        } catch (SQLException e) {
            throw new IllegalStateException("테스트 DB 를 만들지 못했습니다: " + database, e);
        }
        return database;
    }

    private static String jdbcUrl(String database) {
        return "jdbc:mariadb://" + MARIADB.getHost() + ":" + MARIADB.getMappedPort(3306) + "/" + database;
    }
}
