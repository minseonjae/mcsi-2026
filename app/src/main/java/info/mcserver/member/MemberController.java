package info.mcserver.member;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import info.mcserver.owner.OwnerService;

@Controller
public class MemberController {

    private final LoginProviders providers;
    private final MemberService members;
    private final OwnerService owners;

    public MemberController(LoginProviders providers, MemberService members, OwnerService owners) {
        this.providers = providers;
        this.members = members;
        this.owners = owners;
    }

    @GetMapping("/login")
    String login(@AuthenticationPrincipal Member member, @RequestParam(required = false) String error, Model model) {
        if (member != null) {
            return "redirect:/me";
        }
        model.addAttribute("providers", providers.ids());
        model.addAttribute("error", error != null);
        return "login";
    }

    @GetMapping("/me")
    String me(@AuthenticationPrincipal Member member, HttpServletRequest request, HttpServletResponse response,
              Model model) {
        if (member == null) { // 회원이 아닌 로그인(관리자 등)
            return "redirect:/login";
        }
        var account = members.account(member.id());
        if (account.isEmpty()) { // 다른 곳에서 탈퇴한 뒤 남은 세션
            logout(request, response);
            return "redirect:/login";
        }
        model.addAttribute("account", account.get());
        model.addAttribute("myServers", owners.ownedServers(member.id()));
        return "me";
    }

    @PostMapping("/me/delete")
    String delete(@AuthenticationPrincipal Member member, @RequestParam(defaultValue = "false") boolean confirm,
                  HttpServletRequest request, HttpServletResponse response) {
        if (member == null) {
            return "redirect:/login";
        }
        if (!confirm) {
            return "redirect:/me?confirm";
        }
        members.delete(member.id());
        logout(request, response);
        return "redirect:/?deleted";
    }

    private static void logout(HttpServletRequest request, HttpServletResponse response) {
        new SecurityContextLogoutHandler().logout(request, response,
                SecurityContextHolder.getContext().getAuthentication());
    }
}
