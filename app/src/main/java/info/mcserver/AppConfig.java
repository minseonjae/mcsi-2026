package info.mcserver;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import info.mcserver.add.AttemptLimiter;
import info.mcserver.ping.JndiSrvResolver;
import info.mcserver.net.AddressPolicy;
import info.mcserver.ping.MinecraftPinger;
import info.mcserver.ping.SrvResolver;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(McsiProperties.class)
public class AppConfig {

    /** 테스트에서 시각을 고정할 수 있도록 Clock 을 주입받아 쓴다. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** 서버 추가 시도 횟수 제한 (관리자 로그인용은 SecurityConfig 에 따로 있다) */
    @Bean
    AttemptLimiter addAttemptLimiter(Clock clock, McsiProperties props) {
        return new AttemptLimiter(clock, props.add().attemptsPerIp(), props.add().attemptWindow());
    }

    @Bean
    AddressPolicy addressPolicy(McsiProperties props) {
        return props.security() != null && props.security().allowLoopback()
                ? AddressPolicy.allowingLoopback()
                : AddressPolicy.publicOnly();
    }

    @Bean
    SrvResolver srvResolver(McsiProperties props) {
        return new JndiSrvResolver(props.collector().timeout());
    }

    @Bean
    MinecraftPinger minecraftPinger(McsiProperties props, SrvResolver srvResolver, JsonMapper jsonMapper,
                                    AddressPolicy addressPolicy) {
        return new MinecraftPinger(srvResolver, props.collector().timeout(), jsonMapper, addressPolicy);
    }
}
