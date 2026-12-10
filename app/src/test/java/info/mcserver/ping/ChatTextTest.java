package info.mcserver.ping;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

class ChatTextTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private String legacy(String component) {
        return ChatText.toLegacy(json.readTree(component));
    }

    @Test
    void plainStringIsKeptAsIs() {
        assertThat(legacy("\"§6Gold §rserver\"")).isEqualTo("§6Gold §rserver");
    }

    @Test
    void childInheritsParentStyle() {
        assertThat(legacy("""
                {"text": "A", "color": "red", "extra": [{"text": "B", "italic": true}, {"text": "C"}]}
                """)).isEqualTo("§cA§c§oB§cC");
    }

    @Test
    void hexColorUsesBukkitFormat() {
        assertThat(legacy("{\"text\": \"X\", \"color\": \"#FF00aa\"}"))
                .isEqualTo("§x§f§f§0§0§a§aX");
    }

    @Test
    void arrayIsConcatenated() {
        assertThat(legacy("[\"a\", {\"text\": \"b\", \"color\": \"blue\"}, \"c\"]"))
                .isEqualTo("a§9b§rc");
    }

    @Test
    void unknownColorAndMissingNodesAreSafe() {
        assertThat(legacy("{\"text\": \"x\", \"color\": \"rainbow\"}")).isEqualTo("§rx");
        assertThat(legacy("null")).isEmpty();
        assertThat(legacy("42")).isEmpty();
    }

    @Test
    void deeplyNestedInputDoesNotOverflow() {
        String nested = "{\"text\":\"x\",\"extra\":[".repeat(200) + "\"end\"" + "]}".repeat(200);
        assertThat(legacy(nested)).startsWith("x").doesNotContain("end");
    }
}
