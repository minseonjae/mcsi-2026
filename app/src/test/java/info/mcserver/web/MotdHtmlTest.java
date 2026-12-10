package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MotdHtmlTest {

    @Test
    void plainTextHasNoTags() {
        assertThat(MotdHtml.render("hello")).isEqualTo("hello");
        assertThat(MotdHtml.render(null)).isEmpty();
    }

    @Test
    void colorAndFormatting() {
        assertThat(MotdHtml.render("§a§l풀잎§r 서버"))
                .isEqualTo("<span class=\"mc-l\" style=\"color:#55ff55\">풀잎</span> 서버");
    }

    @Test
    void colorCodeResetsFormatting() {
        assertThat(MotdHtml.render("§lA§cB"))
                .isEqualTo("<span class=\"mc-l\">A</span><span style=\"color:#ff5555\">B</span>");
    }

    @Test
    void hexColor() {
        assertThat(MotdHtml.render("§x§f§f§0§0§a§aX")).isEqualTo("<span style=\"color:#ff00aa\">X</span>");
    }

    @Test
    void brokenHexIsKeptAsText() {
        assertThat(MotdHtml.render("§x§zZ")).isEqualTo("§x§zZ");
    }

    @Test
    void nonAsciiHexDigitsAreNotUsedAsColor() {
        // 전각 숫자(１２３４５６)는 Character.digit 으로는 16진수로 통과하지만 style 에 들어가면 안 된다
        String html = MotdHtml.render("§x§１§２§３§４§５§６X");
        assertThat(html).doesNotContain("style=").doesNotContain("color:");
        assertThat(MotdHtml.render("§x§Ａ§Ｂ§Ｃ§Ｄ§Ｅ§ＦX")).doesNotContain("style=");
    }

    @Test
    void htmlIsEscaped() {
        String html = MotdHtml.render("§c<script>alert('x')</script>\"&");
        assertThat(html).doesNotContain("<script").contains("&lt;script&gt;").contains("&quot;&amp;");
    }

    @Test
    void newlineBecomesBr() {
        assertThat(MotdHtml.render("a\nb")).isEqualTo("a<br>b");
    }

    @Test
    void trailingSectionSignIsText() {
        assertThat(MotdHtml.render("a§")).isEqualTo("a§");
    }
}
