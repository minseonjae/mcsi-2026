package info.mcserver.alert;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import info.mcserver.web.Fmt;
import info.mcserver.web.PageController;
import info.mcserver.web.ServerView;
import info.mcserver.web.SitemapController;

/**
 * 디스코드로 보내는 글. 서버 이름·주소, 서울 시각, 서버 화면 주소를 넣는다.
 * 이름·주소의 마크다운 글자는 그대로 보이게 하고, @ 뒤에는 보이지 않는 글자를 넣어 멘션이 되지 않게 한다
 * (보낼 때 allowed_mentions 로도 막는다).
 */
final class AlertMessages {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private AlertMessages() {
    }

    /** @param since 장애 시작 (처음 응답하지 않은 확인) */
    static String down(Target t, Instant since, ZoneId zone) {
        return "🔴 서버가 응답하지 않습니다\n"
                + header(t)
                + time(since, zone) + " (서울)부터\n"
                + link(t);
    }

    /** @param at 다시 응답한 확인 시각 */
    static String up(Target t, Duration downtime, Instant at, ZoneId zone) {
        return "🟢 다시 연결됨 (중단 " + Fmt.durationText(downtime) + ")\n"
                + header(t)
                + time(at, zone) + " (서울)\n"
                + link(t);
    }

    static String test(Target t, Instant at, ZoneId zone) {
        return "🔔 MCSI 알림 테스트\n"
                + header(t)
                + time(at, zone) + " (서울)\n"
                + "서버가 응답하지 않거나 다시 연결되면 이 채널로 알려 드립니다.\n"
                + link(t);
    }

    private static String header(Target t) {
        return "**" + escape(t.name()) + "** (" + escape(ServerView.displayAddress(t.host(), t.port())) + ")\n";
    }

    private static String time(Instant at, ZoneId zone) {
        return TIME.withZone(zone).format(at);
    }

    /** 꺾쇠로 감싸 디스코드가 링크 미리보기를 붙이지 않게. 주소에 남을 수 있는 @ 도 인코딩한다 */
    private static String link(Target t) {
        return "<" + SitemapController.SITE + PageController.serverPath(t.name()).replace("@", "%40") + ">";
    }

    /** 마크다운 서식 글자 앞에 \ 를 붙이고, @ 뒤에 폭 없는 공백을 넣는다 */
    static String escape(String s) {
        var sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ("\\*_~`|[]".indexOf(c) >= 0) {
                sb.append('\\');
            }
            sb.append(c);
            if (c == '@') {
                sb.append('​');
            }
        }
        return sb.toString().replace('\n', ' ').replace('\r', ' ');
    }

    /** 알림에 넣는 서버 정보 */
    record Target(long id, String name, String host, int port) {
    }
}
