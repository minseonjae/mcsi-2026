package info.mcserver.web;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.util.UriUtils;

import info.mcserver.McsiProperties;
import info.mcserver.member.Member;

/**
 * 모든 화면 공통 값 (수집 상태, 로그인 버튼, 현재 메뉴, 대표 주소). 방문자 수는 관리자 화면에서만.
 *
 * <p>@Controller 가 붙은 모든 컨트롤러에 적용한다. 스프링 부트의 오류 화면(404, 500)과 관리자 화면도
 * 같은 틀을 쓰므로, 거기서도 로그인·계정 버튼과 수집 상태가 똑같이 보이게 하려는 것.
 */
@ControllerAdvice(annotations = Controller.class)
public class LayoutModel {

    private static final Logger log = LoggerFactory.getLogger(LayoutModel.class);

    private final SiteCache cache;
    private final Clock clock;
    private final Duration interval;

    public LayoutModel(SiteCache cache, Clock clock, McsiProperties props) {
        this.cache = cache;
        this.clock = clock;
        this.interval = props.collector().interval();
    }

    @ModelAttribute
    void common(Model model, HttpServletRequest request) {
        // 로그인 버튼은 항상 보인다. 키가 없으면 로그인 화면에서 "준비 중"으로 안내
        var auth = SecurityContextHolder.getContext().getAuthentication();
        model.addAttribute("member", auth != null && auth.getPrincipal() instanceof Member m ? m : null);
        model.addAttribute("navSection", section(request.getRequestURI()));
        model.addAttribute("collectorStatus", collectorStatus());
        model.addAttribute("canonicalPath", canonicalPath(request.getRequestURI(), request.getParameter("page")));
    }

    /** 왼쪽 메뉴에서 밝게 표시할 항목 */
    static String section(String path) {
        if (path.equals("/") || path.startsWith("/server/")) {
            return "home";
        }
        for (String s : new String[] {"rank", "add", "premium", "me", "login"}) {
            if (path.equals("/" + s) || path.startsWith("/" + s + "/")) {
                return s;
            }
        }
        return "";
    }

    /**
     * 검색엔진용 대표 주소(rel=canonical). 요청 주소를 조합형(NFC)으로 맞추고 퍼센트 인코딩한다.
     * 검색어 같은 쿼리는 버리고, 2쪽 이상인 page 만 남긴다. 예: "/server/%EB%B8%94", "/rank/players?page=2"
     */
    static String canonicalPath(String requestUri, String page) {
        String path = requestUri == null ? "/" : requestUri;
        int semi = path.indexOf(';');
        if (semi >= 0) {
            path = path.substring(0, semi);
        }
        try {
            path = UriUtils.decode(path, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "/";
        }
        path = UriUtils.encodePath(Normalizer.normalize(path, Normalizer.Form.NFC), StandardCharsets.UTF_8);
        if (path.isEmpty() || path.charAt(0) != '/') {
            path = "/" + path;
        }
        return withPage(path, page);
    }

    /** path 뒤에 page 를 붙인다. 숫자가 아니거나 1 이하면 붙이지 않는다 */
    static String withPage(String path, String page) {
        if (page == null) {
            return path;
        }
        try {
            int n = Integer.parseInt(page.strip());
            return n > 1 ? path + "?page=" + n : path;
        } catch (NumberFormatException e) {
            return path;
        }
    }

    /** 마지막 수집이 주기의 3배 넘게 지났으면 "수집 지연". 캐시를 못 만들면(DB 장애) 표시하지 않는다 */
    private CollectorStatus collectorStatus() {
        Instant last;
        try {
            last = cache.get().home().lastRound();
        } catch (RuntimeException e) {
            log.debug("collector status unavailable", e);
            return null;
        }
        boolean healthy = last != null && Duration.between(last, clock.instant()).compareTo(interval.multipliedBy(3)) <= 0;
        return new CollectorStatus(healthy, last, label(interval));
    }

    static String label(Duration d) {
        if (d.toSeconds() % 60 == 0) {
            return d.toMinutes() + "분";
        }
        return d.toSeconds() + "초";
    }

    public record CollectorStatus(boolean healthy, Instant lastRound, String intervalLabel) {
    }
}
