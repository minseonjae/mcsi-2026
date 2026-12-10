package info.mcserver.web;

import java.util.Map;

import org.springframework.web.util.HtmlUtils;

/**
 * § 색 코드가 들어간 MOTD 를 안전한 HTML 로 바꾼다.
 * 글자는 모두 이스케이프하고, 태그는 여기서 만든 span 과 br 만 나온다. (템플릿에서 th:utext 로 출력)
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

    private MotdHtml() {
    }

    public static String render(String motd) {
        if (motd == null || motd.isEmpty()) {
            return "";
        }
        var out = new StringBuilder();
        var style = new Style();
        var text = new StringBuilder();

        int i = 0;
        while (i < motd.length()) {
            char ch = motd.charAt(i);
            if (ch == '§' && i + 1 < motd.length()) {
                char code = Character.toLowerCase(motd.charAt(i + 1));
                // 16진수 색: §x§R§R§G§G§B§B
                if (code == 'x' && i + 14 <= motd.length()) {
                    String hex = hexColor(motd, i + 2);
                    if (hex != null) {
                        flush(out, text, style);
                        style = new Style();
                        style.color = hex;
                        i += 14;
                        continue;
                    }
                }
                if (COLORS.containsKey(code)) {
                    flush(out, text, style);
                    style = new Style(); // 색 코드는 서식도 초기화
                    style.color = COLORS.get(code);
                    i += 2;
                    continue;
                }
                if ("klmnor".indexOf(code) >= 0) {
                    flush(out, text, style);
                    switch (code) {
                        case 'k' -> style.obfuscated = true;
                        case 'l' -> style.bold = true;
                        case 'm' -> style.strike = true;
                        case 'n' -> style.underline = true;
                        case 'o' -> style.italic = true;
                        default -> style = new Style(); // §r
                    }
                    i += 2;
                    continue;
                }
                // 모르는 코드는 글자로 둔다
            }
            if (ch == '\n') {
                flush(out, text, style);
                out.append("<br>");
            } else if (ch != '\r') {
                text.append(ch);
            }
            i++;
        }
        flush(out, text, style);
        return out.toString();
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

    private static void flush(StringBuilder out, StringBuilder text, Style style) {
        if (text.isEmpty()) {
            return;
        }
        String escaped = HtmlUtils.htmlEscape(text.toString(), "UTF-8"); // <>"'& 만 바꾸고 § 같은 글자는 그대로
        text.setLength(0);
        String attrs = style.attributes();
        if (attrs.isEmpty()) {
            out.append(escaped);
        } else {
            out.append("<span").append(attrs).append('>').append(escaped).append("</span>");
        }
    }

    private static final class Style {
        String color; // "#rrggbb" 형식만 들어온다 (위에서 검증)
        boolean bold, italic, underline, strike, obfuscated;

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
}
