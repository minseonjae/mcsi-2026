package info.mcserver.owner;

import java.time.Duration;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 서버 배너 이미지. 배너를 새로 올리면 id 가 바뀌므로 같은 주소의 내용은 바뀌지 않지만,
 * 주인이 지우거나 주인이 바뀌면 Cloudflare·브라우저에서도 곧 사라져야 하므로 캐시는 1시간만 둔다
 * (immutable 도 붙이지 않음). 다시 받을 때 ETag 가 같으면 304 (스프링이 처리)라 부담은 작다.
 */
@RestController
public class BannerController {

    static final Duration MAX_AGE = Duration.ofHours(1);

    private final OwnerService owners;

    public BannerController(OwnerService owners) {
        this.owners = owners;
    }

    @GetMapping("/banner-image/{id}.png")
    ResponseEntity<byte[]> banner(@PathVariable long id) {
        return owners.bannerFile(id)
                .map(b -> ResponseEntity.ok()
                        .contentType(MediaType.IMAGE_PNG)
                        .cacheControl(CacheControl.maxAge(MAX_AGE).cachePublic())
                        .eTag("\"" + b.etag() + "\"")
                        .body(b.png()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
