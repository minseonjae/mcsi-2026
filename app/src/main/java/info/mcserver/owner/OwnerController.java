package info.mcserver.owner;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import info.mcserver.alert.AlertService;
import info.mcserver.member.Member;
import info.mcserver.member.MemberService;
import info.mcserver.web.ReportCard;
import info.mcserver.web.SiteCache;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 서버 주인 인증(/me/servers/{id}/verify)과 서버 관리(/me/servers/{id}: 성적표, 소개, 배너, 알림).
 * 회원 로그인이 필요하다 (SecurityConfig).
 * 주인이 아니면 관리 화면과 저장 요청 모두 404.
 */
@Controller
@RequestMapping("/me/servers/{id}")
public class OwnerController {

    private static final String LOGIN = "redirect:/login";

    private final OwnerService owners;
    private final MemberService members;
    private final AlertService alerts;
    private final SiteCache cache;

    public OwnerController(OwnerService owners, MemberService members, AlertService alerts, SiteCache cache) {
        this.owners = owners;
        this.members = members;
        this.alerts = alerts;
        this.cache = cache;
    }

    /** 인증 코드와 입력 내용이 담긴 화면이라 저장하지 않게 */
    @ModelAttribute
    void noStore(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    // ---------------------------------------------------------------- 인증

    @GetMapping("/verify")
    String verifyPage(@PathVariable long id, @AuthenticationPrincipal Member member, Model model) {
        if (!active(member)) {
            return LOGIN;
        }
        var server = owners.server(id).orElseThrow(NotOwner::new);
        var owner = owners.owner(id);
        if (owner.isPresent() && owner.get().memberId() == member.id()) {
            return "redirect:/me/servers/" + id;
        }
        model.addAttribute("target", server);
        model.addAttribute("code", owners.code(member.id(), id));
        model.addAttribute("ownedByOther", owner.isPresent());
        return "owner/verify";
    }

    @PostMapping("/verify")
    String verify(@PathVariable long id, @AuthenticationPrincipal Member member, RedirectAttributes ra) {
        if (!active(member)) {
            return LOGIN;
        }
        try {
            owners.verify(member.id(), id);
        } catch (Rejected e) {
            ra.addFlashAttribute("error", e.getMessage());
            return "redirect:/me/servers/" + id + "/verify";
        }
        ra.addFlashAttribute("message", "인증되었습니다. 이제 이 화면에서 서버를 관리할 수 있습니다. MOTD의 코드는 지워도 됩니다.");
        return "redirect:/me/servers/" + id;
    }

    // ---------------------------------------------------------------- 서버 관리

    @GetMapping
    String settings(@PathVariable long id, @AuthenticationPrincipal Member member, Model model) {
        if (member == null) {
            return LOGIN;
        }
        var server = ownedServer(member, id);
        var intro = owners.intro(id).orElseThrow(NotOwner::new);
        fill(model, server, intro, intro.text(), rows(intro.links()));
        return "owner/settings";
    }

    @PostMapping("/profile")
    String saveProfile(@PathVariable long id, @AuthenticationPrincipal Member member,
                       @RequestParam MultiValueMap<String, String> form, Model model, RedirectAttributes ra) {
        if (member == null) {
            return LOGIN;
        }
        var server = ownedServer(member, id);
        String intro = form.getFirst("intro");
        List<String> kinds = form.getOrDefault("linkKind", List.of());
        List<String> urls = form.getOrDefault("linkUrl", List.of());
        try {
            owners.saveProfile(member.id(), id, intro, kinds, urls);
        } catch (Rejected e) {
            // 쓴 내용을 잃지 않게 다시 보여 준다 (화면에서는 th:text/th:value 로 이스케이프됨)
            model.addAttribute("error", e.getMessage());
            fill(model, server, owners.intro(id).orElseThrow(NotOwner::new), intro == null ? "" : intro,
                    rawLinks(kinds, urls));
            return "owner/settings";
        }
        ra.addFlashAttribute("message", "소개를 저장했습니다.");
        return "redirect:/me/servers/" + id;
    }

    @PostMapping("/banner")
    String uploadBanner(@PathVariable long id, @AuthenticationPrincipal Member member,
                        @RequestParam(required = false) MultipartFile banner, RedirectAttributes ra) {
        if (member == null) {
            return LOGIN;
        }
        ownedServer(member, id);
        try {
            if (banner == null || banner.isEmpty()) {
                throw new Rejected("이미지 파일을 골라 주세요.");
            }
            if (banner.getSize() > BannerImage.MAX_BYTES) {
                throw new Rejected("배너는 1MB 이하 파일만 올릴 수 있습니다.");
            }
            owners.saveBanner(member.id(), id, banner.getBytes());
        } catch (Rejected e) {
            ra.addFlashAttribute("error", e.getMessage());
            return "redirect:/me/servers/" + id;
        } catch (IOException e) {
            ra.addFlashAttribute("error", "파일을 받지 못했습니다. 다시 시도해 주세요.");
            return "redirect:/me/servers/" + id;
        }
        ra.addFlashAttribute("message", "배너를 올렸습니다.");
        return "redirect:/me/servers/" + id;
    }

    @PostMapping("/banner/delete")
    String deleteBanner(@PathVariable long id, @AuthenticationPrincipal Member member, RedirectAttributes ra) {
        if (member == null) {
            return LOGIN;
        }
        owners.deleteBanner(member.id(), id);
        ra.addFlashAttribute("message", "배너를 지웠습니다.");
        return "redirect:/me/servers/" + id;
    }

    @PostMapping("/release")
    String release(@PathVariable long id, @AuthenticationPrincipal Member member,
                   @RequestParam(defaultValue = "false") boolean confirm, RedirectAttributes ra) {
        if (member == null) {
            return LOGIN;
        }
        if (!confirm) {
            ownedServer(member, id);
            ra.addFlashAttribute("error", "주인 그만두기에 체크해 주세요.");
            return "redirect:/me/servers/" + id;
        }
        owners.release(member.id(), id);
        return "redirect:/me?released";
    }

    // ---------------------------------------------------------------- 공통

    /** 회원 로그인이고 회원 정보가 남아 있는지 (다른 곳에서 탈퇴한 뒤 남은 세션 제외) */
    private boolean active(Member member) {
        return member != null && members.account(member.id()).isPresent();
    }

    private OwnerService.Target ownedServer(Member member, long id) {
        var server = owners.server(id).orElseThrow(NotOwner::new);
        if (!owners.isOwner(member.id(), id)) {
            throw new NotOwner();
        }
        return server;
    }

    private void fill(Model model, OwnerService.Target server, OwnerService.Intro intro, String text,
                      List<LinkRow> links) {
        model.addAttribute("target", server);
        model.addAttribute("reports", reports(server));
        model.addAttribute("intro", intro);
        model.addAttribute("introText", text);
        model.addAttribute("introMax", ProfileInput.INTRO_MAX);
        model.addAttribute("linkRows", padded(links));
        model.addAttribute("linkKinds", LinkKind.values());
        model.addAttribute("bannerMaxBytes", BannerImage.MAX_BYTES);
        model.addAttribute("alerts", alerts.settings(server.id()));
    }

    /** 성적표. 방금 등록돼 화면 캐시에 아직 없는 서버는 비어 있다 */
    private List<ReportCard> reports(OwnerService.Target server) {
        var snap = cache.get();
        var view = snap.find(server.name());
        return view == null ? List.of() : cache.reports(snap, view);
    }

    private static List<LinkRow> rows(List<ServerLink> links) {
        return links.stream().map(l -> new LinkRow(l.kind().key(), l.url())).toList();
    }

    private static List<LinkRow> rawLinks(List<String> kinds, List<String> urls) {
        var rows = new ArrayList<LinkRow>();
        for (int i = 0; i < Math.min(urls.size(), ProfileInput.LINK_MAX); i++) {
            rows.add(new LinkRow(i < kinds.size() ? kinds.get(i) : "", urls.get(i)));
        }
        return rows;
    }

    /** 입력 칸은 항상 3줄 */
    private static List<LinkRow> padded(List<LinkRow> rows) {
        var out = new ArrayList<>(rows.subList(0, Math.min(rows.size(), ProfileInput.LINK_MAX)));
        while (out.size() < ProfileInput.LINK_MAX) {
            out.add(new LinkRow(LinkKind.DISCORD.key(), ""));
        }
        return out;
    }

    /** 입력 칸 한 줄 (종류 키, 주소) */
    public record LinkRow(String kind, String url) {
    }
}
