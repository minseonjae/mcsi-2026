package info.mcserver.add;

import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 한국인터넷진흥원(KISA) WHOIS OpenAPI 로 IP 국가를 확인한다. (옛 사이트와 같은 API)
 * 응답 예: {"whois":{"query":"211.234.10.1","registry":"KRNIC","countryCode":"KR"}}
 *
 * <p>http 만 지원해서 키가 암호화되지 않은 채로 전송된다 (옛 사이트도 같음).
 * 같은 IP 는 하루 동안 결과를 기억해 다시 묻지 않는다.
 */
@Component
public class KisaCountryLookup implements CountryLookup {

    static final String ENDPOINT = "http://whois.kisa.or.kr/openapi/ipascc.jsp";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Duration CACHE_TTL = Duration.ofDays(1);
    private static final int CACHE_MAX = 10_000;

    private final String endpoint;
    private final String key;
    private final JsonMapper json;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    @Autowired
    public KisaCountryLookup(McsiProperties props, JsonMapper json, Clock clock) {
        this(ENDPOINT, props.add().kisaApiKey(), json, clock);
    }

    /** 테스트에서 가짜 KISA 서버 주소를 넣을 때 쓴다 */
    KisaCountryLookup(String endpoint, String key, JsonMapper json, Clock clock) {
        this.endpoint = endpoint;
        this.key = key;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public String country(InetAddress address) throws LookupFailedException {
        String ip = address.getHostAddress();
        Cached hit = cache.get(ip);
        if (hit != null && hit.expires.isAfter(clock.instant())) {
            return hit.country;
        }
        if (key == null || key.isBlank()) {
            throw new LookupFailedException("KISA API key not configured");
        }
        var request = HttpRequest.newBuilder(URI.create(endpoint + "?query=" + enc(ip) + "&key=" + enc(key) + "&answer=json"))
                .timeout(TIMEOUT).GET().build();
        JsonNode whois;
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new LookupFailedException("KISA HTTP " + response.statusCode());
            }
            whois = json.readTree(response.body()).path("whois");
        } catch (LookupFailedException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new LookupFailedException("KISA lookup failed: " + e);
        }
        if (whois.has("error")) {
            throw new LookupFailedException("KISA error: " + whois.path("error"));
        }
        String country = whois.path("countryCode").asString("none").toUpperCase(java.util.Locale.ROOT);
        if (cache.size() >= CACHE_MAX) {
            cache.clear();
        }
        cache.put(ip, new Cached(country, clock.instant().plus(CACHE_TTL)));
        return country;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private record Cached(String country, Instant expires) {
    }
}
