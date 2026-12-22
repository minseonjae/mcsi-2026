package info.mcserver.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.web.util.HtmlUtils;

/**
 * § 색 코드가 들어간 MOTD 를 게임 안 서버 목록처럼 보이는 안전한 HTML 로 바꾼다.
 * 글자는 모두 이스케이프하고, 태그는 여기서 만든 span 과 br 만 나온다. (템플릿에서 th:utext 로 출력)
 *
 * <p>게임(1.16 이후)은 MOTD 를 271 칸(게임 화면 픽셀) 너비에서 줄을 바꾸고 앞의 두 줄만 보여 준다.
 * 화면 너비에 따라 브라우저가 줄을 다시 바꾸지 않도록 여기서 게임과 같은 자리에서 줄을 나눠 두고,
 * CSS(.motd-text)는 줄을 바꾸지 않은 채 글자 크기만 칸 너비에 맞춰 줄인다.
 */
public final class MotdHtml {

    /** 마인크래프트 기본 색표 */
    private static final Map<Character, String> COLORS = Map.ofEntries(
            Map.entry('0', "#000000"), Map.entry('1', "#0000aa"),
            Map.entry('2', "#00aa00"), Map.entry('3', "#00aaaa"),
            Map.entry('4', "#aa0000"), Map.entry('5', "#aa00aa"),
            Map.entry('6', "#ffaa00"), Map.entry('7', "#aaaaaa"),
            Map.entry('8', "#555555"), Map.entry('9', "#5555ff"),
            Map.entry('a', "#55ff55"), Map.entry('b', "#55ffff"),
            Map.entry('c', "#ff5555"), Map.entry('d', "#ff55ff"),
            Map.entry('e', "#ffff55"), Map.entry('f', "#ffffff"));

    /** 게임 서버 목록의 MOTD 줄 너비 (행 너비 305 - 아이콘 32 - 여백 2) */
    static final int LINE_WIDTH = 271;
    /** 게임 서버 목록이 보여 주는 MOTD 줄 수 */
    static final int MAX_LINES = 2;

    /**
     * 화면 글꼴(나눔고딕코딩)로 그린 한 줄이 이 너비(게임 픽셀 기준)보다 넓으면 글자를 한 단계 더 줄이는 클래스를 붙인다.
     * 게임은 i, l, 마침표처럼 좁은 글자가 있지만 고정폭 글꼴에서는 모두 같은 너비라 영어가 많은 줄은 조금 넓어진다.
     * site.css 의 .motd-fit-1~4 와 숫자를 맞춘다.
     */
    private static final int[] FIT_WIDTHS = {LINE_WIDTH, 300, 340, 390, 450};

    private MotdHtml() {
    }

    /** 게임처럼 줄을 나눈 MOTD 두 줄. 비어 있으면 "" (빈 .motd 상자는 CSS 로 숨김) */
    public static String render(String motd) {
        if (motd == null || motd.isEmpty()) {
            return "";
        }
        List<List<Cell>> lines = wrap(parse(motd));
        if (lines.size() > MAX_LINES) {
            lines = lines.subList(0, MAX_LINES);
        }
        if (lines.stream().allMatch(List::isEmpty)) {
            return "";
        }
        int widest = 0;
        for (List<Cell> line : lines) {
            widest = Math.max(widest, screenWidth(line));
        }
        var out = new StringBuilder("<span class=\"motd-text").append(fitClass(widest)).append("\">");
        for (int n = 0; n < lines.size(); n++) {
            if (n > 0) {
                out.append("<br>");
            }
            appendLine(out, lines.get(n));
        }
        return out.append("</span>").toString();
    }

    /** 글자 하나와 그 글자의 서식 */
    record Cell(int codePoint, Style style) {
    }

    /** 색·서식. 색은 "#rrggbb" 형식만 들어온다 (아래에서 검증) */
    record Style(String color, boolean bold, boolean italic, boolean underline, boolean strike, boolean obfuscated) {
        static final Style PLAIN = new Style(null, false, false, false, false, false);

        static Style color(String color) {
            return new Style(color, false, false, false, false, false);
        }

        Style with(char code) {
            return switch (code) {
                case 'k' -> new Style(color, bold, italic, underline, strike, true);
                case 'l' -> new Style(color, true, italic, underline, strike, obfuscated);
                case 'm' -> new Style(color, bold, italic, underline, true, obfuscated);
                case 'n' -> new Style(color, bold, italic, true, strike, obfuscated);
                case 'o' -> new Style(color, bold, true, underline, strike, obfuscated);
                default -> PLAIN; // §r
            };
        }

        String attributes() {
            var classes = new StringBuilder();
            if (bold) classes.append(" mc-l");
            if (italic) classes.append(" mc-o");
            if (underline) classes.append(" mc-n");
            if (strike) classes.append(" mc-m");
            if (obfuscated) classes.append(" mc-k");
            var sb = new StringBuilder();
            if (!classes.isEmpty()) {
                sb.append(" class=\"").append(classes.substring(1)).append('"');
            }
            if (color != null) {
                sb.append(" style=\"color:").append(color).append('"');
            }
            return sb.toString();
        }
    }

    /** § 코드를 풀어 글자마다 서식을 붙인다. 줄바꿈('\n')도 글자로 남긴다 */
    static List<Cell> parse(String motd) {
        var cells = new ArrayList<Cell>(motd.length());
        Style style = Style.PLAIN;
        int i = 0;
        while (i < motd.length()) {
            char ch = motd.charAt(i);
            if (ch == '§' && i + 1 < motd.length()) {
                char code = Character.toLowerCase(motd.charAt(i + 1));
                // 16진수 색: §x§R§R§G§G§B§B
                if (code == 'x' && i + 14 <= motd.length()) {
                    String hex = hexColor(motd, i + 2);
                    if (hex != null) {
                        style = Style.color(hex);
                        i += 14;
                        continue;
                    }
                }
                if (COLORS.containsKey(code)) {
                    style = Style.color(COLORS.get(code)); // 색 코드는 서식도 초기화
                    i += 2;
                    continue;
                }
                if ("klmnor".indexOf(code) >= 0) {
                    style = style.with(code);
                    i += 2;
                    continue;
                }
                // 모르는 코드는 글자로 둔다
            }
            int cp = motd.codePointAt(i);
            if (cp != '\r') {
                cells.add(new Cell(cp, style));
            }
            i += Character.charCount(cp);
        }
        return cells;
    }

    /**
     * 게임과 같은 방식으로 줄을 나눈다: '\n' 에서 나누고, 271 칸을 넘으면 마지막 공백에서 (공백이 없으면 그 글자 앞에서) 나눈다.
     * 공백에서 나눌 때 그 공백 하나는 버린다. 줄 앞의 공백(가운데 맞추기용)은 그대로 둔다.
     */
    static List<List<Cell>> wrap(List<Cell> cells) {
        var lines = new ArrayList<List<Cell>>();
        var line = new ArrayList<Cell>();
        int width = 0;
        int lastSpace = -1;
        int i = 0;
        while (i < cells.size()) {
            Cell c = cells.get(i);
            if (c.codePoint() == '\n') {
                lines.add(line);
                line = new ArrayList<>();
                width = 0;
                lastSpace = -1;
                i++;
                continue;
            }
            int w = gameWidth(c);
            if (!line.isEmpty() && width + w > LINE_WIDTH) {
                if (c.codePoint() == ' ') {
                    // 넘치는 글자가 공백이면 거기서 나누고 그 공백은 버린다
                    lines.add(line);
                    line = new ArrayList<>();
                    i++;
                } else if (lastSpace > 0) {
                    // 마지막 공백 뒤의 글자는 다음 줄로 넘긴다 (공백 하나는 버림)
                    int back = line.size() - lastSpace - 1;
                    lines.add(new ArrayList<>(line.subList(0, lastSpace)));
                    line = new ArrayList<>();
                    i -= back;
                } else {
                    lines.add(line);
                    line = new ArrayList<>();
                }
                width = 0;
                lastSpace = -1;
                if (lines.size() > MAX_LINES) {
                    return lines; // 어차피 두 줄만 보여 준다
                }
                continue;
            }
            if (c.codePoint() == ' ') {
                lastSpace = line.size();
            }
            line.add(c);
            width += w;
            i++;
        }
        lines.add(line);
        return lines;
    }

    /**
     * 게임 기본 글꼴의 글자 너비 (글자 간격 1 포함, 굵게는 1 더).
     * 영문은 대부분 6, 좁은 글자는 표대로. 한글·한자 같은 넓은 글자는 9 (유니폰트를 반으로 줄여 그림), 나머지는 6 으로 어림한다.
     */
    static int gameWidth(Cell c) {
        int cp = c.codePoint();
        int w;
        if (cp < 0x80) {
            w = switch (cp) {
                case '!', '\'', ',', '.', ':', ';', 'i', '|' -> 2;
                case '`', 'l' -> 3;
                case ' ', '"', '(', ')', '*', 'I', '[', ']', 't', '{', '}' -> 4;
                case '<', '>', 'f', 'k' -> 5;
                case '@', '~' -> 7;
                default -> 6;
            };
        } else {
            w = wide(cp) ? 9 : 6;
        }
        return c.style().bold() ? w + 1 : w;
    }

    /**
     * 화면 글꼴로 그렸을 때의 너비 (게임 픽셀 단위, 1em = 12).
     * 영문 반각 6, 공백은 word-spacing 으로 4, 넓은 글자는 .mc-w 로 크기를 75% 로 줄여 그려서 9,
     * 라틴 확장은 6, 그 밖의 기호는 다른 글꼴로 넘어가 보통 넓게 그려지므로 12 로 넉넉히 잡는다.
     */
    static int screenWidth(List<Cell> line) {
        int sum = 0;
        for (Cell c : line) {
            int cp = c.codePoint();
            if (cp == ' ') {
                sum += 4;
            } else if (cp < 0x250) {
                sum += 6;
            } else {
                sum += wide(cp) ? 9 : 12;
            }
        }
        return sum;
    }

    /** 화면 너비에 맞는 글자 크기 단계 */
    static String fitClass(int screenWidth) {
        for (int k = 0; k < FIT_WIDTHS.length; k++) {
            if (screenWidth <= FIT_WIDTHS[k]) {
                return k == 0 ? "" : " motd-fit-" + k;
            }
        }
        return " motd-fit-" + (FIT_WIDTHS.length - 1); // 그래도 넘치는 끝부분은 상자가 자른다
    }

    /** 한글·한자·가나·전각 기호처럼 넓게 그리는 글자. 화면에서는 .mc-w 로 감싸 75% 크기로 그린다 */
    static boolean wide(int cp) {
        return (cp >= 0x1100 && cp <= 0x11FF)      // 한글 자모
                || (cp >= 0x2E80 && cp <= 0x303F)   // 한자 부수, CJK 기호·구두점
                || (cp >= 0x3040 && cp <= 0x33FF)   // 가나, 호환 자모, 원문자 등
                || (cp >= 0x3400 && cp <= 0x4DBF)   // 한자 확장 A
                || (cp >= 0x4E00 && cp <= 0x9FFF)   // 한자
                || (cp >= 0xA960 && cp <= 0xA97F)   // 한글 자모 확장 A
                || (cp >= 0xAC00 && cp <= 0xD7FF)   // 한글 음절, 자모 확장 B
                || (cp >= 0xF900 && cp <= 0xFAFF)   // 한자 호환
                || (cp >= 0xFF01 && cp <= 0xFF60)   // 전각 영숫자·기호
                || (cp >= 0xFFE0 && cp <= 0xFFE6);
    }

    /** 한 줄을 서식이 같은 글자끼리 묶어 span 으로 */
    private static void appendLine(StringBuilder out, List<Cell> line) {
        var text = new StringBuilder();
        Style current = null;
        for (Cell c : line) {
            if (!Objects.equals(c.style(), current)) {
                flush(out, text, current);
                current = c.style();
            }
            text.appendCodePoint(c.codePoint());
        }
        flush(out, text, current);
    }

    /** from 부터 "§R§R§G§G§B§B" 형식이면 "#rrggbb" */
    private static String hexColor(String s, int from) {
        var sb = new StringBuilder("#");
        for (int k = 0; k < 6; k++) {
            int at = from + k * 2;
            char digit = Character.toLowerCase(s.charAt(at + 1));
            // ASCII 0-9, a-f 만 받는다 (Character.digit 은 전각 숫자 등도 받아서 쓰지 않음)
            boolean hex = (digit >= '0' && digit <= '9') || (digit >= 'a' && digit <= 'f');
            if (s.charAt(at) != '§' || !hex) {
                return null;
            }
            sb.append(digit);
        }
        return sb.toString();
    }

    /**
     * 이스케이프하면서 넓은 글자가 이어진 부분을 &lt;span class="mc-w"&gt; 로 감싼다 (화면에서 75% 크기 → 영문의 1.5배 너비).
     * 글꼴 size-adjust 는 오래된 Safari(16 이하)가 무시해서 쓰지 않는다. 공백은 감싸지 않는다 (공백 너비가 바뀌지 않게).
     */
    static String markWide(String text) {
        var out = new StringBuilder(text.length() + 16);
        int i = 0;
        while (i < text.length()) {
            boolean w = wide(text.codePointAt(i));
            int end = i;
            while (end < text.length() && wide(text.codePointAt(end)) == w) {
                end += Character.charCount(text.codePointAt(end));
            }
            String escaped = HtmlUtils.htmlEscape(text.substring(i, end), "UTF-8"); // <>"'& 만 바꾸고 § 같은 글자는 그대로
            if (w) {
                out.append("<span class=\"mc-w\">").append(escaped).append("</span>");
            } else {
                out.append(escaped);
            }
            i = end;
        }
        return out.toString();
    }

    private static void flush(StringBuilder out, StringBuilder text, Style style) {
        if (text.isEmpty()) {
            return;
        }
        String escaped = markWide(text.toString());
        text.setLength(0);
        String attrs = style.attributes();
        if (attrs.isEmpty()) {
            out.append(escaped);
        } else {
            out.append("<span").append(attrs).append('>').append(escaped).append("</span>");
        }
    }
}
