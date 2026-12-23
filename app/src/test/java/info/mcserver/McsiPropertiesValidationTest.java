package info.mcserver;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import info.mcserver.net.InternetCheck;
import tools.jackson.databind.json.JsonMapper;

/** 꼭 필요한 mcsi.* 설정이 빠지거나 잘못되면 앱이 시작하지 않는다 */
class McsiPropertiesValidationTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(McsiProperties.class)
    static class Config {
    }

    private static final String[] VALID = {
            "mcsi.zone=Asia/Seoul",
            "mcsi.collector.interval=PT1M",
            "mcsi.collector.timeout=PT3S",
            "mcsi.collector.concurrency=64",
            "mcsi.collector.snapshot-retention=P30D",
            "mcsi.collector.history-retention=P400D",
            "mcsi.collector.internet-check=",
            "mcsi.add.attempts-per-ip=5",
            "mcsi.add.attempt-window=PT10M",
            "mcsi.admin.username=admin",
    };

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @Test
    void validSettingsStart() {
        runner.withPropertyValues(VALID).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(McsiProperties.class).collector().concurrency()).isEqualTo(64);
        });
    }

    @Test
    void zeroConcurrencyFails() {
        runner.withPropertyValues(VALID).withPropertyValues("mcsi.collector.concurrency=0")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    /** 우리 쪽 인터넷 확인용 주소가 "주소:포트" 모양이 아니면 시작하지 않는다 (없는 주소인지까지는 알 수 없다) */
    @Test
    void internetCheckSitesNeedHostAndPort() {
        String key = "mcsi.collector.internet-check=";
        runner.withPropertyValues(VALID).withPropertyValues(key + "www.google.com:443, www.naver.com:443")
                .run(ctx -> assertThat(ctx.getBean(McsiProperties.class).collector().internetCheck())
                        .containsExactly("www.google.com:443", "www.naver.com:443"));
        runner.withPropertyValues(VALID).withPropertyValues(key)
                .run(ctx -> assertThat(ctx.getBean(McsiProperties.class).collector().internetCheck()).isEmpty());
        for (String bad : new String[] {"www.google.com", "https://www.google.com:443", "www.google.com:", ":443"}) {
            runner.withPropertyValues(VALID).withPropertyValues(key + bad)
                    .run(ctx -> assertThat(ctx).as(bad).hasFailed());
        }
    }

    /** 설정 이름을 잘못 적으면 확인이 조용히 꺼지는 대신 시작하지 않는다 */
    @Test
    void missingInternetCheckFails() {
        String[] without = Arrays.stream(VALID).filter(v -> !v.contains("internet-check")).toArray(String[]::new);
        runner.withPropertyValues(without).withPropertyValues("mcsi.collector.internet-chek=www.google.com:443")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    /** 설정에 적은 주소로 실제로 확인한다. 127.0.0.1 의 1번 포트는 아무도 듣지 않는다 */
    @Test
    void internetCheckUsesTheConfiguredSites() {
        runner.withUserConfiguration(AppConfig.class).withBean(JsonMapper.class, () -> JsonMapper.builder().build())
                .withPropertyValues(VALID).withPropertyValues("mcsi.collector.internet-check=127.0.0.1:1")
                .run(ctx -> assertThat(ctx.getBean(InternetCheck.class).works()).isFalse());
    }

    @Test
    void missingCollectorBlockFails() {
        runner.withPropertyValues("mcsi.zone=Asia/Seoul", "mcsi.add.attempts-per-ip=5",
                        "mcsi.add.attempt-window=PT10M", "mcsi.admin.username=admin")
                .run(ctx -> assertThat(ctx).hasFailed());
    }
}
