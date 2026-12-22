package info.mcserver.owner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class ProfileInputTest {

    @Test
    void introKeepsLinesButTidiesThem() throws Rejected {
        assertThat(ProfileInput.intro(null)).isEmpty();
        assertThat(ProfileInput.intro("  \r\n ")).isEmpty();
        assertThat(ProfileInput.intro("  첫 줄  \r\n둘째 줄\r셋째\n\n\n\n\n넷째\u0000\u0007\t탭 "))
                .isEqualTo("첫 줄\n둘째 줄\n셋째\n\n넷째\t탭");
        // 꺾쇠 등은 그대로 저장하고 화면에서 이스케이프한다
        assertThat(ProfileInput.intro("<b>굵게</b>")).isEqualTo("<b>굵게</b>");
    }

    @Test
    void introLengthCountsCharactersNotUtf16Units() throws Rejected {
        assertThat(ProfileInput.intro("가".repeat(1000))).hasSize(1000);
        assertThat(ProfileInput.intro("😀".repeat(1000))).hasSize(2000); // 이모지도 1자로 센다
        assertThatThrownBy(() -> ProfileInput.intro("가".repeat(1001)))
                .isInstanceOf(Rejected.class).hasMessageContaining("1000자");
    }

    @Test
    void acceptsAnyHttpsAddress() throws Rejected {
        assertThat(ProfileInput.url("https://discord.gg/abcd")).isEqualTo("https://discord.gg/abcd");
        assertThat(ProfileInput.url(" https://discord.com/invite/abcd ")).isEqualTo("https://discord.com/invite/abcd");
        assertThat(ProfileInput.url("https://cafe.naver.com/mcserver?iframe_url=/x#top"))
                .isEqualTo("https://cafe.naver.com/mcserver?iframe_url=/x#top");
        assertThat(ProfileInput.url("HTTPS://Example.COM:8443")).isEqualTo("https://example.com:8443");
        assertThat(ProfileInput.url("https://example.com.")).isEqualTo("https://example.com");
        // 한글 도메인은 xn--, 한글 경로는 퍼센트 인코딩
        assertThat(ProfileInput.url("https://서버정보.한국/서버")).isEqualTo("https://xn--hk3b2h33ib2i.xn--3e0b707e/%EC%84%9C%EB%B2%84");
    }

    @Test
    void rejectsOtherSchemesAndOddAddresses() {
        for (String bad : List.of("http://example.com", "javascript:alert(1)", "//example.com", "example.com",
                "https://", "https://user:pw@example.com", "https://example.com@evil.com",
                "https://127.0.0.1", "https://localhost", "https://exa mple.com", "https://example.com/a b",
                "https://example.com/\"onmouseover=\"x", "https://example.com/<script>", "https://example.com:0",
                "https://example.com:99999", "https://example.com/%zz", "data:text/html,x",
                "https://" + "a".repeat(500) + ".com")) {
            assertThatThrownBy(() -> ProfileInput.url(bad)).as(bad).isInstanceOf(Rejected.class);
        }
    }

    @Test
    void linksSkipEmptyRowsAndNeedAKnownKind() throws Rejected {
        var links = ProfileInput.links(List.of("discord", "home", "cafe"),
                Arrays.asList("https://discord.gg/x", "  ", "https://cafe.naver.com/y"));
        assertThat(links).containsExactly(new ServerLink(LinkKind.DISCORD, "https://discord.gg/x"),
                new ServerLink(LinkKind.CAFE, "https://cafe.naver.com/y"));
        assertThat(links.get(1).host()).isEqualTo("cafe.naver.com");
        assertThat(ProfileInput.links(null, null)).isEmpty();
        assertThat(new ServerLink(LinkKind.HOME, "https://xn--hk3b2h33ib2i.xn--3e0b707e/").host()).isEqualTo("서버정보.한국");

        assertThatThrownBy(() -> ProfileInput.links(List.of("youtube"), List.of("https://youtube.com")))
                .isInstanceOf(Rejected.class).hasMessageContaining("종류");
        assertThatThrownBy(() -> ProfileInput.links(List.of(), List.of("https://youtube.com")))
                .isInstanceOf(Rejected.class);
        assertThatThrownBy(() -> ProfileInput.links(List.of("other", "other", "other", "other"),
                List.of("https://a.com", "https://b.com", "https://c.com", "https://d.com")))
                .isInstanceOf(Rejected.class).hasMessageContaining("3개");
        assertThatThrownBy(() -> ProfileInput.links(List.of("home"), List.of("http://a.com")))
                .isInstanceOf(Rejected.class).hasMessageContaining("https://");
    }
}
