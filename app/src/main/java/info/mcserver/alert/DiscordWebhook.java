package info.mcserver.alert;

import java.util.regex.Pattern;

import info.mcserver.owner.Rejected;

/**
 * 디스코드 웹후크 주소. https://discord.com/api/webhooks/{숫자 id}/{토큰} 모양만 받는다
 * (discordapp.com 도 같은 곳이라 받되, 저장은 discord.com 으로). 다른 주소로는 절대 보내지 않게 해서
 * 이 기능으로 내부망이나 다른 사이트에 요청을 보낼 수 없게 한다 (SSRF 방지).
 */
public record DiscordWebhook(String id, String token) {

    static final int INPUT_MAX = 300;
    private static final Pattern URL = Pattern.compile(
            "https://(?:discord|discordapp)\\.com/api/webhooks/([0-9]{17,20})/([A-Za-z0-9_-]{50,100})");

    public static DiscordWebhook parse(String raw) throws Rejected {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty()) {
            throw new Rejected("웹후크 주소를 넣어 주세요.");
        }
        var m = s.length() > INPUT_MAX ? null : URL.matcher(s);
        if (m == null || !m.matches()) {
            throw new Rejected("디스코드 웹후크 주소만 넣을 수 있습니다. (https://discord.com/api/webhooks/... 모양)");
        }
        return new DiscordWebhook(m.group(1), m.group(2));
    }

    public String url() {
        return "https://discord.com/api/webhooks/" + id + "/" + token;
    }

    /** 화면에 보여 줄 끝 4글자 */
    public String hint() {
        return token.substring(token.length() - 4);
    }

    /** 로그에 토큰이 남지 않게 */
    @Override
    public String toString() {
        return "DiscordWebhook[" + id + "/…" + hint() + "]";
    }
}
