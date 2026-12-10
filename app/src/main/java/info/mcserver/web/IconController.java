package info.mcserver.web;

import java.time.Duration;
import java.util.Base64;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import info.mcserver.ping.MinecraftPinger;

/** 서버 아이콘. DB 에는 "data:image/png;base64,..." 형태로 저장돼 있다. */
@RestController
public class IconController {

    private final SiteQueries queries;

    public IconController(SiteQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/icon/{id}.png")
    ResponseEntity<byte[]> icon(@PathVariable long id) {
        return queries.favicon(id)
                .filter(f -> f.startsWith(MinecraftPinger.PNG_DATA_URI))
                .map(f -> {
                    try {
                        return Base64.getMimeDecoder().decode(f.substring(MinecraftPinger.PNG_DATA_URI.length()));
                    } catch (IllegalArgumentException e) {
                        return null;
                    }
                })
                .map(png -> ResponseEntity.ok()
                        .contentType(MediaType.IMAGE_PNG)
                        .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                        .body(png))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
