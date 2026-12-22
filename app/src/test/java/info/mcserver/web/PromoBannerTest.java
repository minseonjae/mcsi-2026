package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Base64;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import info.mcserver.ping.MinecraftPinger;
import info.mcserver.web.PromoBanner.Style;

class PromoBannerTest {

    static final Instant T0 = Instant.parse("2026-12-08T03:00:00Z");

    // ---------------------------------------------------------------- 스타일

    @Test
    void freeServersAlwaysGetTheDefaultStyle() {
        assertThat(Style.of("dark", false)).isEqualTo(Style.DEFAULT);
        assertThat(Style.of("accent", false)).isEqualTo(Style.DEFAULT);
        assertThat(Style.of(null, false)).isEqualTo(Style.DEFAULT);
    }

    @Test
    void premiumServersPickAStyleAndUnknownFallsBackToDefault() {
        assertThat(Style.of("dark", true)).isEqualTo(Style.DARK);
        assertThat(Style.of(" Light ", true)).isEqualTo(Style.LIGHT);
        assertThat(Style.of("ACCENT", true)).isEqualTo(Style.ACCENT);
        assertThat(Style.of("rainbow", true)).isEqualTo(Style.DEFAULT);
        assertThat(Style.of("", true)).isEqualTo(Style.DEFAULT);
        assertThat(Style.of(null, true)).isEqualTo(Style.DEFAULT);
    }

    // ---------------------------------------------------------------- 그리기

    @Test
    void rendersA468By60PngForEveryKindOfServer() throws IOException {
        for (Style style : Style.values()) {
            for (ServerView s : new ServerView[] {
                    server("풀잎", true, true, 769, "Paper 1.21.4", false),
                    server("꺼진서버", true, false, 769, "Paper 1.21.4", false),
                    server("새서버", false, false, null, null, false),
                    server("프록시", true, true, 772, "Velocity 3.4", false),
                    server("이모지😀가 들어간 아주아주 긴 이름의 마인크래프트 서버입니다", true, true, -1, "점검", false)}) {
                BufferedImage img = read(PromoBanner.render(s, null, style));
                assertThat(img.getWidth()).isEqualTo(PromoBanner.WIDTH);
                assertThat(img.getHeight()).isEqualTo(PromoBanner.HEIGHT);
            }
        }
    }

    @Test
    void stylesLookDifferent() {
        ServerView s = server("풀잎", true, true, 769, "Paper", false);
        assertThat(PromoBanner.render(s, null, Style.DARK)).isNotEqualTo(PromoBanner.render(s, null, Style.DEFAULT));
        assertThat(PromoBanner.render(s, null, Style.ACCENT)).isNotEqualTo(PromoBanner.render(s, null, Style.LIGHT));
    }

    @Test
    void drawsTheServerIconWhenItHasOne() throws IOException {
        // 빨간 64x64 아이콘: 아이콘 자리 가운데가 빨간색
        BufferedImage red = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        var g = red.createGraphics();
        g.setColor(java.awt.Color.RED);
        g.fillRect(0, 0, 64, 64);
        g.dispose();
        ServerView s = server("풀잎", true, true, 769, "Paper", true);

        BufferedImage img = read(PromoBanner.render(s, dataUri(red), Style.DEFAULT));
        assertThat(img.getRGB(30, 30) & 0xffffff).isEqualTo(0xff0000);

        // 아이콘이 깨졌으면 첫 글자 칸 (빨간색 아님)
        BufferedImage broken = read(PromoBanner.render(s, MinecraftPinger.PNG_DATA_URI + "%%%", Style.DEFAULT));
        assertThat(broken.getRGB(30, 30) & 0xffffff).isNotEqualTo(0xff0000);
    }

    @Test
    void iconReaderRejectsOversizedAndBrokenIcons() throws IOException {
        assertThat(PromoBanner.icon(dataUri(new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)))).isNotNull();
        assertThat(PromoBanner.icon(dataUri(new BufferedImage(PromoBanner.MAX_ICON_SIDE + 1, 8,
                BufferedImage.TYPE_INT_ARGB)))).isNull();
        assertThat(PromoBanner.icon(MinecraftPinger.PNG_DATA_URI + "bm90IGEgcG5n")).isNull(); // "not a png"
        assertThat(PromoBanner.icon("data:image/jpeg;base64,AAAA")).isNull();
        assertThat(PromoBanner.icon(null)).isNull();
    }

    @Test
    void picksAFontThatCanDrawHangul() {
        assertThat(PromoBanner.family()).isNotBlank();
        // 한글 글꼴이 없는 곳에서는 Dialog (글자마다 대체 글꼴을 찾는다)
        assertThat(PromoBanner.font(java.awt.Font.BOLD, 16, "풀잎 😀").getSize()).isEqualTo(16);
    }

    // ---------------------------------------------------------------- 붙여넣기 코드

    @Test
    void freeServerGetsOnlyTheDefaultOptionAndPremiumGetsAll() {
        var free = PromoBanner.options(server("풀잎", true, true, 769, "Paper", false));
        assertThat(free).extracting(PromoBanner.Option::key).containsExactly("default");
        assertThat(free.get(0).image()).isEqualTo("/banner/%ED%92%80%EC%9E%8E.png");

        var premium = PromoBanner.options(premium(server("풀잎", true, true, 769, "Paper", false)));
        assertThat(premium).extracting(PromoBanner.Option::key).containsExactly("default", "dark", "light", "accent");
        assertThat(premium.get(1).image()).isEqualTo("/banner/%ED%92%80%EC%9E%8E.png?style=dark");
        assertThat(premium.get(1).snippets()).extracting(PromoBanner.Snippet::key)
                .containsExactly("html", "bbcode", "markdown");
    }

    @Test
    void snippetsLinkToTheServerPageWithAbsoluteUrls() {
        var snippets = PromoBanner.options(server("풀잎", true, true, 769, "Paper", false)).get(0).snippets();
        String page = "https://mc-server.info/server/%ED%92%80%EC%9E%8E";
        String src = "https://mc-server.info/banner/%ED%92%80%EC%9E%8E.png";
        assertThat(snippets.get(0).code()).isEqualTo(
                "<a href=\"" + page + "\"><img src=\"" + src + "\" width=\"468\" height=\"60\" alt=\"풀잎 서버 정보\"></a>");
        assertThat(snippets.get(1).code()).isEqualTo("[url=" + page + "][img]" + src + "[/img][/url]");
        assertThat(snippets.get(2).code()).isEqualTo("[![풀잎 서버 정보](" + src + ")](" + page + ")");
    }

    @Test
    void snippetsEscapeOddNames() {
        String html = PromoBanner.html("https://x/a?b=1&c=2", "https://x/i.png", "<b>\"서버\"");
        assertThat(html).contains("href=\"https://x/a?b=1&amp;c=2\"").contains("alt=\"&lt;b&gt;&quot;서버&quot;\"")
                .doesNotContain("<b>");
        assertThat(PromoBanner.markdown("https://x/s/a(b)", "https://x/b/a(b).png", "[a] 서버"))
                .isEqualTo("[![\\[a\\] 서버](https://x/b/a%28b%29.png)](https://x/s/a%28b%29)");
        // 이름의 공백·슬래시·물음표는 주소 한 칸 안에 들어가게 인코딩
        assertThat(PromoBanner.imagePath("a b/c?", Style.DEFAULT)).isEqualTo("/banner/a%20b%2Fc%3F.png");
    }

    // ---------------------------------------------------------------- helpers

    private static BufferedImage read(byte[] png) throws IOException {
        assertThat(png).startsWith(0x89, 'P', 'N', 'G');
        return ImageIO.read(new ByteArrayInputStream(png));
    }

    private static String dataUri(BufferedImage img) throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return MinecraftPinger.PNG_DATA_URI + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private static ServerView server(String name, boolean checked, boolean online, Integer protocol, String version,
                                     boolean favicon) {
        return new ServerView(1, name, "play.example.kr", 25566, false,
                checked, online, online ? 1234 : null, online ? 2000 : null, online ? 30 : null,
                version, protocol, "", favicon, false,
                checked ? T0 : null, online ? T0 : null, null, null, null,
                null, null, 0, false, null);
    }

    private static ServerView premium(ServerView s) {
        return new ServerView(s.id(), s.name(), s.host(), s.port(), s.banned(), s.checked(), s.online(), s.players(),
                s.maxPlayers(), s.pingMs(), s.version(), s.protocol(), s.motdHtml(), s.hasFavicon(), s.srvUsed(),
                s.lastCheckedAt(), s.lastOnlineAt(), s.allTimePeak(), s.todayPeak(), s.yesterdayPeak(), s.uptime(),
                s.peakChange(), s.share(), true, Instant.parse("2099-01-01T00:00:00Z"));
    }
}
