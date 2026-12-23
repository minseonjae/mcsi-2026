package info.mcserver.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 우리 쪽 인터넷 확인. 밖의 사이트 대신 이 컴퓨터의 열린 포트와 닫힌 포트로 본다 */
class InternetCheckTest {

    private ServerSocket open;
    private String up;
    private String down;

    @BeforeEach
    void setUp() throws IOException {
        open = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        up = "127.0.0.1:" + open.getLocalPort();
        try (var closed = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            down = "127.0.0.1:" + closed.getLocalPort();
        }
    }

    @AfterEach
    void tearDown() throws IOException {
        open.close();
    }

    @Test
    void worksWhenMoreThanHalfOfTheSitesAnswer() {
        assertThat(works(up, up, up)).isTrue();
        assertThat(works(up, up, down)).isTrue();    // 한 곳이 멈춰도 우리 쪽은 정상
        assertThat(works(up, down, down)).isFalse();
        assertThat(works(down, down, down)).isFalse();
        assertThat(works(up, down)).isFalse();       // 딱 절반은 정상으로 보지 않는다
        assertThat(works(up)).isTrue();
    }

    /** 이름을 못 찾으면(DNS 가 안 되면) 접속할 수 없는 것으로 본다. .invalid 는 절대 없는 이름이다 (RFC 6761) */
    @Test
    void namesThatCannotBeLookedUpCountAsUnreachable() {
        assertThat(works("a.invalid:443", "b.invalid:443", up)).isFalse();
    }

    @Test
    void noSitesMeansNoCheck() {
        assertThat(works()).isTrue();
    }

    private static boolean works(String... sites) {
        return new InternetCheck(List.of(sites), Duration.ofSeconds(1)).works();
    }
}
