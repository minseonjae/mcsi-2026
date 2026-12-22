package info.mcserver.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import info.mcserver.owner.Rejected;

/** 웹후크 주소 검사: 디스코드 웹후크 모양만 받는다 (다른 곳으로 요청을 보낼 수 없게) */
class DiscordWebhookTest {

    static final String ID = "123456789012345678";
    static final String TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz_0123456789-abcdefghijklmnopqrstuvwxyzWXYZ";
    static final String URL = "https://discord.com/api/webhooks/" + ID + "/" + TOKEN;

    @Test
    void acceptsDiscordWebhookAndKeepsOnlyCanonicalForm() throws Rejected {
        var hook = DiscordWebhook.parse("  " + URL + "\n");
        assertThat(hook.id()).isEqualTo(ID);
        assertThat(hook.token()).isEqualTo(TOKEN);
        assertThat(hook.url()).isEqualTo(URL);
        assertThat(hook.hint()).isEqualTo("WXYZ");

        // 옛 주소도 같은 곳이라 받되, discord.com 으로 바꿔 저장한다
        assertThat(DiscordWebhook.parse("https://discordapp.com/api/webhooks/" + ID + "/" + TOKEN).url())
                .isEqualTo(URL);
    }

    @Test
    void toStringHidesTheToken() throws Rejected {
        assertThat(DiscordWebhook.parse(URL).toString()).doesNotContain(TOKEN).contains("WXYZ");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "http://discord.com/api/webhooks/" + ID + "/" + TOKEN,               // https 만
            "https://discord.com.evil.kr/api/webhooks/" + ID + "/" + TOKEN,      // 비슷한 도메인
            "https://evil.kr/api/webhooks/" + ID + "/" + TOKEN,
            "https://discord.com@127.0.0.1/api/webhooks/" + ID + "/" + TOKEN,    // 로그인 부분으로 속이기
            "https://user@discord.com/api/webhooks/" + ID + "/" + TOKEN,
            "https://discord.com:8443/api/webhooks/" + ID + "/" + TOKEN,         // 다른 포트
            "https://ptb.discord.com/api/webhooks/" + ID + "/" + TOKEN,          // 하위 도메인
            "https://DISCORD.COM/api/webhooks/" + ID + "/" + TOKEN,
            "https://discord.com/api/webhooks/" + ID + "/" + TOKEN + "/slack",   // 다른 경로
            "https://discord.com/api/webhooks/" + ID + "/" + TOKEN + "?wait=true",
            "https://discord.com/api/webhooks/" + ID + "/" + TOKEN + "#x",
            "https://discord.com/api/v10/webhooks/" + ID + "/" + TOKEN,
            "https://discord.com/api/webhooks/abc/" + TOKEN,                     // id 는 숫자
            "https://discord.com/api/webhooks/" + ID + "/short",                 // 토큰이 너무 짧음
            "https://discord.com/api/webhooks/" + ID + "/" + TOKEN + "%2F..",
            "https://discord.com/api/webhooks/" + ID + "/" + TOKEN + " https://evil.kr",
            "https://127.0.0.1/api/webhooks/" + ID + "/" + TOKEN,
    })
    void rejectsEverythingElse(String raw) {
        assertThatThrownBy(() -> DiscordWebhook.parse(raw)).isInstanceOf(Rejected.class);
    }

    @Test
    void rejectsNullAndVeryLongInput() {
        assertThatThrownBy(() -> DiscordWebhook.parse(null)).isInstanceOf(Rejected.class);
        assertThatThrownBy(() -> DiscordWebhook.parse(URL + "x".repeat(10_000))).isInstanceOf(Rejected.class);
    }
}
