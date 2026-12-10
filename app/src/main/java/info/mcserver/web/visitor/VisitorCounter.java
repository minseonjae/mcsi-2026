package info.mcserver.web.visitor;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;

/**
 * 하루 동안 접속한 서로 다른 방문자 수 (옛 사이트의 Today / Total 과 같은 기준).
 *
 * <p>IP 는 어디에도 저장하지 않는다. 하루짜리 무작위 키로 HMAC 을 만들어 메모리에서 중복만 거르고,
 * 날짜가 바뀌면 키와 목록을 버린다. 키가 메모리에만 있으므로 남은 값으로 IP 를 되찾을 수 없다.
 * DB 에는 날짜별 숫자만 1분마다 저장한다.
 *
 * <p>앱을 다시 시작하면 그날 이미 센 방문자를 한 번 더 셀 수 있다 (숫자는 이어서 증가).
 *
 * <p>IPv6 는 앞 64비트(/64)만 본다. 한 사람(한 회선)이 주소를 계속 바꿔도 한 명으로 센다.
 *
 * <p>방문자를 셀 때(record)는 DB 를 쓰지 않는다. 날짜가 바뀌면 메모리에서 새 날을 바로 시작하고,
 * 어제 최종 숫자 저장과 오늘 시작값 읽기는 1분마다 도는 flush(또는 관리자 화면)가 한다.
 * 그래서 DB 가 멈춰도 공개 화면은 멈추지 않는다.
 */
@Component
public class VisitorCounter {

    private static final Logger log = LoggerFactory.getLogger(VisitorCounter.class);

    /** 하루 방문자 목록 상한 (메모리 보호). 넘으면 그날은 더 세지 않는다 */
    static final int MAX_PER_DAY = 200_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final Clock clock;
    private final ZoneId zone;
    private final long legacyTotal;

    private volatile Day day;
    /** 오늘 이전 날짜들의 합 (오늘 시작값을 읽을 때 같이 다시 계산) */
    private volatile long pastTotal;
    /** 날짜가 바뀌었지만 아직 DB 에 최종 숫자를 쓰지 못한 지난 날 */
    private final Queue<Day> unsaved = new ConcurrentLinkedQueue<>();
    /** DB 읽기·쓰기 순서를 지키는 잠금. 방문자 세기(record)는 이 잠금을 기다리지 않는다 */
    private final Object dbLock = new Object();

    public VisitorCounter(JdbcClient jdbc, Clock clock, McsiProperties props) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.zone = props.zone();
        this.legacyTotal = props.visitors() == null ? 0 : props.visitors().legacyTotal();
    }

    /** 페이지 요청 1건. 같은 날 같은 IP(IPv6 는 같은 /64)는 한 번만 센다. DB 를 쓰지 않는다 */
    public void record(String ip, String userAgent) {
        if (ip == null || ip.isBlank() || isBot(userAgent)) {
            return;
        }
        Day d = current();
        if (d.seen.size() < MAX_PER_DAY) {
            d.seen.add(d.hash(visitorKey(ip)));
        }
    }

    /** 오늘 방문자 수 (관리자 화면용). 아직 오늘 시작값을 못 읽었으면 여기서 읽는다 */
    public long today() {
        current();
        synchronized (dbLock) {
            sync(false);
        }
        Day d = day;
        return d.base + d.seen.size();
    }

    public long total() {
        long today = today();
        return legacyTotal + pastTotal + today;
    }

    /** 1분마다: 지난 날 최종 숫자 저장, 오늘 시작값 읽기, 오늘 숫자 저장. 실패하면 다음 번에 다시 */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    public void flush() {
        try {
            synchronized (dbLock) {
                sync(true);
            }
        } catch (RuntimeException e) {
            log.warn("visitor count flush failed; will retry", e);
        }
    }

    /** dbLock 안에서만 부른다 */
    private void sync(boolean saveToday) {
        for (Day past = unsaved.peek(); past != null; past = unsaved.peek()) {
            loadBase(past);
            save(past); // 어제 최종 숫자
            unsaved.remove(past);
        }
        Day d = day;
        if (d == null) {
            return;
        }
        if (!d.loaded) {
            pastTotal = jdbc.sql("SELECT COALESCE(SUM(visitors), 0) FROM visitor_daily WHERE visit_date < :d")
                    .param("d", d.date).query(Long.class).single();
            loadBase(d);
        }
        if (saveToday) {
            save(d);
        }
    }

    /** 앱 재시작 전에 이미 센 숫자를 이어받는다 (한 번만) */
    private void loadBase(Day d) {
        if (d.loaded) {
            return;
        }
        d.base = jdbc.sql("SELECT visitors FROM visitor_daily WHERE visit_date = :d")
                .param("d", d.date).query(Long.class).optional().orElse(0L);
        d.loaded = true;
    }

    /** 오늘의 Day. 날짜가 바뀌면 DB 없이 새 날을 시작하고, 지난 날은 저장 대기열에 넣는다 */
    private Day current() {
        LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
        Day d = day;
        if (d != null && d.date.equals(today)) {
            return d;
        }
        synchronized (this) {
            d = day;
            if (d != null && d.date.equals(today)) {
                return d;
            }
            if (d != null) {
                unsaved.add(d);
            }
            d = new Day(today);
            day = d;
            return d;
        }
    }

    private void save(Day d) {
        jdbc.sql("""
                INSERT INTO visitor_daily (visit_date, visitors) VALUES (:d, :n)
                ON DUPLICATE KEY UPDATE visitors = GREATEST(visitors, VALUES(visitors))
                """)
                .param("d", d.date).param("n", d.base + d.seen.size())
                .update();
    }

    /**
     * 같은 방문자로 볼 값. IPv4 는 주소 그대로, IPv6 는 앞 64비트만 쓴다.
     * IP 형식이 아니면 글자 그대로 쓴다 (DNS 조회는 하지 않는다).
     */
    static byte[] visitorKey(String ip) {
        String s = ip.strip();
        try {
            InetAddress a = InetAddress.ofLiteral(s);
            byte[] b = a.getAddress();
            if (a instanceof Inet6Address) {
                b = Arrays.copyOf(b, 8);
                return ByteBuffer.allocate(9).put((byte) 6).put(b).array();
            }
            return ByteBuffer.allocate(1 + b.length).put((byte) 4).put(b).array();
        } catch (IllegalArgumentException e) {
            byte[] raw = s.getBytes(StandardCharsets.UTF_8);
            return ByteBuffer.allocate(1 + raw.length).put((byte) 0).put(raw).array();
        }
    }

    static boolean isBot(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return true;
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        return ua.contains("bot") || ua.contains("spider") || ua.contains("crawl")
                || ua.contains("curl") || ua.contains("wget") || ua.contains("python") || ua.contains("headless");
    }

    private static final class Day {
        final LocalDate date;
        /** 앱 시작 전에 DB 에 저장돼 있던 그날 숫자 (flush 가 읽어 채운다) */
        volatile long base;
        volatile boolean loaded;
        /** HMAC 앞 8바이트. 문자열보다 메모리를 덜 쓴다 */
        final Set<Long> seen = ConcurrentHashMap.newKeySet();
        private final byte[] key = new byte[32];

        Day(LocalDate date) {
            this.date = date;
            RANDOM.nextBytes(key);
        }

        long hash(byte[] visitor) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
                return ByteBuffer.wrap(mac.doFinal(visitor)).getLong();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
