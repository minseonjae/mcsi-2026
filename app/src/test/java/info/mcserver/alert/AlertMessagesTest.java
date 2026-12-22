package info.mcserver.alert;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import info.mcserver.alert.AlertMessages.Target;

/** 디스코드로 보내는 글 */
class AlertMessagesTest {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final Instant AT = Instant.parse("2026-12-11T06:04:30Z"); // 서울 15:04

    @Test
    void downMessageHasNameAddressSeoulTimeAndLink() {
        String text = AlertMessages.down(new Target(1, "풀잎", "play.leaf.kr", 25565), AT, SEOUL);
        assertThat(text).startsWith("🔴 서버가 응답하지 않습니다\n")
                .contains("**풀잎** (play.leaf.kr)")
                .contains("2026-12-11 15:04 (서울)부터")
                .contains("<https://mc-server.info/server/%ED%92%80%EC%9E%8E>");
    }

    @Test
    void upMessageShowsDowntime() {
        var t = new Target(1, "leaf", "1.2.3.4", 25570);
        assertThat(AlertMessages.up(t, Duration.ofMinutes(3), AT, SEOUL))
                .startsWith("🟢 다시 연결됨 (중단 3분)\n")
                .contains("**leaf** (1.2.3.4:25570)")
                .contains("2026-12-11 15:04 (서울)");
        assertThat(AlertMessages.up(t, Duration.ofMinutes(65), AT, SEOUL)).startsWith("🟢 다시 연결됨 (중단 1시간 5분)");
        assertThat(AlertMessages.up(t, Duration.ofDays(2).plusHours(3), AT, SEOUL)).startsWith("🟢 다시 연결됨 (중단 2일 3시간)");
    }

    @Test
    void testMessageExplainsWhatComes() {
        assertThat(AlertMessages.test(new Target(1, "leaf", "a.kr", 25565), AT, SEOUL))
                .startsWith("🔔 MCSI 알림 테스트\n").contains("다시 연결되면");
    }

    @Test
    void namesCannotMentionOrFormat() {
        String text = AlertMessages.down(new Target(1, "@everyone_**굵게**", "a.kr", 25565), AT, SEOUL);
        assertThat(text).doesNotContain("@everyone").contains("@​everyone")
                .contains("\\_\\*\\*굵게\\*\\*");
        assertThat(AlertMessages.escape("[링크](https://evil.kr)\n둘째 줄")).isEqualTo("\\[링크\\](https://evil.kr) 둘째 줄");
    }
}
