package info.mcserver.web;

import java.time.Duration;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * 검색엔진용 사이트맵. 첫 화면, 순위 화면, 숨기지 않은 서버의 상세 화면을 알려 준다.
 * 서버 주소는 조합형(NFC)으로 퍼센트 인코딩한다 (rel=canonical 과 같은 주소).
 */
@RestController
public class SitemapController {

    public static final String SITE = "https://mc-server.info";

    private final SiteCache cache;

    public SitemapController(SiteCache cache) {
        this.cache = cache;
    }

    @GetMapping(value = "/sitemap.xml", produces = MediaType.APPLICATION_XML_VALUE)
    ResponseEntity<String> sitemap() {
        StringBuilder xml = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                """);
        url(xml, "/");
        for (RankType t : RankType.values()) {
            url(xml, "/rank/" + t.path());
        }
        for (ServerView s : cache.get().servers()) {
            url(xml, PageController.serverPath(s.name()));
        }
        xml.append("</urlset>\n");
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .contentType(MediaType.APPLICATION_XML)
                .body(xml.toString());
    }

    private static void url(StringBuilder xml, String path) {
        xml.append("  <url><loc>").append(HtmlUtils.htmlEscape(SITE + path)).append("</loc></url>\n");
    }
}
