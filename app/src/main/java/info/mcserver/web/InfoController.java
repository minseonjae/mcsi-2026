package info.mcserver.web;

import info.mcserver.collector.StatsWriter;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** 이용약관, 개인정보처리방침 */
@Controller
public class InfoController {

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
