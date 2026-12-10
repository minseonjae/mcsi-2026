package info.mcserver.add;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import info.mcserver.MutableClock;

class AttemptLimiterTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T00:00:00Z"));
    private final AttemptLimiter limiter = new AttemptLimiter(clock, 3, Duration.ofMinutes(10));

    @Test
    void limitsAttemptsPerIpWithinWindow() {
        assertThat(limiter.tryAcquire("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("1.1.1.1")).isFalse();
        assertThat(limiter.tryAcquire("2.2.2.2")).isTrue(); // 다른 IP 는 따로

        // 기간 안에 정리가 돌아도 막힌 상태는 그대로
        limiter.cleanup();
        assertThat(limiter.tryAcquire("1.1.1.1")).isFalse();

        clock.advance(Duration.ofMinutes(10).plusSeconds(1));
        limiter.cleanup();
        assertThat(limiter.size()).isZero(); // 지난 기록은 지워진다
        assertThat(limiter.tryAcquire("1.1.1.1")).isTrue();
    }

    @Test
    void ipv6AddressesInTheSame64ShareOneLimit() {
        assertThat(limiter.tryAcquire("2001:db8:1:2::1")).isTrue();
        assertThat(limiter.tryAcquire("2001:db8:1:2::2")).isTrue();
        assertThat(limiter.tryAcquire("2001:db8:1:2:ffff:ffff:ffff:ffff")).isTrue();
        assertThat(limiter.tryAcquire("2001:db8:1:2::abcd")).isFalse();
        assertThat(limiter.tryAcquire("2001:db8:1:3::1")).isTrue(); // 다른 /64
    }
}
