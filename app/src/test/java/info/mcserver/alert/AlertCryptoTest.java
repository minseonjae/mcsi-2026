package info.mcserver.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

/** 웹후크 주소 암호화 (AES-256-GCM) */
class AlertCryptoTest {

    static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    static final String OTHER_KEY = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    @Test
    void roundTripsAndHidesThePlainText() {
        var crypto = new AlertCrypto(KEY);
        assertThat(crypto.configured()).isTrue();
        byte[] sealed = crypto.encrypt(7, DiscordWebhookTest.URL);
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain(DiscordWebhookTest.TOKEN)
                .doesNotContain("discord");
        assertThat(crypto.decrypt(7, sealed)).contains(DiscordWebhookTest.URL);
        // 같은 값도 매번 다르게 (nonce)
        assertThat(crypto.encrypt(7, DiscordWebhookTest.URL)).isNotEqualTo(sealed);
    }

    @Test
    void failsQuietlyForAnotherServerAnotherKeyOrBrokenValue() {
        var crypto = new AlertCrypto(KEY);
        byte[] sealed = crypto.encrypt(7, DiscordWebhookTest.URL);
        assertThat(crypto.decrypt(8, sealed)).isEmpty(); // 다른 서버 줄로 옮겨 붙임
        assertThat(new AlertCrypto(OTHER_KEY).decrypt(7, sealed)).isEmpty(); // 키가 바뀜
        sealed[sealed.length - 1] ^= 1;
        assertThat(crypto.decrypt(7, sealed)).isEmpty();
        assertThat(crypto.decrypt(7, new byte[5])).isEmpty();
        assertThat(crypto.decrypt(7, null)).isEmpty();
    }

    @Test
    void emptyKeyTurnsTheFeatureOff() {
        assertThat(new AlertCrypto((String) null).configured()).isFalse();
        assertThat(new AlertCrypto("  ").configured()).isFalse();
        assertThatThrownBy(() -> new AlertCrypto("").encrypt(1, "x")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void malformedKeyStopsStartup() {
        assertThatThrownBy(() -> new AlertCrypto("not base64!!")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MCSI_ALERT_KEY");
        assertThatThrownBy(() -> new AlertCrypto(Base64.getEncoder().encodeToString(new byte[16])))
                .isInstanceOf(IllegalStateException.class);
    }
}
