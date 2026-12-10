package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.Normalizer;

import org.junit.jupiter.api.Test;

class ServerViewTest {

    @Test
    void displayNameAddsServerOnlyWhenMissing() {
        assertThat(ServerView.displayName("풀잎")).isEqualTo("풀잎 서버");
        assertThat(ServerView.displayName("사월서버")).isEqualTo("사월서버");
        assertThat(ServerView.displayName("LeafServer")).isEqualTo("LeafServer 서버");
    }

    @Test
    void displayNameIsNfc() {
        String nfd = Normalizer.normalize("블러디서버", Normalizer.Form.NFD);
        assertThat(ServerView.displayName(nfd)).isEqualTo("블러디서버");
    }

    @Test
    void displayAddressHidesDefaultPort() {
        assertThat(ServerView.displayAddress("play.example.kr", 25565)).isEqualTo("play.example.kr");
        assertThat(ServerView.displayAddress("play.example.kr", 25566)).isEqualTo("play.example.kr:25566");
    }
}
