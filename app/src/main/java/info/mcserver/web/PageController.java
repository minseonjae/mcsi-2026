package info.mcserver.web;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.View;
import org.springframework.web.util.UriUtils;

import info.mcserver.owner.OwnerService;
import info.mcserver.web.SiteCache.RankEntry;
import info.mcserver.web.SiteCache.Snapshot;

@Controller
public class PageController {

    static final int PAGE_SIZE = 10;
    static final int MAX_QUERY_LENGTH = 64;
    static final int HOME_TOP = 5;

    private final SiteCache cache;
    private final OwnerService owners;

    public PageController(SiteCache cache, OwnerService owners) {
        this.cache = cache;
        this.owners = owners;
    }

    @GetMapping("/")
    String home(Model model) {
        Snapshot s = cache.get();
        List<RankEntry> live = s.rankings().get(RankType.PLAYERS);
        model.addAttribute("home", s.home());
        model.addAttribute("top", live.subList(0, Math.min(HOME_TOP, live.size())));
        return "index";
    }

    @GetMapping("/server/{name}")
    String server(@PathVariable String name, Model model, HttpServletRequest request) {
        Snapshot snap = cache.get();
        ServerView server = snap.find(name);
        if (server == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "해당 서버의 데이터가 존재하지 않습니다!");
        }
        String path = serverPath(server.name());
        if (!Normalizer.isNormalized(name, Normalizer.Form.NFC)) {
            // 자모 분리형(NFD) 옛 링크는 조합형 주소로 한 번에 옮긴다 (같은 서버가 주소 두 개를 갖지 않게)
            request.setAttribute(View.RESPONSE_STATUS_ATTRIBUTE, HttpStatus.MOVED_PERMANENTLY);
            return "redirect:" + path;
        }
        model.addAttribute("canonicalPath", path);
        model.addAttribute("server", server);
        model.addAttribute("chartJson", server.checked() ? cache.serverChart(server.id()) : null);
        model.addAttribute("longTerm", cache.longTerm(snap, server));
        model.addAttribute("stats", cache.serverStats(snap, server));
        // 유료 분석: 무료 서버는 null (화면에는 무엇이 들어 있는지만 안내)
        model.addAttribute("analytics", cache.analytics(snap, server));
        // 인증된 주인이 쓴 소개 (주인이 없으면 null). 바로 반영되도록 캐시하지 않고 매번 읽는다
        model.addAttribute("intro", owners.intro(server.id()).orElse(null));
        // 홍보 배너: 무료 서버는 기본 스타일만, 유료 서버는 스타일을 고를 수 있다
        model.addAttribute("promo", PromoBanner.options(server));
        return "server";
    }

    @GetMapping("/rank")
    String rankIndex() {
        return "redirect:/rank/players";
    }

    @GetMapping("/rank/players")
    String rankPlayers(@RequestParam(defaultValue = "1") int page, Model model) {
        return rank(RankType.PLAYERS, page, model);
    }

    @GetMapping("/rank/peak/{period}")
    String rankPeak(@PathVariable String period, @RequestParam(defaultValue = "1") int page, Model model) {
        RankType type = RankType.ofPath("peak/" + period)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return rank(type, page, model);
    }

    private String rank(RankType type, int page, Model model) {
        Snapshot s = cache.get();
        List<RankEntry> all = s.rankings().get(type);
        var paging = Paging.of(all.size(), page, PAGE_SIZE);
        model.addAttribute("type", type);
        model.addAttribute("types", RankType.values());
        model.addAttribute("entries", all.subList(paging.from(), paging.to()));
        model.addAttribute("paging", paging);
        // 대표 주소는 실제로 보여준 쪽 번호로 (범위를 벗어난 page 는 맞춘 값)
        model.addAttribute("canonicalPath", LayoutModel.withPage("/rank/" + type.path(), String.valueOf(paging.page())));
        return "rank";
    }

    @GetMapping("/search")
    String search(@RequestParam(defaultValue = "") String q, Model model) {
        String query = Normalizer.normalize(q, Normalizer.Form.NFC).strip();
        if (query.length() > MAX_QUERY_LENGTH) {
            query = query.substring(0, MAX_QUERY_LENGTH);
        }
        model.addAttribute("q", query);
        model.addAttribute("results", query.isEmpty() ? List.of() : cache.get().search(query));
        return "search";
    }

    /** 서버 상세 주소. 이름은 조합형(NFC)이고, "/" 같은 글자도 한 칸 안에 들어가게 인코딩한다 */
    public static String serverPath(String name) {
        return "/server/" + UriUtils.encodePathSegment(Normalizer.normalize(name, Normalizer.Form.NFC),
                StandardCharsets.UTF_8);
    }

    /**
     * 페이지 번호 계산. 앞뒤로 2쪽씩, 모두 5개 번호를 보여준다 (옛 사이트와 같은 방식).
     * 범위를 벗어난 page 는 가장 가까운 쪽으로 맞춘다.
     */
    public record Paging(int page, int lastPage, int from, int to, List<Integer> numbers) {

        static Paging of(int total, int requested, int size) {
            int last = Math.max(1, (total + size - 1) / size);
            int page = Math.clamp(requested, 1, last);
            int start = Math.max(1, Math.min(page - 2, last - 4));
            int end = Math.min(last, start + 4);
            List<Integer> numbers = java.util.stream.IntStream.rangeClosed(start, end).boxed().toList();
            int from = Math.min(total, (page - 1) * size);
            return new Paging(page, last, from, Math.min(total, from + size), numbers);
        }
    }
}
