package info.mcserver.add;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import info.mcserver.web.ClientIp;

/** ClientIp: 헤더 값 검사와 시도 제한 묶음 키 */
class ClientIpTest {

    private static final String CLOUDFLARE_EDGE = "172.70.1.9";

    @Test
    void ignoresCloudflareHeadersFromNonCloudflarePeer() {
        // Cloudflare 를 거치지 않고 직접 접속해서 헤더를 꾸민 경우
        var forged = new MockHttpServletRequest();
        forged.setRemoteAddr("203.0.113.7");
        forged.addHeader("CF-Connecting-IP", "1.2.3.4");
        forged.addHeader("CF-IPCountry", "KR");
        assertThat(ClientIp.of(forged)).isEqualTo("203.0.113.7");
        assertThat(ClientIp.country(forged)).isNull();

        var viaCloudflare = new MockHttpServletRequest();
        viaCloudflare.setRemoteAddr("2606:4700:10::1");
        viaCloudflare.addHeader("CF-Connecting-IP", "1.2.3.4");
        viaCloudflare.addHeader("CF-IPCountry", "KR");
        assertThat(ClientIp.of(viaCloudflare)).isEqualTo("1.2.3.4");
        assertThat(ClientIp.country(viaCloudflare)).isEqualTo("KR");
    }

    @Test
    void trustsOnlyCloudflareRangesAndLoopback() {
        assertThat(ClientIp.fromTrustedProxy("173.245.48.1")).isTrue();
        assertThat(ClientIp.fromTrustedProxy("173.245.63.255")).isTrue();
        assertThat(ClientIp.fromTrustedProxy("173.245.64.0")).isFalse();
        assertThat(ClientIp.fromTrustedProxy("104.27.255.1")).isTrue();
        assertThat(ClientIp.fromTrustedProxy("104.28.0.1")).isFalse();
        assertThat(ClientIp.fromTrustedProxy("2a06:98c7::1")).isTrue();
        assertThat(ClientIp.fromTrustedProxy("127.0.0.1")).isTrue();
        assertThat(ClientIp.fromTrustedProxy("10.0.0.9")).isFalse();
        assertThat(ClientIp.fromTrustedProxy("172.18.0.2")).isFalse();
        assertThat(ClientIp.fromTrustedProxy("not an ip")).isFalse();
        assertThat(ClientIp.fromTrustedProxy(null)).isFalse();
    }

    @Test
    void usesCloudflareHeaderOnlyWhenItIsAnIpAddress() {
        assertThat(ip(" 211.234.10.1 ")).isEqualTo("211.234.10.1");
        assertThat(ip("2001:DB8::1")).isEqualTo(ClientIpTest.ofLiteral("2001:db8::1"));
        // 비었거나, IP 가 아니거나, 너무 길면 접속한 쪽 주소
        assertThat(ip(null)).isEqualTo(CLOUDFLARE_EDGE);
        assertThat(ip("")).isEqualTo(CLOUDFLARE_EDGE);
        assertThat(ip("example.com")).isEqualTo(CLOUDFLARE_EDGE);
        assertThat(ip("1.1.1.1, 2.2.2.2")).isEqualTo(CLOUDFLARE_EDGE);
        assertThat(ip("1".repeat(200))).isEqualTo(CLOUDFLARE_EDGE);
    }

    @Test
    void bucketGroupsIpv6By64() {
        assertThat(ClientIp.bucket("1.2.3.4")).isEqualTo("1.2.3.4");
        assertThat(ClientIp.bucket("2001:db8:1:2::1")).isEqualTo(ClientIp.bucket("2001:db8:1:2:aaaa::9"));
        assertThat(ClientIp.bucket("2001:db8:1:2::1")).isNotEqualTo(ClientIp.bucket("2001:db8:1:3::1"));
        assertThat(ClientIp.bucket("not an ip")).isEqualTo("invalid");
        assertThat(ClientIp.bucket(null)).isEqualTo("invalid");
    }

    private static String ip(String header) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(CLOUDFLARE_EDGE);
        if (header != null) {
            request.addHeader("CF-Connecting-IP", header);
        }
        return ClientIp.of(request);
    }

    private static String ofLiteral(String s) {
        return java.net.InetAddress.ofLiteral(s).getHostAddress();
    }
}
