package info.mcserver.ping;

import java.util.Map;

import tools.jackson.databind.JsonNode;

/**
 * 최신 서버가 보내는 MOTD(JSON 채팅 컴포넌트)를 옛날 § 색 코드 문자열로 바꾼다.
 * 옛날 방식 응답과 저장 형식을 하나로 맞추기 위함. 16진수 색은 Bukkit 형식(§x§R§R§G§G§B§B)으로 보존한다.
 */
public final class ChatText {

    private static final Map<String, Character> COLORS = Map.ofEntries(
            Map.entry("black", '0'), Map.entry("dark_blue", '1'),
            Map.entry("dark_green", '2'), Map.entry("dark_aqua", '3'),
            Map.entry("dark_red", '4'), Map.entry("dark_purple", '5'),
            Map.entry("gold", '6'), Map.entry("gray", '7'),
            Map.entry("dark_gray", '8'), Map.entry("blue", '9'),
            Map.entry("green", 'a'), Map.entry("aqua", 'b'),
            Map.entry("red", 'c'), Map.entry("light_purple", 'd'),
            Map.entry("yellow", 'e'), Map.entry("white", 'f'));

    /** 무한 중첩된 악의적인 응답 방지 */
    private static final int MAX_DEPTH = 32;

    private ChatText() {
    }

    public static String toLegacy(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        var out = new StringBuilder();
        append(out, node, Style.EMPTY, 0);
        return out.toString();
    }

    private static void append(StringBuilder out, JsonNode node, Style parent, int depth) {
        if (depth > MAX_DEPTH) {
            return;
        }
        if (node.isString()) {
            emit(out, parent, node.asString());
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                append(out, child, parent, depth + 1);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }

        Style style = parent.merge(node);
        String text = node.path("text").asString("");
        if (text.isEmpty() && node.has("translate")) {
            text = node.path("translate").asString(""); // 번역 키는 그대로 표시 (서버 목록에선 거의 안 쓰임)
        }
        emit(out, style, text);

        JsonNode extra = node.path("extra");
        if (extra.isArray()) {
            for (JsonNode child : extra) {
                append(out, child, style, depth + 1);
            }
        }
    }

    private static void emit(StringBuilder out, Style style, String text) {
        if (text.isEmpty()) {
            return;
        }
        if (style.equals(Style.EMPTY)) {
            // 스타일 없는 글자: 맨 앞이면 코드 없이, 중간이면 앞 글자의 색을 끊기 위해 §r
            out.append(out.isEmpty() ? "" : "§r").append(text);
        } else {
            out.append(style.codes()).append(text);
        }
    }

    private record Style(String color, Boolean bold, Boolean italic, Boolean underlined,
                         Boolean strikethrough, Boolean obfuscated) {

        static final Style EMPTY = new Style(null, null, null, null, null, null);

        Style merge(JsonNode n) {
            return new Style(
                    n.has("color") ? n.path("color").asString(null) : color,
                    flag(n, "bold", bold),
                    flag(n, "italic", italic),
                    flag(n, "underlined", underlined),
                    flag(n, "strikethrough", strikethrough),
                    flag(n, "obfuscated", obfuscated));
        }

        private static Boolean flag(JsonNode n, String key, Boolean inherited) {
            // 주의: "조건 ? boolean : Boolean" 은 Boolean 을 언박싱해서 inherited 가 null 이면 NPE
            if (!n.has(key)) {
                return inherited;
            }
            return Boolean.valueOf(n.path(key).asBoolean(false));
        }

        /** 색 코드가 서식을 초기화하므로 항상 색(없으면 §r) → 서식 순서로 쓴다. */
        String codes() {
            var sb = new StringBuilder(colorCode());
            if (Boolean.TRUE.equals(obfuscated)) sb.append("§k");
            if (Boolean.TRUE.equals(bold)) sb.append("§l");
            if (Boolean.TRUE.equals(strikethrough)) sb.append("§m");
            if (Boolean.TRUE.equals(underlined)) sb.append("§n");
            if (Boolean.TRUE.equals(italic)) sb.append("§o");
            return sb.toString();
        }

        private String colorCode() {
            if (color == null) {
                return "§r";
            }
            Character named = COLORS.get(color);
            if (named != null) {
                return "§" + named;
            }
            if (color.matches("#[0-9a-fA-F]{6}")) {
                var sb = new StringBuilder("§x");
                for (char c : color.substring(1).toLowerCase().toCharArray()) {
                    sb.append('§').append(c);
                }
                return sb.toString();
            }
            return "§r";
        }
    }
}
