package info.mcserver.web;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import info.mcserver.web.PromoBanner.Style;
import info.mcserver.web.SiteCache.Snapshot;

/**
 * 홍보 배너 이미지. 다른 사이트에 붙인 배너는 방문자마다 불려 오므로, 그린 PNG 를 서버·스타일별로
 * 수집 회차마다 한 번만 만들어 메모리에 둔다 (회차가 바뀌면 통째로 버림). 받는 쪽도 1분 캐시.
 * 칸 수는 그 회차 스냅숏의 서버로 정해진다 (무료 1칸, 유료는 스타일 수만큼) — 그 밖의 이름·스타일은
 * 404 이거나 기본 칸으로 모이므로, 회차마다 서버·스타일 하나를 두 번 그리는 일은 없다.
 * 한꺼번에 그리는 수도 {@link #RENDER_SLOTS} 개로 묶고, 오래 밀리면 503 으로 돌려보낸다.
 */
@RestController
public class PromoBannerController {

    static final Duration MAX_AGE = Duration.ofSeconds(60);
    /** 동시에 그리는 배너 수 */
    static final int RENDER_SLOTS = 2;
    /** 그릴 차례를 기다리는 최대 시간. 넘으면 503 */
    static final Duration RENDER_WAIT = Duration.ofSeconds(3);

    private final SiteCache cache;
    private final SiteQueries queries;
    private final AtomicReference<Round> round = new AtomicReference<>(new Round(null, Map.of()));
    final Semaphore renderSlots = new Semaphore(RENDER_SLOTS);
    /** 그린 횟수 (테스트에서 회차마다 한 번만 그리는지 확인용) */
    final AtomicInteger renders = new AtomicInteger();

    public PromoBannerController(SiteCache cache, SiteQueries queries) {
        this.cache = cache;
        this.queries = queries;
    }

    @GetMapping("/banner/{name}.png")
    ResponseEntity<byte[]> banner(@PathVariable String name, @RequestParam(required = false) String style) {
        Snapshot snap = cache.get();
        ServerView server = snap.find(name);
        if (server == null) {
            return ResponseEntity.notFound().build();
        }
        Style chosen = Style.of(style, server.premium()); // 무료 서버는 style 을 무시하고 기본
        byte[] png;
        try {
            png = png(snap, server, chosen);
        } catch (Busy e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, "5")
                    .cacheControl(CacheControl.noStore())
                    .build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(MAX_AGE).cachePublic())
                .body(png);
    }

    private byte[] png(Snapshot snap, ServerView server, Style style) {
        Round r = round.updateAndGet(old -> old.snap() == snap || snap != cache.get() ? old
                : new Round(snap, new ConcurrentHashMap<>()));
        if (r.snap() != snap) {
            return render(server, style); // 요청이 읽은 회차가 이미 지나감: 새 회차 칸을 옛 값으로 채우지 않는다
        }
        Key key = new Key(server.id(), style);
        byte[] png = r.pngs().get(key);
        if (png != null) {
            return png;
        }
        return r.pngs().computeIfAbsent(key, k -> render(server, style));
    }

    /** 칸 수가 스냅숏의 서버·스타일 수로 묶여 있으므로 따로 상한을 두지 않는다. 동시에 그리는 수만 제한 */
    private byte[] render(ServerView server, Style style) {
        boolean acquired = false;
        try {
            acquired = renderSlots.tryAcquire(RENDER_WAIT.toMillis(), TimeUnit.MILLISECONDS);
            if (!acquired) {
                throw new Busy();
            }
            renders.incrementAndGet();
            String favicon = server.hasFavicon() ? queries.favicon(server.id()).orElse(null) : null;
            return PromoBanner.render(server, favicon, style);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Busy();
        } finally {
            if (acquired) {
                renderSlots.release();
            }
        }
    }

    /** 그릴 차례를 얻지 못함 (computeIfAbsent 안에서 던지면 칸에 아무것도 남지 않는다) */
    private static final class Busy extends RuntimeException {
        Busy() {
            super(null, null, false, false);
        }
    }

    private record Round(Snapshot snap, Map<Key, byte[]> pngs) {
    }

    private record Key(long serverId, Style style) {
    }
}
