package info.mcserver;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import info.mcserver.add.AttemptLimiter;
import info.mcserver.alert.DiscordClient;
import info.mcserver.ping.JndiSrvResolver;
import info.mcserver.net.AddressPolicy;
import info.mcserver.net.InternetCheck;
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

    /** 서버 주인 인증 확인: 회원 한 명이 1시간에 10번까지 (확인할 때마다 그 서버에 접속하므로) */
    @Bean
    AttemptLimiter ownerVerifyLimiter(Clock clock) {
        return new AttemptLimiter(clock, 10, java.time.Duration.ofHours(1));
    }

    /** 디스코드 알림 테스트 보내기: 회원 한 명이 10분에 5번까지 */
    @Bean
    AttemptLimiter alertTestLimiter(Clock clock) {
        return new AttemptLimiter(clock, 5, java.time.Duration.ofMinutes(10));
    }

    /** 디스코드 웹후크 보내기. 연결·응답 모두 5초 제한 */
    @Bean
    DiscordClient discordClient(JsonMapper jsonMapper) {
        return new DiscordClient(jsonMapper, java.time.Duration.ofSeconds(5));
    }

    @Bean
    AddressPolicy addressPolicy(McsiProperties props) {
        return props.security() != null && props.security().allowLoopback()
                ? AddressPolicy.allowingLoopback()
                : AddressPolicy.publicOnly();
    }

    @Bean
    InternetCheck internetCheck(McsiProperties props) {
        return new InternetCheck(props.collector().internetCheck(), props.collector().timeout());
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
