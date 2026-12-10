package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.Normalizer;

import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriUtils;

class LayoutModelTest {

    @Test
    void canonicalPathIsNfcEncodedWithoutQuery() {
        String nfd = Normalizer.normalize("블러디", Normalizer.Form.NFD);
        String nfdUri = "/server/" + UriUtils.encodePath(nfd, "UTF-8");
        String expected = "/server/" + UriUtils.encodePath("블러디", "UTF-8");

        assertThat(LayoutModel.canonicalPath(nfdUri, null)).isEqualTo(expected);
        assertThat(LayoutModel.canonicalPath(expected, null)).isEqualTo(expected);
        assertThat(LayoutModel.canonicalPath("/", null)).isEqualTo("/");
        assertThat(LayoutModel.canonicalPath("/search;jsessionid=abc", null)).isEqualTo("/search");
    }

    @Test
    void pageIsKeptOnlyWhenAboveOne() {
        assertThat(LayoutModel.canonicalPath("/rank/players", "2")).isEqualTo("/rank/players?page=2");
        assertThat(LayoutModel.canonicalPath("/rank/players", "1")).isEqualTo("/rank/players");
        assertThat(LayoutModel.canonicalPath("/rank/players", "abc")).isEqualTo("/rank/players");
        assertThat(LayoutModel.canonicalPath("/rank/players", "-3")).isEqualTo("/rank/players");
    }

    @Test
    void sectionHighlightsMenu() {
        assertThat(LayoutModel.section("/server/x")).isEqualTo("home");
        assertThat(LayoutModel.section("/rank/peak/all")).isEqualTo("rank");
        assertThat(LayoutModel.section("/error")).isEmpty();
    }
}
