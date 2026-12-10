package info.mcserver.web.visitor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class VisitorCounterKeyTest {

    @Test
    void ipv6UsesOnlyTheSlash64() {
        assertThat(VisitorCounter.visitorKey("2001:db8:1:2:aaaa::1"))
                .isEqualTo(VisitorCounter.visitorKey("2001:db8:1:2:bbbb:cccc:dddd:eeee"));
        assertThat(VisitorCounter.visitorKey("2001:db8:1:2::1"))
                .isNotEqualTo(VisitorCounter.visitorKey("2001:db8:1:3::1"));
    }

    @Test
    void ipv4IsKeptWhole() {
        assertThat(VisitorCounter.visitorKey("203.0.113.1")).isNotEqualTo(VisitorCounter.visitorKey("203.0.113.2"));
        assertThat(VisitorCounter.visitorKey(" 203.0.113.1 ")).isEqualTo(VisitorCounter.visitorKey("203.0.113.1"));
    }

    @Test
    void nonIpTextDoesNotThrowOrLookUpDns() {
        assertThat(VisitorCounter.visitorKey("not-an-ip.example")).isNotEmpty();
        assertThat(VisitorCounter.visitorKey("zz::zz")).isNotEmpty();
    }

    @Test
    void botsAreSkipped() {
        assertThat(VisitorCounter.isBot("Googlebot/2.1")).isTrue();
        assertThat(VisitorCounter.isBot(null)).isTrue();
        assertThat(VisitorCounter.isBot("Mozilla/5.0")).isFalse();
    }
}
