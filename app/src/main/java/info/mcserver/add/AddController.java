package info.mcserver.add;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import info.mcserver.McsiProperties;
import info.mcserver.add.AddServerService.Rejected;
import info.mcserver.web.ClientIp;
import jakarta.servlet.http.HttpServletRequest;

@Controller
public class AddController {

    private final AddServerService service;
    private final McsiProperties.Add props;

    public AddController(AddServerService service, McsiProperties props) {
        this.service = service;
        this.props = props.add();
    }

    @GetMapping("/add")
    String form(Model model) {
        prepare(model, "", "");
        return "add";
    }

    @PostMapping("/add")
    String submit(@RequestParam(defaultValue = "") String name,
                  @RequestParam(defaultValue = "") String address,
                  @RequestParam(defaultValue = "false") boolean agree,
                  @RequestParam(name = "cf-turnstile-response", defaultValue = "") String token,
                  HttpServletRequest request, Model model, RedirectAttributes redirect) {
        try {
            String added = service.add(new AddServerService.Request(
                    name, address, agree, token, ClientIp.of(request), ClientIp.country(request)));
            redirect.addFlashAttribute("added", true);
            return "redirect:" + UriComponentsBuilder.fromPath("/server/{name}").buildAndExpand(added).encode().toUriString();
        } catch (Rejected e) {
            prepare(model, name, address);
            model.addAttribute("error", e.getMessage());
            return "add";
        }
    }

    private void prepare(Model model, String name, String address) {
        model.addAttribute("enabled", service.enabled());
        model.addAttribute("siteKey", props.turnstileSiteKey());
        model.addAttribute("name", name);
        model.addAttribute("address", address);
        model.addAttribute("nameMax", AddServerService.NAME_MAX);
    }
}
