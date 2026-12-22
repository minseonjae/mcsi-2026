package info.mcserver.owner;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 서버 소개 입력 검사 (소개글, 링크). DB 를 쓰지 않는 순수 함수라 단위 테스트로 확인한다.
 * 저장한 값은 화면에서 항상 이스케이프해서 보여 준다 (th:text, th:href).
 */
public final class ProfileInput {

    public static final int INTRO_MAX = 1000;
    public static final int LINK_MAX = 3;
    public static final int URL_MAX = 500;

    private static final Pattern HOSTNAME = Pattern.compile(
            "^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)(\\.([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?))+$");
    /** 주소 뒷부분(경로·쿼리)에 들어가면 안 되는 글자: 공백, 제어 문자, 따옴표, 꺾쇠, 역슬래시, 백틱 */
    private static final Pattern BAD_REST = Pattern.compile("[\\s\\p{Cntrl}\"'<>\\\\`{}|^]");
    /** 줄바꿈·탭을 뺀 제어 문자 */
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\n\t]]");

    private ProfileInput() {
    }

    /**
     * 소개글. 줄바꿈은 그대로 두되 \r\n 은 \n 으로, 빈 줄은 두 줄까지만, 앞뒤 공백은 지운다.
     * 길이는 글자 수(이모지도 1자)로 센다. 비어 있으면 "".
     */
    public static String intro(String raw) throws Rejected {
        if (raw == null) {
            return "";
        }
        String s = raw.replace("\r\n", "\n").replace('\r', '\n');
        s = CONTROL.matcher(s).replaceAll("");
        s = s.replaceAll("[ \t]+\n", "\n");      // 줄 끝 공백
        s = s.replaceAll("\n{3,}", "\n\n");     // 빈 줄은 하나까지
        s = s.strip();
        if (s.codePointCount(0, s.length()) > INTRO_MAX) {
            throw new Rejected("소개글은 " + INTRO_MAX + "자까지 쓸 수 있습니다.");
        }
        return s;
    }

    /**
     * 링크 (종류, 주소) 목록. 주소가 빈 줄은 건너뛴다. kinds 와 urls 는 같은 순서로 짝을 이룬다.
     */
    public static List<ServerLink> links(List<String> kinds, List<String> urls) throws Rejected {
        List<ServerLink> out = new ArrayList<>();
        int n = urls == null ? 0 : urls.size();
        for (int i = 0; i < n; i++) {
            String url = urls.get(i) == null ? "" : urls.get(i).strip();
            if (url.isEmpty()) {
                continue;
            }
            if (out.size() == LINK_MAX) {
                throw new Rejected("링크는 " + LINK_MAX + "개까지 넣을 수 있습니다.");
            }
            String key = kinds != null && i < kinds.size() ? kinds.get(i) : null;
            LinkKind kind = LinkKind.of(key).orElseThrow(() -> new Rejected("링크 종류를 골라 주세요."));
            out.add(new ServerLink(kind, url(url)));
        }
        return out;
    }

    /**
     * https 주소만. 사용자 정보(아이디@)는 받지 않고, 한글 도메인은 xn-- 형태로 바꾼다.
     * 경로의 한글 등은 퍼센트 인코딩해서 저장한다.
     */
    public static String url(String raw) throws Rejected {
        String s = raw == null ? "" : raw.strip();
        if (s.length() > URL_MAX) {
            throw new Rejected("링크 주소가 너무 깁니다. (" + URL_MAX + "자까지)");
        }
        if (!s.regionMatches(true, 0, "https://", 0, 8)) {
            throw new Rejected("링크는 https:// 로 시작하는 주소만 넣을 수 있습니다.");
        }
        String rest = s.substring(8);
        int cut = indexOfAny(rest, "/?#");
        String authority = cut < 0 ? rest : rest.substring(0, cut);
        String tail = cut < 0 ? "" : rest.substring(cut);
        if (authority.isEmpty() || authority.contains("@") || BAD_REST.matcher(tail).find()) {
            throw new Rejected(invalid());
        }
        String host = authority;
        String port = "";
        int colon = authority.lastIndexOf(':');
        if (colon >= 0) {
            host = authority.substring(0, colon);
            port = authority.substring(colon + 1);
            if (!port.matches("\\d{1,5}") || Integer.parseInt(port) < 1 || Integer.parseInt(port) > 65535) {
                throw new Rejected(invalid());
            }
            port = ":" + port;
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        try {
            host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            throw new Rejected(invalid());
        }
        // 마지막 부분(.com, .kr 등)은 글자가 있어야 한다 (IP 주소, localhost 는 받지 않음)
        if (!HOSTNAME.matcher(host).matches() || !host.substring(host.lastIndexOf('.') + 1).matches(".*[a-z].*")) {
            throw new Rejected(invalid());
        }
        try {
            String ascii = new URI("https://" + host + port + tail).toASCIIString();
            if (ascii.length() > URL_MAX) {
                throw new Rejected("링크 주소가 너무 깁니다. (" + URL_MAX + "자까지)");
            }
            return ascii;
        } catch (URISyntaxException e) {
            throw new Rejected(invalid());
        }
    }

    private static int indexOfAny(String s, String chars) {
        for (int i = 0; i < s.length(); i++) {
            if (chars.indexOf(s.charAt(i)) >= 0) {
                return i;
            }
        }
        return -1;
    }

    private static String invalid() {
        return "링크 주소 형식이 올바르지 않습니다. 예: https://discord.gg/초대코드";
    }
}
