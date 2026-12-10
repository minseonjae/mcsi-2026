package info.mcserver;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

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

    @Test
    void missingCollectorBlockFails() {
        runner.withPropertyValues("mcsi.zone=Asia/Seoul", "mcsi.add.attempts-per-ip=5",
                        "mcsi.add.attempt-window=PT10M", "mcsi.admin.username=admin")
                .run(ctx -> assertThat(ctx).hasFailed());
    }
}
