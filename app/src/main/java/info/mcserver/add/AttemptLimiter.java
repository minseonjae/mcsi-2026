package info.mcserver.add;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.scheduling.annotation.Scheduled;

import info.mcserver.web.ClientIp;

/**
 * 시도 횟수 제한 (IP 별). 메모리에만 두고, 기간이 지난 기록은 지운다.
 * IPv6 는 /64 단위로 묶어서 센다 (ClientIp.bucket).
 * 개인정보처리방침의 "최대 1시간 보관" 과 맞춰 window 는 1시간 이하로 둘 것.
 *
 * <p>서버 추가용과 관리자 로그인용을 따로 만든다 (AppConfig).
 */
public class AttemptLimiter {

    private final Clock clock;
    private final int limit;
    private final Duration window;
    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();

    public AttemptLimiter(Clock clock, int limit, Duration window) {
        if (limit < 1 || window == null || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("limit must be >= 1 and window > 0");
        }
        this.clock = clock;
        this.limit = limit;
        this.window = window;
    }

    /** 이번 시도를 기록하고, 허용되면 true */
    public boolean tryAcquire(String ip) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(window);
        Deque<Instant> times = attempts.computeIfAbsent(ClientIp.bucket(ip), k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && !times.peekFirst().isAfter(cutoff)) {
                times.pollFirst();
            }
            if (times.size() >= limit) {
                return false;
            }
            times.addLast(now);
            return true;
        }
    }

    @Scheduled(fixedDelayString = "PT5M")
    public void cleanup() {
        Instant cutoff = clock.instant().minus(window);
        attempts.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                return e.getValue().isEmpty() || !e.getValue().peekLast().isAfter(cutoff);
            }
        });
    }

    /** 테스트용: 기록이 남아 있는 IP 수 */
    int size() {
        return attempts.size();
    }
}
