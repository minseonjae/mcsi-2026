package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TrailingSlashFilterTest {

    @Test
    void stripsTrailingSlashOnNewPaths() {
        assertThat(TrailingSlashFilter.target("GET", "/rank/")).isEqualTo("/rank");
        assertThat(TrailingSlashFilter.target("HEAD", "/server/EG//")).isEqualTo("/server/EG");
        assertThat(TrailingSlashFilter.target("GET", "/server/%EB%B8%94/")).isEqualTo("/server/%EB%B8%94");
    }

    @Test
    void leavesOtherRequestsAlone() {
        assertThat(TrailingSlashFilter.target("GET", "/")).isNull();
        assertThat(TrailingSlashFilter.target("GET", "/rank")).isNull();
        assertThat(TrailingSlashFilter.target("POST", "/add/")).isNull();
        // 옛 주소는 옛 주소 컨트롤러가 한 번에 옮긴다
        assertThat(TrailingSlashFilter.target("GET", "/Server/Top/Players/")).isNull();
        // 다른 사이트로 보내는 주소(//evil.example)가 만들어지면 안 된다
        assertThat(TrailingSlashFilter.target("GET", "//evil.example/")).isNull();
        assertThat(TrailingSlashFilter.target("GET", "/\\evil.example/")).isNull();
    }
}
