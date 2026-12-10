package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProtocolVersionsTest {

    @Test
    void namesKnownProtocolsAndShowsNumberForUnknown() {
        assertThat(ProtocolVersions.name(769)).isEqualTo("1.21.4");
        assertThat(ProtocolVersions.name(47)).isEqualTo("1.8.x");
        assertThat(ProtocolVersions.name(9999)).isEqualTo("프로토콜 9999");
    }

    @Test
    void negativeProtocolIsMaintenanceAndMissingIsUnknown() {
        // 점검 플러그인은 -1 같은 음수 번호를 보낸다
        assertThat(ProtocolVersions.name(-1)).isEqualTo("점검 중");
        assertThat(ProtocolVersions.name(-2)).isEqualTo("점검 중");
        assertThat(ProtocolVersions.name(null)).isEqualTo("알 수 없음");
    }

    @Test
    void detectsProxiesFromVersionText() {
        assertThat(ProtocolVersions.isProxy("Velocity 1.7.2-1.21.10")).isTrue();
        assertThat(ProtocolVersions.isProxy("BungeeCord 1.8.x-26.x")).isTrue();
        assertThat(ProtocolVersions.isProxy("Paper 1.21.4")).isFalse();
        assertThat(ProtocolVersions.isProxy(null)).isFalse();
    }
}
