package info.mcserver.owner;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OwnerServiceTest {

    @Test
    void codeIsFoundThroughFormattingCodesAndCase() {
        assertThat(OwnerService.containsCode("§a풀잎 서버 §7mcsi-ABC234", "mcsi-ABC234")).isTrue();
        assertThat(OwnerService.containsCode("§lm§ac§bs§ci§r-§x§f§f§0§0§a§aABC234", "mcsi-ABC234")).isTrue();
        assertThat(OwnerService.containsCode("첫 줄\n  MCSI-abc234  ", "mcsi-ABC234")).isTrue();
        assertThat(OwnerService.containsCode("mcsi-ABC23", "mcsi-ABC234")).isFalse();
        assertThat(OwnerService.containsCode("mcsi- ABC234", "mcsi-ABC234")).isFalse();
        assertThat(OwnerService.containsCode(null, "mcsi-ABC234")).isFalse();
        assertThat(OwnerService.containsCode("mcsi-ABC234§", "mcsi-ABC234")).isTrue();
    }
}
