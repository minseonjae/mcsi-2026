package info.mcserver.web;

import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

/** 옛 사이트 주소(북마크, 검색엔진)를 새 주소로 영구 이동(301) */
@Controller
public class LegacyRedirectController {

    @GetMapping({"/Server", "/Server/"})
    ResponseEntity<Void> server(@RequestParam(required = false) String name) {
        if (name == null || name.isBlank()) {
            return moved("/");
        }
        return moved(UriComponentsBuilder.fromPath("/server/{name}").buildAndExpand(name).encode().toUriString());
    }

    @GetMapping({"/Server/Top/Players", "/Server/Top/Players/"})
    ResponseEntity<Void> players() {
        return moved("/rank/players");
    }

    /** 옛 메뉴는 AllDay/ToDay/YesterDay, 실제 폴더는 Allday/Today/Yesterday 라 둘 다 받는다 */
    @GetMapping({"/Server/Top/Peak/{period}", "/Server/Top/Peak/{period}/"})
    ResponseEntity<Void> peak(@PathVariable String period) {
        return switch (period.toLowerCase(Locale.ROOT)) {
            case "allday" -> moved("/rank/peak/all");
            case "today" -> moved("/rank/peak/today");
            case "yesterday" -> moved("/rank/peak/yesterday");
            default -> ResponseEntity.notFound().build();
        };
    }

    @GetMapping({"/Search", "/Search/"})
    ResponseEntity<Void> search(@RequestParam(defaultValue = "") String search) {
        return moved(UriComponentsBuilder.fromPath("/search").queryParam("q", "{q}")
                .buildAndExpand(search).encode().toUriString());
    }

    @GetMapping({"/Chart", "/Chart/"})
    ResponseEntity<Void> chart() {
        return moved("/");
    }

    @GetMapping({"/Add", "/Add/"})
    ResponseEntity<Void> add() {
        return moved("/add");
    }

    @GetMapping({"/TermsAndConditions", "/TermsAndConditions/"})
    ResponseEntity<Void> terms() {
        return moved("/terms");
    }

    @GetMapping({"/PrivacyAgreement", "/PrivacyAgreement/"})
    ResponseEntity<Void> privacy() {
        return moved("/privacy");
    }

    private static ResponseEntity<Void> moved(String location) {
        return ResponseEntity.status(HttpStatus.MOVED_PERMANENTLY).header("Location", location).build();
    }
}
