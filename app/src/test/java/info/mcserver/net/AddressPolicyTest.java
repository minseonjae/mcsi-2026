package info.mcserver.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AddressPolicyTest {

    private final AddressPolicy policy = AddressPolicy.publicOnly();

    @ParameterizedTest
    @ValueSource(strings = {
            "10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.10", "127.0.0.1", "0.0.0.0",
            "169.254.169.254", "100.64.0.1", "198.18.0.1", "224.0.0.1", "255.255.255.255", "192.0.2.10",
            "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1", "2001:db8::1",
            "::ffff:192.168.0.1", "64:ff9b::c0a8:0001", "2002:c0a8:0001::1",
            "64:ff9b:1::a00:1", "64:ff9b:1::808:808", "::ffff:0:a00:1", "::ffff:0:7f00:1"
    })
    void blocksNonPublicAddresses(String ip) throws UnknownHostException {
        assertThat(policy.isAllowed(InetAddress.getByName(ip))).as(ip).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"211.234.10.1", "8.8.8.8", "1.1.1.1", "172.32.0.1", "100.128.0.1",
            "2404:6800:4004:81b::200e", "64:ff9b::0808:0808", "::ffff:0:808:808"})
    void allowsPublicAddresses(String ip) throws UnknownHostException {
        assertThat(policy.isAllowed(InetAddress.getByName(ip))).as(ip).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1"})
    void loopbackOnlyInDevMode(String ip) throws UnknownHostException {
        assertThat(AddressPolicy.allowingLoopback().isAllowed(InetAddress.getByName(ip))).isTrue();
        assertThat(AddressPolicy.allowingLoopback().isAllowed(InetAddress.getByName("192.168.0.1"))).isFalse();
    }
}
