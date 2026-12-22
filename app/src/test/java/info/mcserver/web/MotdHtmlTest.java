package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MotdHtmlTest {

    /** 줄을 담는 바깥 span 을 뗀 안쪽 HTML */
    private static String inner(String motd) {
        String html = MotdHtml.render(motd);
        assertThat(html).startsWith("<span class=\"motd-text").endsWith("</span>");
        return html.substring(html.indexOf('>') + 1, html.length() - "</span>".length());
    }

    /** 화면에 나오는 줄들 (태그를 뗀 글자) */
    private static String[] lines(String motd) {
        return inner(motd).replaceAll("<span[^>]*>|</span>", "").split("<br>", -1);
    }

    @Test
    void plainTextHasNoInnerTags() {
        assertThat(MotdHtml.render("hello")).isEqualTo("<span class=\"motd-text\">hello</span>");
        assertThat(MotdHtml.render(null)).isEmpty();
        assertThat(MotdHtml.render("")).isEmpty();
    }

    @Test
    void onlyCodesOrNewlinesIsEmpty() {
        // 빈 상자를 그리지 않게 (.motd:empty 로 숨김)
        assertThat(MotdHtml.render("§a§l")).isEmpty();
        assertThat(MotdHtml.render("\n")).isEmpty();
    }

    @Test
    void colorAndFormatting() {
        assertThat(inner("§a§l풀잎§r 서버"))
                .isEqualTo("<span class=\"mc-l\" style=\"color:#55ff55\"><span class=\"mc-w\">풀잎</span></span> "
                        + "<span class=\"mc-w\">서버</span>");
    }

    @Test
    void wideLettersAreMarkedSoTheyDrawAtThreeQuarterSize() {
        // 한글·한자·전각은 .mc-w (75%) 로 감싼다. 공백과 영문은 감싸지 않는다 (공백 4칸, 영문 6칸 그대로)
        assertThat(inner("11월 이벤트 GO")).isEqualTo(
                "11<span class=\"mc-w\">월</span> <span class=\"mc-w\">이벤트</span> GO");
        assertThat(inner("漢字ＡＢ")).isEqualTo("<span class=\"mc-w\">漢字ＡＢ</span>");
        assertThat(inner("é·\uD83D\uDE00")).doesNotContain("mc-w"); // 라틴 확장·이모지는 넓은 글자가 아니다
        // 이스케이프는 그대로
        assertThat(MotdHtml.markWide("<가&>")).isEqualTo("&lt;<span class=\"mc-w\">가</span>&amp;&gt;");
    }

    @Test
    void colorCodeResetsFormatting() {
        assertThat(inner("§lA§cB"))
                .isEqualTo("<span class=\"mc-l\">A</span><span style=\"color:#ff5555\">B</span>");
    }

    @Test
    void hexColor() {
        assertThat(inner("§x§f§f§0§0§a§aX")).isEqualTo("<span style=\"color:#ff00aa\">X</span>");
    }

    @Test
    void brokenHexIsKeptAsText() {
        assertThat(inner("§x§zZ")).isEqualTo("§x§zZ");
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
        assertThat(inner("a\nb")).isEqualTo("a<br>b");
    }

    @Test
    void trailingSectionSignIsText() {
        assertThat(inner("a§")).isEqualTo("a§");
    }

    @Test
    void sameStyleRunsAreMerged() {
        assertThat(inner("§aA§aB")).isEqualTo("<span style=\"color:#55ff55\">AB</span>");
    }

    @Test
    void leadingSpacesAreKept() {
        // 서버는 공백으로 가운데를 맞춘다: 줄 앞 공백을 지우지 않는다
        assertThat(lines("     §6가운데\n   둘째 줄")).containsExactly("     가운데", "   둘째 줄");
    }

    @Test
    void onlyTwoLinesLikeTheGame() {
        assertThat(lines("하나\n둘\n셋")).containsExactly("하나", "둘");
        assertThat(MotdHtml.render("하나\n둘\n셋")).doesNotContain("셋");
    }

    @Test
    void shortLineIsNotWrapped() {
        // 게임에서 한 줄에 들어가는 길이(영문 45자)는 화면이 좁아도 한 줄 그대로
        String line = "Welcome to our Minecraft survival server!!!!!";
        assertThat(line).hasSize(45);
        assertThat(lines(line)).containsExactly(line);
    }

    @Test
    void longAsciiWrapsAtLastSpaceWithinGameWidth() {
        // 영문 대부분 6칸, 공백 4칸: 271칸을 넘는 단어에서 그 앞 공백으로 나누고 공백 하나는 버린다
        String motd = "aaaaaaaaaa aaaaaaaaaa aaaaaaaaaa aaaaaaaaaa bbbbbbbbbb";
        // 40 x 6 + 3 x 4 = 252 칸, 다음 공백 4칸 = 256, b 2개(268칸)까지 들어가고 3번째 b 에서 넘침
        assertThat(lines(motd)).containsExactly("aaaaaaaaaa aaaaaaaaaa aaaaaaaaaa aaaaaaaaaa", "bbbbbbbbbb");
    }

    @Test
    void narrowLettersFitMoreLikeTheGame() {
        // i, l 은 좁아서 고정폭으로 세면 넘을 길이도 게임에서는 한 줄
        String motd = "illillillillillillillillillillillillillillillillillillillillillill"; // 66자, 66 x 8/3 = 176칸
        assertThat(lines(motd)).containsExactly(motd);
    }

    @Test
    void longWordWithoutSpaceBreaksMidWord() {
        String motd = "a".repeat(50); // 45 x 6 = 270 칸까지 한 줄
        assertThat(lines(motd)).containsExactly("a".repeat(45), "a".repeat(5));
    }

    @Test
    void hangulIsWiderThanAscii() {
        // 한글은 9칸: 271 / 9 = 30 글자까지 한 줄
        String motd = "가".repeat(31);
        assertThat(lines(motd)).containsExactly("가".repeat(30), "가");
    }

    @Test
    void boldIsOnePixelWider() {
        // 굵은 글자는 7칸: 271 / 7 = 38 글자까지
        assertThat(lines("§l" + "a".repeat(40))).containsExactly("a".repeat(38), "aa");
    }

    @Test
    void overflowingSpaceIsDropped() {
        String motd = "a".repeat(45) + " b";
        assertThat(lines(motd)).containsExactly("a".repeat(45), "b");
    }

    @Test
    void styleSurvivesWrap() {
        String motd = "§c" + "a".repeat(45) + "b";
        assertThat(inner(motd)).isEqualTo("<span style=\"color:#ff5555\">" + "a".repeat(45)
                + "</span><br><span style=\"color:#ff5555\">b</span>");
    }

    @Test
    void wideScreenLinesGetSmallerFontClass() {
        // 게임 너비 안이어도 고정폭 글꼴로는 넓은 줄 (좁은 글자가 많은 영문)
        assertThat(MotdHtml.render("Welcome to the official Minecraft survival server list"))
                .startsWith("<span class=\"motd-text motd-fit-2\">");
        assertThat(MotdHtml.render("가".repeat(30))).startsWith("<span class=\"motd-text\">");
        assertThat(MotdHtml.fitClass(271)).isEmpty();
        assertThat(MotdHtml.fitClass(272)).isEqualTo(" motd-fit-1");
        assertThat(MotdHtml.fitClass(10_000)).isEqualTo(" motd-fit-4");
    }

    @Test
    void surrogatePairsStayWhole() {
        String html = MotdHtml.render("\uD83D\uDE00".repeat(60)); // 이모지 60개: 줄을 나눠도 반쪽 글자가 생기지 않는다
        assertThat(html).doesNotContain("\uFFFD");
        for (String line : lines("\uD83D\uDE00".repeat(60))) {
            assertThat(line.length() % 2).isZero();
        }
    }
}
