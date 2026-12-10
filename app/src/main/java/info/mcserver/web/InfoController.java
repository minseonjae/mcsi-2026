package info.mcserver.web;

import info.mcserver.McsiProperties;
import info.mcserver.collector.StatsWriter;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** 이용약관, 개인정보처리방침, 유료 서버 안내 */
@Controller
public class InfoController {

    private final McsiProperties props;

    public InfoController(McsiProperties props) {
        this.props = props;
    }

    /** 결제는 아직 없음: 가격과 무료/유료 차이만 안내한다 */
    @GetMapping("/premium")
    String premium(Model model) {
        var premium = props.premium();
        model.addAttribute("price", premium == null || premium.price() == null || premium.price().isBlank()
                ? null : premium.price());
        model.addAttribute("freeDays", SiteCache.FREE_DAYS);
        model.addAttribute("premiumDays", SiteCache.PREMIUM_DAYS);
        model.addAttribute("historyKeep", StatsWriter.HISTORY_KEEP);
        return "premium";
    }

    @GetMapping("/terms")
    String terms() {
        return "terms";
    }

    @GetMapping("/privacy")
    String privacy(Model model) {
        model.addAttribute("historyKeep", StatsWriter.HISTORY_KEEP);
        return "privacy";
    }
}
