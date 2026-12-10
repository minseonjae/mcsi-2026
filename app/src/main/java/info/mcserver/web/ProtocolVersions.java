package info.mcserver.web;

import java.util.Locale;
import java.util.Map;

/**
 * 프로토콜 번호 → 공식 버전 이름. 서버가 보내는 버전 글자는 주인이 마음대로 바꿀 수 있어서
 * 통계(버전 분포, 순위표)에는 프로토콜 번호를 쓴다. 주인이 쓴 글자는 서버 상세 화면에만 보여준다.
 *
 * <p>새 마인크래프트 버전이 나오면 여기에 한 줄 추가한다. 모르는 번호는 "프로토콜 N" 으로 보인다.
 * 프록시(Velocity, BungeeCord 등)는 지원하는 가장 최신 버전의 번호를 보내므로 "최신 지원 버전"으로 읽어야 한다.
 */
public final class ProtocolVersions {

    private static final Map<Integer, String> NAMES = Map.ofEntries(
            Map.entry(47, "1.8.x"),
            Map.entry(107, "1.9"), Map.entry(108, "1.9.1"), Map.entry(109, "1.9.2"), Map.entry(110, "1.9.4"),
            Map.entry(210, "1.10.x"),
            Map.entry(315, "1.11"), Map.entry(316, "1.11.2"),
            Map.entry(335, "1.12"), Map.entry(338, "1.12.1"), Map.entry(340, "1.12.2"),
            Map.entry(393, "1.13"), Map.entry(401, "1.13.1"), Map.entry(404, "1.13.2"),
            Map.entry(477, "1.14"), Map.entry(480, "1.14.1"), Map.entry(485, "1.14.2"), Map.entry(490, "1.14.3"),
            Map.entry(498, "1.14.4"),
            Map.entry(573, "1.15"), Map.entry(575, "1.15.1"), Map.entry(578, "1.15.2"),
            Map.entry(735, "1.16"), Map.entry(736, "1.16.1"), Map.entry(751, "1.16.2"), Map.entry(753, "1.16.3"),
            Map.entry(754, "1.16.4-1.16.5"),
            Map.entry(755, "1.17"), Map.entry(756, "1.17.1"),
            Map.entry(757, "1.18-1.18.1"), Map.entry(758, "1.18.2"),
            Map.entry(759, "1.19"), Map.entry(760, "1.19.1-1.19.2"), Map.entry(761, "1.19.3"), Map.entry(762, "1.19.4"),
            Map.entry(763, "1.20-1.20.1"), Map.entry(764, "1.20.2"), Map.entry(765, "1.20.3-1.20.4"),
            Map.entry(766, "1.20.5-1.20.6"),
            Map.entry(767, "1.21-1.21.1"), Map.entry(768, "1.21.2-1.21.3"), Map.entry(769, "1.21.4"),
            Map.entry(770, "1.21.5"), Map.entry(771, "1.21.6"), Map.entry(772, "1.21.7-1.21.8"),
            Map.entry(773, "1.21.9-1.21.10"), Map.entry(774, "1.21.11"),
            Map.entry(775, "26.1.x"));

    /** 버전 글자에 이 이름이 있으면 프록시로 본다 */
    private static final String[] PROXIES = {"velocity", "bungeecord", "waterfall", "flamecord", "travertine"};

    private ProtocolVersions() {
    }

    /**
     * 공식 버전 이름. 번호가 없으면 "알 수 없음", 음수(-1 등)면 "점검 중", 모르는 번호면 "프로토콜 N".
     * 점검 플러그인은 접속을 막으려고 -1 같은 음수 번호를 보낸다.
     */
    /** 표에 있는 번호인지 (모르는 번호는 이름에 이미 번호가 들어가므로 따로 덧붙이지 않음) */
    public static boolean isKnown(Integer protocol) {
        return protocol != null && NAMES.containsKey(protocol);
    }

    public static String name(Integer protocol) {
        if (protocol == null) {
            return "알 수 없음";
        }
        if (protocol < 0) {
            return "점검 중";
        }
        String n = NAMES.get(protocol);
        return n != null ? n : "프로토콜 " + protocol;
    }

    /** 서버가 보낸 버전 글자로 프록시인지 판단 (글자는 바뀔 수 있으니 참고용) */
    public static boolean isProxy(String versionText) {
        if (versionText == null) {
            return false;
        }
        String v = versionText.toLowerCase(Locale.ROOT);
        for (String p : PROXIES) {
            if (v.contains(p)) {
                return true;
            }
        }
        return false;
    }
}
