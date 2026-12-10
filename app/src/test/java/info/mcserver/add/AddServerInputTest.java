package info.mcserver.add;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.text.Normalizer;

import org.junit.jupiter.api.Test;

import info.mcserver.add.AddServerService.Address;
import info.mcserver.add.AddServerService.Rejected;

class AddServerInputTest {

    @Test
    void nameIsNormalizedToNfc() throws Rejected {
        String nfd = Normalizer.normalize("풀잎", Normalizer.Form.NFD);
        assertThat(AddServerService.normalizeName("  " + nfd + " ")).isEqualTo("풀잎");
        assertThat(AddServerService.normalizeName("Leaf_Server-1")).isEqualTo("Leaf_Server-1");
    }

    @Test
    void badNamesAreRejected() {
        for (String bad : new String[] {"", "  ", "a b", "../x", "<b>", "가나다라마바사아자차카타파하가나다", "ㄱㄴ"}) {
            assertThatThrownBy(() -> AddServerService.normalizeName(bad)).as(bad).isInstanceOf(Rejected.class);
        }
    }

    @Test
    void addressParsing() throws Rejected {
        assertThat(AddServerService.parseAddress("Play.Example.KR")).isEqualTo(new Address("play.example.kr", 25565, false));
        assertThat(AddServerService.parseAddress("play.example.kr:25566")).isEqualTo(new Address("play.example.kr", 25566, false));
        assertThat(AddServerService.parseAddress("211.234.10.1:30000")).isEqualTo(new Address("211.234.10.1", 30000, true));
        assertThat(AddServerService.parseAddress("서버정보.한국").host()).isEqualTo("xn--hk3b2h33ib2i.xn--3e0b707e");
        assertThat(AddServerService.parseAddress("example.kr.").host()).isEqualTo("example.kr");
    }

    @Test
    void badAddressesAreRejected() {
        for (String bad : new String[] {"", "localhost", "a..kr", "-a.kr", "x.kr:0", "x.kr:70000", "x.kr:abc",
                "http://x.kr", "x.kr/path", "user@x.kr", "::1", "[::1]:25565", "x .kr", "999.1.1.1"}) {
            assertThatThrownBy(() -> AddServerService.parseAddress(bad)).as(bad).isInstanceOf(Rejected.class);
        }
    }
}
