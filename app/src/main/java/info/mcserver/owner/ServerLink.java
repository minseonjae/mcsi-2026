package info.mcserver.owner;

import java.net.IDN;
import java.net.URI;

/** 서버 소개 링크. url 은 ProfileInput.url 로 검사한 https 주소 */
public record ServerLink(LinkKind kind, String url) {

    /** 화면에 이름표와 함께 보여 줄 도메인 (어디로 가는 링크인지 알 수 있게) */
    public String host() {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : IDN.toUnicode(host); // xn--... 는 한글 도메인으로
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
