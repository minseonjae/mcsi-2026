package info.mcserver.web;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriUtils;

import info.mcserver.ping.MinecraftPinger;

/**
 * 홍보 배너 (/banner/{이름}.png). 다른 사이트·카페 글에 붙이는 468x60 PNG 로, 아이콘·이름·주소·상태·접속자·버전을 그린다.
 * 무료 서버는 기본 스타일만, 유료 서버는 스타일을 고를 수 있다.
 *
 * <p>글꼴: 도커 이미지에는 나눔고딕코딩(fonts-nanum-coding)을 설치한다. 없으면 한글을 그릴 수 있는 다른 글꼴,
 * 그것도 없으면 자바 기본 글꼴(Dialog)을 쓴다. 웹 화면의 woff2 글꼴은 자바가 읽지 못해서 따로 둔다.
 */
public final class PromoBanner {

    public static final int WIDTH = 468;
    public static final int HEIGHT = 60;
    static final String FONT_NAME = "NanumGothicCoding";
    /** 나눔고딕코딩이 없을 때 차례로 찾아보는 한글 글꼴 */
    private static final List<String> FALLBACK_FONTS = List.of(
            "NanumGothic", "Noto Sans CJK KR", "Noto Sans KR", "Apple SD Gothic Neo", "Malgun Gothic", "UnDotum");
    private static final String HANGUL_SAMPLE = "가나다한글서버";
    /** 서버 아이콘은 64x64. 이보다 크다고 적힌 파일은 풀지 않는다 (압축 폭탄 방지) */
    static final int MAX_ICON_SIDE = 256;
    private static final int ICON = 48;
    private static final int PAD = 6;
    private static final int RIGHT_MAX = 170;

    private static volatile String family;

    private PromoBanner() {
    }

    /** 배너 스타일. 무료 서버는 항상 DEFAULT */
    public enum Style {
        DEFAULT("default", "기본",
                new Palette(c(0xffffff), c(0xffffff), c(0xe7eaef), c(0x111827), c(0x111827), c(0x5b6270),
                        c(0xf0f3f7), c(0x1f9d55), c(0xd9480f))),
        DARK("dark", "어둡게",
                new Palette(c(0x111827), c(0x111827), c(0x2a3442), c(0xf9fafb), c(0xf9fafb), c(0xa3acb9),
                        c(0x1f2937), c(0x34d399), c(0xf87171))),
        LIGHT("light", "밝게",
                new Palette(c(0xeef5fd), c(0xeef5fd), c(0xcfe0f5), c(0x111827), c(0x1f6fcc), c(0x4b5563),
                        c(0xdbe8f8), c(0x1f9d55), c(0xd9480f))),
        ACCENT("accent", "강조",
                new Palette(c(0x257de0), c(0x1a5fb0), null, c(0xffffff), c(0xffffff), c(0xdbeafe),
                        new Color(255, 255, 255, 46), c(0x86efac), c(0xfecaca)));

        final String key;
        final String label;
        final Palette palette;

        Style(String key, String label, Palette palette) {
            this.key = key;
            this.label = label;
            this.palette = palette;
        }

        public String key() {
            return key;
        }

        public String label() {
            return label;
        }

        /** 요청한 스타일. 무료 서버이거나 모르는 값이면 기본 */
        public static Style of(String requested, boolean premium) {
            if (!premium || requested == null) {
                return DEFAULT;
            }
            for (Style s : values()) {
                if (s.key.equals(requested.strip().toLowerCase(Locale.ROOT))) {
                    return s;
                }
            }
            return DEFAULT;
        }
    }

    /**
     * @param bg      바탕 (위쪽), bg2 아래쪽 (같으면 단색)
     * @param border  테두리, 없으면 null
     * @param name    서버 이름 색
     */
    record Palette(Color bg, Color bg2, Color border, Color text, Color name, Color muted, Color soft,
                   Color ok, Color bad) {
    }

    private static Color c(int rgb) {
        return new Color(rgb);
    }

    // ---------------------------------------------------------------- 화면용 (붙여넣기 코드)

    /** 서버 화면의 "홍보 배너" 칸. 무료 서버는 기본 스타일 하나, 유료 서버는 모든 스타일 */
    public static List<Option> options(ServerView server) {
        List<Option> out = new ArrayList<>();
        for (Style style : server.premium() ? List.of(Style.values()) : List.of(Style.DEFAULT)) {
            String image = imagePath(server.name(), style);
            String alt = server.displayName() + " 정보";
            String page = SitemapController.SITE + PageController.serverPath(server.name());
            String src = SitemapController.SITE + image;
            out.add(new Option(style.key, style.label, image, List.of(
                    new Snippet("html", "HTML", html(page, src, alt)),
                    new Snippet("bbcode", "BBCode", bbcode(page, src)),
                    new Snippet("markdown", "Markdown", markdown(page, src, alt)))));
        }
        return List.copyOf(out);
    }

    /** 배너 주소 (사이트 안 경로). 이름은 조합형으로 인코딩, 기본 스타일은 ?style 을 붙이지 않는다 */
    public static String imagePath(String name, Style style) {
        String path = "/banner/" + UriUtils.encodePathSegment(Normalizer.normalize(name, Normalizer.Form.NFC),
                StandardCharsets.UTF_8) + ".png";
        return style == Style.DEFAULT ? path : path + "?style=" + style.key;
    }

    static String html(String page, String src, String alt) {
        return "<a href=\"" + HtmlUtils.htmlEscape(page) + "\"><img src=\"" + HtmlUtils.htmlEscape(src)
                + "\" width=\"" + WIDTH + "\" height=\"" + HEIGHT + "\" alt=\"" + HtmlUtils.htmlEscape(alt) + "\"></a>";
    }

    static String bbcode(String page, String src) {
        return "[url=" + page + "][img]" + src + "[/img][/url]";
    }

    /** 괄호는 주소 끝으로 읽히지 않게 인코딩하고, 대체 글의 [ ] 는 백슬래시로 */
    static String markdown(String page, String src, String alt) {
        String text = alt.replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]");
        return "[![" + text + "](" + parens(src) + ")](" + parens(page) + ")";
    }

    private static String parens(String url) {
        return url.replace("(", "%28").replace(")", "%29");
    }

    /**
     * @param key   스타일 키 (화면의 기간 버튼과 같은 방식으로 고른다)
     * @param image 배너 주소 (사이트 안 경로)
     */
    public record Option(String key, String label, String image, List<Snippet> snippets) {
    }

    public record Snippet(String key, String label, String code) {
    }

    // ---------------------------------------------------------------- 그리기

    /** 배너 PNG. favicon 은 DB 에 저장된 data URI (없거나 읽지 못하면 이름 첫 글자로 대신) */
    public static byte[] render(ServerView s, String favicon, Style style) {
        Palette p = style.palette;
        BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            var box = new RoundRectangle2D.Float(0, 0, WIDTH, HEIGHT, 12, 12);
            g.setPaint(p.bg().equals(p.bg2()) ? p.bg() : new GradientPaint(0, 0, p.bg(), WIDTH, HEIGHT, p.bg2()));
            g.fill(box);
            if (p.border() != null) {
                g.setColor(p.border());
                g.draw(new RoundRectangle2D.Float(.5f, .5f, WIDTH - 1, HEIGHT - 1, 12, 12));
            }

            drawIcon(g, s, favicon, p);

            // 오른쪽: 상태·접속자 / 버전 / 사이트 이름 (오른쪽 맞춤)
            String status = !s.checked() ? "확인 전"
                    : !s.online() ? "오프라인"
                    : "온라인 " + num(s.players()) + (s.maxPlayers() == null ? "명" : " / " + num(s.maxPlayers()) + "명");
            Color dot = !s.checked() ? p.muted() : s.online() ? p.ok() : p.bad();
            String version = s.proxy() ? "여러 버전 (프록시)" : s.protocol() == null ? null : s.versionName();
            Font statusFont = font(Font.BOLD, 13, status);
            Font versionFont = font(Font.PLAIN, 11, version == null ? "" : version);
            Font brandFont = font(Font.PLAIN, 9, "mc-server.info");
            int right = WIDTH - 10;
            int dotSpace = 12;
            int statusW = Math.min(RIGHT_MAX - dotSpace, width(g, statusFont, status));
            int versionW = version == null ? 0 : Math.min(RIGHT_MAX, width(g, versionFont, version));
            int rightW = Math.max(statusW + dotSpace, Math.max(versionW, width(g, brandFont, "mc-server.info")));
            int rightX = right - rightW;

            g.setColor(dot);
            g.fill(new Ellipse2D.Float(right - statusW - dotSpace, 20 - 8.5f, 8, 8));
            text(g, statusFont, p.text(), status, right - statusW, 20, statusW);
            if (version != null) {
                text(g, versionFont, p.muted(), version, right - versionW, 36, versionW);
            }
            text(g, brandFont, p.muted(), "mc-server.info", right - width(g, brandFont, "mc-server.info"), 52, RIGHT_MAX);

            // 왼쪽: 이름 / 주소
            int left = PAD + ICON + 10;
            int leftW = rightX - 12 - left;
            String name = s.displayName();
            text(g, font(Font.BOLD, 16, name), p.name(), name, left, 27, leftW);
            text(g, font(Font.PLAIN, 12, s.address()), p.muted(), s.address(), left, 45, leftW);
        } finally {
            g.dispose();
        }
        return encode(img);
    }

    private static void drawIcon(Graphics2D g, ServerView s, String favicon, Palette p) {
        BufferedImage icon = s.hasFavicon() ? icon(favicon) : null;
        if (icon != null) {
            var clip = g.getClip();
            g.clip(new RoundRectangle2D.Float(PAD, PAD, ICON, ICON, 8, 8));
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g.drawImage(icon, PAD, PAD, ICON, ICON, null);
            g.setClip(clip);
            return;
        }
        // 아이콘이 없으면 이름 첫 글자
        g.setColor(p.soft());
        g.fill(new RoundRectangle2D.Float(PAD, PAD, ICON, ICON, 8, 8));
        String name = Normalizer.normalize(s.name() == null ? "" : s.name().strip(), Normalizer.Form.NFC);
        if (name.isEmpty()) {
            return;
        }
        String first = new String(Character.toChars(name.codePointAt(0))).toUpperCase(Locale.ROOT);
        Font f = font(Font.BOLD, 22, first);
        FontMetrics m = g.getFontMetrics(f);
        g.setFont(f);
        g.setColor(p.muted());
        g.drawString(first, PAD + (ICON - m.stringWidth(first)) / 2f,
                PAD + (ICON - m.getHeight()) / 2f + m.getAscent());
    }

    /** 저장된 아이콘(data URI)을 읽는다. 머리말의 크기를 먼저 보고 너무 크면 읽지 않는다 */
    static BufferedImage icon(String favicon) {
        if (favicon == null || !favicon.startsWith(MinecraftPinger.PNG_DATA_URI)) {
            return null;
        }
        byte[] data;
        try {
            data = Base64.getMimeDecoder().decode(favicon.substring(MinecraftPinger.PNG_DATA_URI.length()));
        } catch (IllegalArgumentException e) {
            return null;
        }
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("png");
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > MAX_ICON_SIDE || h > MAX_ICON_SIDE) {
                    return null;
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null; // 깨진 아이콘은 첫 글자로 대신
        }
    }

    /** 칸보다 길면 뒤를 "…" 로 줄여 그린다 */
    private static void text(Graphics2D g, Font f, Color color, String s, float x, float baseline, int maxWidth) {
        FontMetrics m = g.getFontMetrics(f);
        String out = s;
        if (m.stringWidth(out) > maxWidth) {
            int end = out.length();
            while (end > 0 && m.stringWidth(out.substring(0, end) + "…") > maxWidth) {
                end = out.offsetByCodePoints(end, -1);
            }
            out = out.substring(0, end).stripTrailing() + "…";
        }
        g.setFont(f);
        g.setColor(color);
        g.drawString(out, x, baseline);
    }

    private static int width(Graphics2D g, Font f, String s) {
        return g.getFontMetrics(f).stringWidth(s);
    }

    private static String num(Integer n) {
        return n == null ? "-" : String.format(Locale.ROOT, "%,d", n);
    }

    /** 고른 한글 글꼴로 다 그릴 수 없는 글자(이모지 등)가 있으면, 글자마다 대체 글꼴을 찾는 Dialog 로 */
    static Font font(int style, int size, String text) {
        Font f = new Font(family(), style, size);
        return f.canDisplayUpTo(text) == -1 ? f : new Font(Font.DIALOG, style, size);
    }

    /** 배너에 쓰는 글꼴 이름: 나눔고딕코딩 → 한글을 그릴 수 있는 다른 글꼴 → Dialog. 처음 한 번만 찾는다 */
    static String family() {
        String f = family;
        if (f == null) {
            f = findFamily();
            family = f;
        }
        return f;
    }

    private static String findFamily() {
        Set<String> installed;
        try {
            installed = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT)));
        } catch (RuntimeException | Error e) {
            return Font.DIALOG;
        }
        List<String> wanted = new ArrayList<>();
        wanted.add(FONT_NAME);
        wanted.addAll(FALLBACK_FONTS);
        for (String name : wanted) {
            if (installed.contains(name) && new Font(name, Font.PLAIN, 12).canDisplayUpTo(HANGUL_SAMPLE) == -1) {
                return name;
            }
        }
        for (String name : installed.stream().sorted().toList()) {
            if (new Font(name, Font.PLAIN, 12).canDisplayUpTo(HANGUL_SAMPLE) == -1) {
                return name;
            }
        }
        return Font.DIALOG;
    }

    private static byte[] encode(BufferedImage image) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(image, "png", out)) {
                throw new IllegalStateException("no PNG writer");
            }
        } catch (IOException e) {
            throw new IllegalStateException("banner PNG encoding failed", e);
        }
        return bytes.toByteArray();
    }
}
