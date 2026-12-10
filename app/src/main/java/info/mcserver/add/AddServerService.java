package info.mcserver.add;

import static info.mcserver.support.DbTime.toDb;

import java.net.IDN;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import info.mcserver.McsiProperties;
import info.mcserver.add.CountryLookup.LookupFailedException;
import info.mcserver.net.AddressPolicy;
import info.mcserver.ping.MinecraftPinger;
import info.mcserver.ping.PingResult;
import info.mcserver.ping.SrvResolver;
import info.mcserver.web.SiteCache;

/**
 * 서버 추가. 옛 사이트(add.php)의 검사를 그대로 하고, 빠져 있던 검사를 더했다.
 *
 * <ol>
 *   <li>기능 설정 확인 (키가 없으면 닫힘)</li>
 *   <li>시도 횟수 제한</li>
 *   <li>등록자가 국내(KR)인지 — Cloudflare 의 CF-IPCountry</li>
 *   <li>약관 동의, Turnstile</li>
 *   <li>이름·주소 형식, 중복</li>
 *   <li>서버 주소의 IP 전부가 공인 주소이고 국내(KR)인지 — KISA</li>
 *   <li>같은 서버가 다른 주소로 이미 등록돼 있지 않은지 (실제 접속 IP:포트 비교)</li>
 *   <li>실제로 접속이 되는지 (핑)</li>
 * </ol>
 */
@Service
public class AddServerService {

    private static final Logger log = LoggerFactory.getLogger(AddServerService.class);

    static final int NAME_MAX = 16;
    /** 한글(완성형)·영문·숫자·_·- 만. 주소창에 그대로 쓰이므로 공백과 기호는 받지 않는다 */
    private static final Pattern NAME = Pattern.compile("^[0-9A-Za-z가-힣_-]{1," + NAME_MAX + "}$");
    private static final Pattern IPV4 = Pattern.compile("^(25[0-5]|2[0-4]\\d|1?\\d?\\d)(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}$");
    private static final Pattern HOSTNAME = Pattern.compile(
            "^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)(\\.([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?))+$");
    private static final Duration DNS_TIMEOUT = Duration.ofSeconds(5);
    /** 주소 하나가 가리킬 수 있는 IP 수. IP 마다 KISA 조회를 하므로 상한을 둔다 */
    static final int MAX_ADDRESSES = 8;
    /** DNS 조회는 시간 제한을 걸 수 없어서 별도 가상 스레드에서 돌리고 기다리는 시간만 제한한다 */
    private static final ExecutorService DNS = Executors.newVirtualThreadPerTaskExecutor();
    /** 같은 서버 비교용으로 풀어 둔 기존 서버 주소를 이만큼 다시 쓴다 (등록 시도마다 전부 다시 조회하지 않도록) */
    static final Duration ENDPOINT_CACHE_TTL = Duration.ofMinutes(5);
    /** 기존 서버 주소를 동시에 조회하는 수 */
    static final int ENDPOINT_LOOKUPS = 16;

    private final Map<String, CachedEndpoints> endpointCache = new ConcurrentHashMap<>();
    private final Semaphore lookupSlots = new Semaphore(ENDPOINT_LOOKUPS);

    private final McsiProperties.Add props;
    private final AttemptLimiter limiter;
    private final TurnstileVerifier turnstile;
    private final CountryLookup countries;
    private final AddressPolicy addressPolicy;
    private final SrvResolver srvResolver;
    private final MinecraftPinger pinger;
    private final JdbcClient jdbc;
    private final SiteCache cache;
    private final Clock clock;

    public AddServerService(McsiProperties props, @Qualifier("addAttemptLimiter") AttemptLimiter limiter,
                            TurnstileVerifier turnstile,
                            CountryLookup countries, AddressPolicy addressPolicy, SrvResolver srvResolver,
                            MinecraftPinger pinger, JdbcClient jdbc, SiteCache cache, Clock clock) {
        this.props = props.add();
        this.limiter = limiter;
        this.turnstile = turnstile;
        this.countries = countries;
        this.addressPolicy = addressPolicy;
        this.srvResolver = srvResolver;
        this.pinger = pinger;
        this.jdbc = jdbc;
        this.cache = cache;
        this.clock = clock;
    }

    public boolean enabled() {
        return props.configured();
    }

    /** @return 등록된 서버 이름 */
    public String add(Request r) throws Rejected {
        if (!enabled()) {
            throw new Rejected("서버 추가 기능이 아직 준비되지 않았습니다.");
        }
        if (!limiter.tryAcquire(r.clientIp())) {
            throw new Rejected("시도 횟수가 너무 많습니다. 잠시 후 다시 시도해 주세요.");
        }
        if (props.requireKoreanVisitor() && !"KR".equalsIgnoreCase(r.clientCountry())) {
            throw new Rejected("국내에서만 서버를 추가할 수 있습니다.");
        }
        if (!r.agreed()) {
            throw new Rejected("이용 약관에 동의해 주세요.");
        }
        if (!turnstile.verify(r.turnstileToken(), r.clientIp())) {
            throw new Rejected("자동 등록 방지 확인에 실패했습니다. 다시 시도해 주세요.");
        }

        String name = normalizeName(r.name());
        Address address = parseAddress(r.address());
        rejectDuplicate(name, address);

        // 수집기와 같은 규칙으로 SRV 를 따라간 실제 접속 대상
        var target = connectTarget(address.host(), address.port());
        List<InetAddress> addresses = resolveAll(target.host());
        checkAddresses(addresses);
        rejectSameServer(endpoints(addresses, target.port()));

        PingResult ping = pinger.ping(address.host(), address.port());
        if (!ping.online()) {
            throw new Rejected("서버에 접속할 수 없습니다. 서버가 켜져 있는지, 주소와 포트가 맞는지 확인해 주세요.");
        }

        try {
            jdbc.sql("INSERT INTO servers (name, host, port, created_at) VALUES (:name, :host, :port, :at)")
                    .param("name", name).param("host", address.host()).param("port", address.port())
                    .param("at", toDb(clock.instant()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new Rejected("이미 등록된 서버 이름 또는 주소입니다.");
        }
        log.info("server added: {} ({}:{})", name, address.host(), address.port());
        cache.refresh(); // 바로 상세 화면이 열리도록 (상태는 다음 수집 때 채워짐)
        return name;
    }

    // ---------------------------------------------------------------- 검사

    static String normalizeName(String raw) throws Rejected {
        String name = raw == null ? "" : Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (name.isEmpty()) {
            throw new Rejected("서버 이름을 입력해 주세요.");
        }
        if (!NAME.matcher(name).matches()) {
            throw new Rejected("서버 이름은 한글·영문·숫자·_·- 로 " + NAME_MAX + "자까지 쓸 수 있습니다.");
        }
        return name;
    }

    static Address parseAddress(String raw) throws Rejected {
        String s = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            throw new Rejected("서버 주소를 입력해 주세요.");
        }
        if (s.length() > 260 || s.chars().anyMatch(c -> Character.isWhitespace(c) || c == '/' || c == '@')) {
            throw new Rejected("서버 주소 형식이 올바르지 않습니다. 예: play.example.kr 또는 play.example.kr:25566");
        }
        long colons = s.chars().filter(c -> c == ':').count();
        if (colons > 1) {
            throw new Rejected("IPv6 주소는 지원하지 않습니다. 도메인이나 IPv4 주소를 입력해 주세요.");
        }
        String host = s;
        int port = MinecraftPinger.DEFAULT_PORT;
        if (colons == 1) {
            host = s.substring(0, s.indexOf(':'));
            try {
                port = Integer.parseInt(s.substring(s.indexOf(':') + 1));
            } catch (NumberFormatException e) {
                throw new Rejected("포트는 1~65535 사이 숫자여야 합니다.");
            }
            if (port < 1 || port > 65535) {
                throw new Rejected("포트는 1~65535 사이 숫자여야 합니다.");
            }
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (IPV4.matcher(host).matches()) {
            return new Address(host, port, true);
        }
        try {
            host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT); // 서버정보.한국 → xn--...
        } catch (IllegalArgumentException e) {
            throw new Rejected("서버 주소 형식이 올바르지 않습니다.");
        }
        // 마지막 부분(.kr, .com 등)은 글자여야 한다. 999.1.1.1 같은 잘못된 IP 가 도메인으로 통과하는 것 방지
        if (!HOSTNAME.matcher(host).matches() || !host.substring(host.lastIndexOf('.') + 1).matches(".*[a-z].*")) {
            throw new Rejected("서버 주소 형식이 올바르지 않습니다. 예: play.example.kr 또는 play.example.kr:25566");
        }
        return new Address(host, port, false);
    }

    private void rejectDuplicate(String name, Address address) throws Rejected {
        if (cache.get().find(name) != null) {
            throw new Rejected("이미 등록된 서버 이름입니다.");
        }
        boolean exists = jdbc.sql("""
                SELECT COUNT(*) FROM servers WHERE name = :name OR (host = :host AND port = :port)
                """)
                .param("name", name).param("host", address.host()).param("port", address.port())
                .query(Long.class).single() > 0;
        if (exists) {
            throw new Rejected("이미 등록된 서버 이름 또는 주소입니다.");
        }
    }

    /** 포트가 기본값이고 도메인이면 SRV 를 따라간다 (수집기와 같은 규칙) */
    private SrvResolver.Target connectTarget(String host, int port) {
        if (port == MinecraftPinger.DEFAULT_PORT && !isIpLiteral(host)) {
            var srv = srvResolver.resolve(host);
            if (srv.isPresent()) {
                return srv.get();
            }
        }
        return new SrvResolver.Target(host, port);
    }

    private static boolean isIpLiteral(String host) {
        return IPV4.matcher(host).matches() || host.contains(":");
    }

    /** "IP|포트" 목록. 같은 서버인지 비교할 때 쓴다 */
    static Set<String> endpoints(List<InetAddress> addresses, int port) {
        Set<String> set = new LinkedHashSet<>();
        for (InetAddress a : addresses) {
            set.add(a.getHostAddress() + "|" + port);
        }
        return set;
    }

    /**
     * 같은 서버를 다른 이름·주소(도메인, IP, SRV 대상)로 또 등록하는 것을 막는다.
     * 삭제되지 않은 서버들의 실제 접속 IP:포트가 겹치면 거절한다.
     */
    private void rejectSameServer(Set<String> mine) throws Rejected {
        List<Existing> rows = jdbc.sql("SELECT name, host, port FROM servers WHERE deleted_at IS NULL")
                .query((rs, n) -> new Existing(rs.getString("name"), rs.getString("host"), rs.getInt("port")))
                .list();
        String same = sameServer(mine, rows);
        if (same != null) {
            log.info("add rejected: same endpoint as server '{}'", same);
            throw new Rejected("같은 서버가 이미 '" + same + "' 이름으로 등록되어 있습니다.");
        }
    }

    record Existing(String name, String host, int port) {
    }

    private record CachedEndpoints(Set<String> endpoints, Instant at) {
    }

    /**
     * mine 과 같은 IP:포트를 쓰는 기존 서버 이름 (없으면 null).
     * 기존 서버 주소는 몇 분 동안 캐시해 두고, 새로 조회할 때도 동시에 몇 개씩만 한다.
     * 제한 시간 안에 확인하지 못한 서버는 비교에서 빠지고, 남은 조회는 취소한다.
     */
    String sameServer(Set<String> mine, List<Existing> rows) throws Rejected {
        Instant now = clock.instant();
        endpointCache.values().removeIf(c -> c.at().plus(ENDPOINT_CACHE_TTL).isBefore(now));

        Map<Existing, Future<Set<String>>> lookups = new LinkedHashMap<>();
        for (Existing e : rows) {
            CachedEndpoints cached = endpointCache.get(cacheKey(e));
            if (cached != null) {
                if (!Collections.disjoint(mine, cached.endpoints())) {
                    return e.name();
                }
                continue;
            }
            lookups.put(e, DNS.submit(() -> lookupEndpoints(e)));
        }
        long deadline = System.nanoTime() + DNS_TIMEOUT.toNanos();
        try {
            for (var entry : lookups.entrySet()) {
                Set<String> theirs;
                try {
                    theirs = entry.getValue().get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (TimeoutException | ExecutionException e) {
                    continue;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Rejected("서버 주소를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.");
                }
                if (!Collections.disjoint(mine, theirs)) {
                    return entry.getKey().name();
                }
            }
            return null;
        } finally {
            lookups.values().forEach(f -> f.cancel(true)); // 끝난 조회에는 영향 없음
        }
    }

    private Set<String> lookupEndpoints(Existing e) throws InterruptedException {
        lookupSlots.acquire();
        try {
            var t = connectTarget(e.host(), e.port());
            Set<String> found;
            try {
                found = endpoints(List.of(InetAddress.getAllByName(t.host())), t.port());
            } catch (UnknownHostException ex) {
                found = Set.of();
            }
            endpointCache.put(cacheKey(e), new CachedEndpoints(found, clock.instant()));
            return found;
        } finally {
            lookupSlots.release();
        }
    }

    private static String cacheKey(Existing e) {
        return e.host() + "|" + e.port();
    }

    private static List<InetAddress> resolveAll(String host) throws Rejected {
        var future = CompletableFuture.supplyAsync(() -> {
            try {
                return List.of(InetAddress.getAllByName(host)).stream().distinct().toList();
            } catch (UnknownHostException e) {
                return List.<InetAddress>of();
            }
        }, DNS);
        try {
            List<InetAddress> all = future.get(DNS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (all.isEmpty()) {
                throw new Rejected("서버 주소를 찾을 수 없습니다. 도메인을 확인해 주세요.");
            }
            return all;
        } catch (TimeoutException | ExecutionException e) {
            throw new Rejected("서버 주소를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Rejected("서버 주소를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    /** 주소가 여러 IP 를 가리키면 전부 검사한다 (하나만 통과시키고 나머지로 우회하는 것 방지) */
    void checkAddresses(List<InetAddress> addresses) throws Rejected {
        for (InetAddress a : addresses) {
            if (!addressPolicy.isAllowed(a)) {
                throw new Rejected("내부망(사설) 주소를 가리키는 서버는 등록할 수 없습니다.");
            }
        }
        if (addresses.size() > MAX_ADDRESSES) {
            throw new Rejected("서버 주소가 너무 많은 IP를 가리킵니다. (최대 " + MAX_ADDRESSES + "개)");
        }
        for (InetAddress a : addresses) {
            if (a.isLoopbackAddress()) {
                continue; // 로컬 개발 모드(allow-loopback)에서만 여기까지 온다
            }
            String country;
            try {
                country = countries.country(a);
            } catch (LookupFailedException e) {
                log.warn("country lookup failed for {}: {}", a.getHostAddress(), e.getMessage());
                throw new Rejected("서버 IP의 국가를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            }
            if (!"KR".equals(country)) {
                throw new Rejected("국내(KR) IP의 서버만 등록할 수 있습니다. (확인된 국가: " + country + ")");
            }
        }
    }

    // ---------------------------------------------------------------- 타입

    /**
     * @param clientCountry Cloudflare 가 붙여주는 CF-IPCountry (없으면 null)
     */
    public record Request(String name, String address, boolean agreed, String turnstileToken,
                          String clientIp, String clientCountry) {
    }

    record Address(String host, int port, boolean ipLiteral) {
    }

    /** 사용자에게 그대로 보여줄 거절 사유 */
    public static final class Rejected extends Exception {
        public Rejected(String message) {
            super(message);
        }
    }
}
