package info.mcserver.web;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.HexFormat;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 방문자 IP. Cloudflare -> NPM -> 앱 구조라 실제 IP 는 Cloudflare 가 붙이는 CF-Connecting-IP 에 있다.
 * (X-Forwarded-For 의 마지막 값은 Cloudflare 서버 주소)
 *
 * <p>헤더 값은 IP 주소로 읽히는 것만 쓴다. 비었거나 이상하면 접속한 쪽 주소를 쓴다.
 *
 * <p>Cloudflare 를 거치지 않고 앱이나 NPM 에 직접 접속하면 이 헤더를 꾸밀 수 있다.
 * 그래서 바로 앞에서 접속한 주소(NPM 을 지나면 Tomcat 이 X-Forwarded-For 로 바꿔 준 값)가
 * Cloudflare 대역일 때만 CF-Connecting-IP, CF-IPCountry 를 믿는다. 루프백(앱 자신, 테스트)도 믿는다.
 */
public final class ClientIp {

    /** IPv6 최대 길이(IPv4 섞인 표기 포함)보다 조금 여유 있게 */
    static final int MAX_HEADER_LENGTH = 64;

    private ClientIp() {
    }

    /**
     * Cloudflare 가 공개한 IP 대역 (https://www.cloudflare.com/ips/). 대역이 바뀌면 여기도 고친다.
     */
    static final List<String> CLOUDFLARE_RANGES = List.of(
            "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22",
            "141.101.64.0/18", "108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20",
            "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13",
            "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22",
            "2400:cb00::/32", "2606:4700::/32", "2803:f800::/32", "2405:b500::/32",
            "2405:8100::/32", "2a06:98c0::/29", "2c0f:f248::/32");

    private static final List<Cidr> CLOUDFLARE = CLOUDFLARE_RANGES.stream().map(Cidr::of).toList();

    public static String of(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!fromTrustedProxy(remote)) {
            return remote;
        }
        String parsed = parse(request.getHeader("CF-Connecting-IP"));
        return parsed != null ? parsed : remote;
    }

    /** Cloudflare 가 알려주는 방문자 국가. Cloudflare 를 거치지 않은 요청이면 null */
    public static String country(HttpServletRequest request) {
        return fromTrustedProxy(request.getRemoteAddr()) ? request.getHeader("CF-IPCountry") : null;
    }

    /** 바로 앞에서 접속한 주소가 Cloudflare 이거나 루프백인지 */
    public static boolean fromTrustedProxy(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.length() > MAX_HEADER_LENGTH) {
            return false;
        }
        InetAddress address;
        try {
            address = InetAddress.ofLiteral(remoteAddr.strip());
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (address.isLoopbackAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        return CLOUDFLARE.stream().anyMatch(c -> c.contains(bytes));
    }

    private record Cidr(byte[] network, int bits) {
        static Cidr of(String cidr) {
            int slash = cidr.indexOf('/');
            return new Cidr(InetAddress.ofLiteral(cidr.substring(0, slash)).getAddress(),
                    Integer.parseInt(cidr.substring(slash + 1)));
        }

        boolean contains(byte[] address) {
            if (address.length != network.length) {
                return false;
            }
            for (int i = 0; i < bits; i++) {
                int mask = 0x80 >>> (i % 8);
                if ((address[i / 8] & mask) != (network[i / 8] & mask)) {
                    return false;
                }
            }
            return true;
        }
    }

    /** IP 주소 글자를 표준 표기로 바꾼다. IP 가 아니면 null (DNS 조회는 하지 않는다) */
    static String parse(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip();
        if (s.isEmpty() || s.length() > MAX_HEADER_LENGTH) {
            return null;
        }
        try {
            return InetAddress.ofLiteral(s).getHostAddress();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 시도 횟수 제한에 쓰는 묶음 키. IPv4 는 주소 그대로, IPv6 는 앞 64비트(/64)로 묶는다.
     * (IPv6 사용자는 보통 /64 안에서 주소를 마음대로 바꿀 수 있어서)
     */
    public static String bucket(String ip) {
        if (ip == null || ip.length() > MAX_HEADER_LENGTH) {
            return "invalid";
        }
        InetAddress address;
        try {
            address = InetAddress.ofLiteral(ip.strip());
        } catch (IllegalArgumentException e) {
            return "invalid";
        }
        if (address instanceof Inet6Address) {
            byte[] prefix = new byte[8];
            System.arraycopy(address.getAddress(), 0, prefix, 0, 8);
            return HexFormat.of().formatHex(prefix) + "/64";
        }
        return address.getHostAddress();
    }
}
