package info.mcserver.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * 접속해도 되는 주소인지 판단한다 (SSRF 방지).
 * 서버 목록에 내부망 주소가 등록되면 수집기가 홈 네트워크 안쪽(공유기, NAS, 다른 컨테이너)에 접속하게 되므로
 * 인터넷에서 쓰는 공인 주소만 허용한다.
 *
 * <p>등록할 때와 수집기가 실제로 접속하기 직전 두 번 검사한다. 도메인이 나중에 내부 주소로 바뀌어도 막힌다.
 */
public final class AddressPolicy {

    /** IPv4 비공인 대역: {시작 주소, 접두사 길이} */
    private static final Object[][] BLOCKED_V4 = {
            {"0.0.0.0", 8},        // 현재 네트워크
            {"10.0.0.0", 8},       // 사설
            {"100.64.0.0", 10},    // 통신사 NAT (CGNAT)
            {"127.0.0.0", 8},      // 루프백
            {"169.254.0.0", 16},   // 링크 로컬 (클라우드 메타데이터 포함)
            {"172.16.0.0", 12},    // 사설 (도커 네트워크 포함)
            {"192.0.0.0", 24},     // IETF 예약
            {"192.0.2.0", 24},     // 문서용
            {"192.168.0.0", 16},   // 사설
            {"198.18.0.0", 15},    // 벤치마크용
            {"198.51.100.0", 24},  // 문서용
            {"203.0.113.0", 24},   // 문서용
            {"224.0.0.0", 4},      // 멀티캐스트
            {"240.0.0.0", 4},      // 예약 + 브로드캐스트
    };

    private final boolean allowLoopback;

    private AddressPolicy(boolean allowLoopback) {
        this.allowLoopback = allowLoopback;
    }

    /** 운영용: 공인 주소만 */
    public static AddressPolicy publicOnly() {
        return new AddressPolicy(false);
    }

    /** 테스트·로컬 개발용: 공인 주소 + 이 컴퓨터(127.0.0.1, ::1) */
    public static AddressPolicy allowingLoopback() {
        return new AddressPolicy(true);
    }

    public boolean isAllowed(InetAddress address) {
        if (address.isLoopbackAddress()) {
            return allowLoopback;
        }
        if (address instanceof Inet4Address v4) {
            return isPublicV4(v4.getAddress());
        }
        if (address instanceof Inet6Address v6) {
            return isPublicV6(v6);
        }
        return false;
    }

    private static boolean isPublicV4(byte[] ip) {
        for (Object[] range : BLOCKED_V4) {
            if (inRange(ip, (String) range[0], (int) range[1])) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPublicV6(Inet6Address v6) {
        byte[] ip = v6.getAddress();
        if (v6.isAnyLocalAddress() || v6.isLinkLocalAddress() || v6.isSiteLocalAddress() || v6.isMulticastAddress()) {
            return false;
        }
        int first = ip[0] & 0xFF;
        if ((first & 0xFE) == 0xFC) {
            return false; // fc00::/7 고유 로컬 (IPv6 사설)
        }
        if (first == 0x20 && ip[1] == 0x01 && (ip[2] & 0xFF) == 0x0D && (ip[3] & 0xFF) == 0xB8) {
            return false; // 2001:db8::/32 문서용
        }
        // 안에 IPv4 주소를 담는 형식은 그 IPv4 로 다시 판단
        if (first == 0x20 && ip[1] == 0x02) {
            return isPublicV4(Arrays.copyOfRange(ip, 2, 6)); // 2002::/16 6to4
        }
        if (first == 0x00 && ip[1] == 0x64 && (ip[2] & 0xFF) == 0xFF && (ip[3] & 0xFF) == 0x9B) {
            if (ip[4] == 0x00 && ip[5] == 0x01) {
                return false; // 64:ff9b:1::/48 내부용 NAT64 (RFC 8215): 사설 IPv4 가 들어 있을 수 있다
            }
            return isPublicV4(Arrays.copyOfRange(ip, 12, 16)); // 64:ff9b::/96 NAT64
        }
        boolean translated = (ip[8] & 0xFF) == 0xFF && (ip[9] & 0xFF) == 0xFF && ip[10] == 0 && ip[11] == 0;
        for (int i = 0; i < 8 && translated; i++) {
            translated = ip[i] == 0;
        }
        if (translated) {
            return isPublicV4(Arrays.copyOfRange(ip, 12, 16)); // ::ffff:0:0/96 IPv4 변환 형식 (SIIT)
        }
        boolean zeroPrefix = true;
        for (int i = 0; i < 10; i++) {
            zeroPrefix &= ip[i] == 0;
        }
        if (zeroPrefix) {
            return false; // ::/80 으로 시작하는 옛 IPv4 호환 형식 등
        }
        return true;
    }

    private static boolean inRange(byte[] ip, String base, int prefix) {
        byte[] net;
        try {
            net = InetAddress.getByName(base).getAddress(); // 숫자 주소라 DNS 조회 없음
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        int full = prefix / 8;
        for (int i = 0; i < full; i++) {
            if (ip[i] != net[i]) {
                return false;
            }
        }
        int rest = prefix % 8;
        if (rest == 0) {
            return true;
        }
        int mask = (0xFF << (8 - rest)) & 0xFF;
        return (ip[full] & mask) == (net[full] & mask);
    }
}
