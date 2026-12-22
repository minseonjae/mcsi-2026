package info.mcserver.alert;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import info.mcserver.member.Member;
import info.mcserver.owner.NotOwner;
import info.mcserver.owner.OwnerService;
import info.mcserver.owner.Rejected;

/**
 * 디스코드 알림 설정 (서버 소개 관리 화면의 한 칸). 회원 로그인 필요, 주인이 아니면 404.
 * 처리한 뒤에는 관리 화면으로 돌아간다. 입력한 주소는 오류가 나도 화면에 다시 넣지 않는다 (토큰이 들어 있음).
 */
@Controller
@RequestMapping("/me/servers/{id}/alerts")
public class AlertController {

    private final AlertService alerts;
    private final OwnerService owners;

    public AlertController(AlertService alerts, OwnerService owners) {
        this.alerts = alerts;
        this.owners = owners;
    }

    @PostMapping
    String save(@PathVariable long id, @AuthenticationPrincipal Member member,
                @RequestParam(required = false) String webhook, RedirectAttributes ra) {
        if (member == null) {
            return "redirect:/login";
        }
        requireOwner(member, id);
        try {
            alerts.save(member.id(), id, webhook);
        } catch (Rejected e) {
            ra.addFlashAttribute("error", e.getMessage());
            return back(id);
        }
        ra.addFlashAttribute("message", "디스코드 알림을 저장했습니다. 테스트 보내기로 확인해 보세요.");
        return back(id);
    }

    @PostMapping("/test")
    String test(@PathVariable long id, @AuthenticationPrincipal Member member, RedirectAttributes ra) {
        if (member == null) {
            return "redirect:/login";
        }
        requireOwner(member, id);
        try {
            ra.addFlashAttribute("message", alerts.sendTest(member.id(), id));
        } catch (Rejected e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return back(id);
    }

    @PostMapping("/delete")
    String delete(@PathVariable long id, @AuthenticationPrincipal Member member, RedirectAttributes ra) {
        if (member == null) {
            return "redirect:/login";
        }
        requireOwner(member, id);
        alerts.delete(member.id(), id);
        ra.addFlashAttribute("message", "디스코드 알림을 껐습니다.");
        return back(id);
    }

    private void requireOwner(Member member, long id) {
        if (owners.server(id).isEmpty() || !owners.isOwner(member.id(), id)) {
            throw new NotOwner();
        }
    }

    private static String back(long id) {
        return "redirect:/me/servers/" + id;
    }
}
