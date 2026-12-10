package info.mcserver.ping;

import static info.mcserver.ping.ProtocolIO.packet;
import static info.mcserver.ping.ProtocolIO.readVarInt;
import static info.mcserver.ping.ProtocolIO.writeString;
import static info.mcserver.ping.ProtocolIO.writeVarInt;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Pattern;

import info.mcserver.net.AddressPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 마인크래프트 Java Edition 서버 상태 확인.
 *
 * <ol>
 *   <li>포트가 기본값(25565)이고 주소가 도메인이면 SRV 레코드를 먼저 찾는다 (마인크래프트 클라이언트와 같은 규칙)</li>
 *   <li>최신 방식(1.7+ Server List Ping)으로 확인한다</li>
 *   <li>접속은 됐는데 최신 방식 응답이 이상하면 옛날 방식(0xFE 0x01)으로 다시 시도한다</li>
 * </ol>
 *
 * 접속 자체가 안 되면 옛날 방식은 시도하지 않는다 (오프라인 서버에 시간을 두 배로 쓰지 않도록).
 * 응답 크기와 전체 소요 시간에 상한을 둬서, 이상한 서버가 수집기를 붙잡지 못하게 한다.
 */
public class MinecraftPinger {

    private static final Logger log = LoggerFactory.getLogger(MinecraftPinger.class);

    public static final int DEFAULT_PORT = 25565;

    static final int MAX_PACKET_BYTES = 2 * 1024 * 1024; // 서버 아이콘 포함해도 보통 수십 KB
    static final int MAX_FAVICON_CHARS = 256 * 1024;
    static final int MAX_MOTD_CHARS = 4096;
    static final int MAX_VERSION_CHARS = 255;
    /** 이보다 많은 접속자는 조작된 값으로 본다 */
    static final int MAX_PLAUSIBLE_PLAYERS = 1_000_000;
    /** 접속자 수 칸에 숫자는 있지만 int 범위를 넘을 때 쓰는 표시. 음수라서 plausiblePlayers 가 거른다 */
    static final int OUT_OF_RANGE = Integer.MIN_VALUE;
    private static final Pattern INTEGER = Pattern.compile("^[-+]?\\d+$");

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    public static final String PNG_DATA_URI = "data:image/png;base64,";

    private final SrvResolver srvResolver;
    private final Duration timeout;
    private final JsonMapper json;
    private final AddressPolicy addressPolicy;

    public MinecraftPinger(SrvResolver srvResolver, Duration timeout, JsonMapper json, AddressPolicy addressPolicy) {
        this.srvResolver = srvResolver;
        this.timeout = timeout;
        this.json = json;
        this.addressPolicy = addressPolicy;
    }

    public PingResult ping(String host, int port) {
        String targetHost = host;
        int targetPort = port;
        boolean srvUsed = false;

        if (port == DEFAULT_PORT && !isIpLiteral(host)) {
            var srv = srvResolver.resolve(host);
            if (srv.isPresent()) {
                targetHost = srv.get().host();
                targetPort = srv.get().port();
                srvUsed = true;
            }
        }

        try (Socket socket = connect(targetHost, targetPort)) {
            return checked(modern(socket, targetHost, targetPort).withSrvUsed(srvUsed), targetHost, targetPort);
        } catch (ConnectFailedException e) {
            log.debug("{}:{} unreachable: {}", targetHost, targetPort, e.getMessage());
            return PingResult.offline(srvUsed);
        } catch (DeadlineInputStream.TooSlowException e) {
            // 마감 시간을 다 쓴 서버에 옛날 방식으로 다시 시간을 주지 않는다
            log.debug("{}:{} response too slow", targetHost, targetPort);
            return PingResult.offline(srvUsed);
        } catch (IOException e) {
            log.debug("{}:{} modern ping failed, trying legacy: {}", targetHost, targetPort, e.toString());
        }

        try (Socket socket = connect(targetHost, targetPort)) {
            return checked(legacy(socket).withSrvUsed(srvUsed), targetHost, targetPort);
        } catch (IOException e) {
            log.debug("{}:{} legacy ping failed: {}", targetHost, targetPort, e.toString());
            return PingResult.offline(srvUsed);
        }
    }

    /**
     * 말이 안 되는 접속자 수(음수, 100만 초과, 최대 인원의 10배 초과)를 보낸 응답은 오프라인으로 처리한다.
     * 이런 값이 순위·역대 최고·전체 합계에 영구히 남지 않도록 저장 전에 거른다.
     */
    private static PingResult checked(PingResult r, String host, int port) {
        if (r.online() && !plausiblePlayers(r.players(), r.maxPlayers())) {
            log.debug("{}:{} implausible player count {} / {}, treated as offline", host, port, r.players(), r.maxPlayers());
            return PingResult.offline(r.srvUsed());
        }
        return r;
    }

    static boolean plausiblePlayers(Integer online, Integer max) {
        if (online == null) {
            return true; // 숨김
        }
        if (online < 0 || online > MAX_PLAUSIBLE_PLAYERS) {
            return false;
        }
        return max == null || max <= 0 || online <= 10L * max;
    }

    // ---------------------------------------------------------------- 최신 방식 (1.7+)

    private PingResult modern(Socket socket, String host, int port) throws IOException {
        long deadline = deadline();
        OutputStream out = socket.getOutputStream();
        var in = new DataInputStream(new BufferedInputStream(
                new DeadlineInputStream(socket, deadline, timeout.toMillis())));

        // Handshake: 프로토콜 -1 (상태 확인용 관례), 주소, 포트, 다음 상태 1(status)
        var handshake = new ByteArrayOutputStream();
        writeVarInt(handshake, -1);
        writeString(handshake, host);
        handshake.write((port >> 8) & 0xFF);
        handshake.write(port & 0xFF);
        writeVarInt(handshake, 1);

        long sentAt = System.nanoTime();
        out.write(packet(0x00, handshake.toByteArray()));
        out.write(packet(0x00, new byte[0])); // Status Request
        out.flush();

        DataInputStream response = readPacket(in, deadline);
        int statusRttMs = elapsedMs(sentAt);
        if (readVarInt(response) != 0x00) {
            throw new IOException("unexpected status packet id");
        }
        int jsonLength = readVarInt(response);
        if (jsonLength < 0 || jsonLength > response.available()) {
            throw new IOException("bad status string length " + jsonLength);
        }
        String body = new String(response.readNBytes(jsonLength), StandardCharsets.UTF_8);

        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            throw new IOException("status is not JSON", e);
        }
        if (!root.isObject()) {
            throw new IOException("status JSON is not an object");
        }

        Integer pingMs = measurePing(out, in, deadline);

        // 서버가 보낸 값이라 형식이 제멋대로일 수 있다. 숫자로 못 바꾸는 값은 null 로 두고,
        // 그래도 예상 밖의 오류가 나면 IOException 으로 바꿔 옛날 방식 재시도 → 오프라인으로 흘려보낸다
        try {
            JsonNode version = root.path("version");
            JsonNode players = root.path("players");
            return new PingResult(
                    true,
                    countOrNull(players.path("online")),
                    intOrNull(players.path("max")),
                    pingMs != null ? pingMs : statusRttMs,
                    truncate(stringOrNull(version.path("name")), MAX_VERSION_CHARS),
                    intOrNull(version.path("protocol")),
                    truncate(ChatText.toLegacy(root.path("description")), MAX_MOTD_CHARS),
                    validFavicon(stringOrNull(root.path("favicon"))),
                    false,
                    PingResult.Method.MODERN);
        } catch (RuntimeException e) {
            throw new IOException("bad status JSON", e);
        }
    }

    private static Integer intOrNull(JsonNode n) {
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        try {
            var v = n.asIntOpt();
            return v.isPresent() ? v.getAsInt() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 접속자 수. 칸이 없거나 숫자가 아니면 null(숨김), 숫자인데 int 범위를 넘으면 OUT_OF_RANGE.
     * (null 로 두면 "숨김"으로 통과해 버리므로 따로 구분한다)
     */
    private static Integer countOrNull(JsonNode n) {
        if (n.isNumber()) {
            return n.canConvertToInt() ? n.asInt() : OUT_OF_RANGE;
        }
        if (n.isString()) {
            return parseCountOrNull(n.asString());
        }
        return intOrNull(n);
    }

    private static String stringOrNull(JsonNode n) {
        if (!n.isValueNode() || n.isNull()) {
            return null;
        }
        try {
            return n.asString(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Ping(0x01) → Pong 왕복 시간. 일부 서버는 응답하지 않으므로 실패하면 null. */
    private Integer measurePing(OutputStream out, DataInputStream in, long deadline) {
        try {
            long payload = System.nanoTime();
            out.write(packet(0x01, ByteBuffer.allocate(Long.BYTES).putLong(payload).array()));
            out.flush();
            DataInputStream pong = readPacket(in, deadline);
            if (readVarInt(pong) != 0x01 || pong.readLong() != payload) {
                return null;
            }
            return elapsedMs(payload);
        } catch (IOException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 옛날 방식 (1.4 ~ 1.6, 일부 구버전 프록시)

    private PingResult legacy(Socket socket) throws IOException {
        long deadline = deadline();
        OutputStream out = socket.getOutputStream();
        var in = new DataInputStream(new BufferedInputStream(
                new DeadlineInputStream(socket, deadline, timeout.toMillis())));

        long sentAt = System.nanoTime();
        out.write(new byte[] {(byte) 0xFE, (byte) 0x01});
        out.flush();

        if (in.readUnsignedByte() != 0xFF) {
            throw new IOException("not a legacy kick packet");
        }
        int pingMs = elapsedMs(sentAt);
        int chars = in.readUnsignedShort();
        String text = new String(readFully(in, chars * 2, deadline), StandardCharsets.UTF_16BE);

        if (text.startsWith("§1\0")) {
            // §1 \0 프로토콜 \0 버전 \0 MOTD \0 접속자 \0 최대
            String[] f = text.split("\0", -1);
            if (f.length < 6) {
                throw new IOException("short legacy response");
            }
            return new PingResult(true, parseCountOrNull(f[4]), parseIntOrNull(f[5]), pingMs,
                    truncate(f[2], MAX_VERSION_CHARS), parseIntOrNull(f[1]),
                    truncate(f[3], MAX_MOTD_CHARS), null, false, PingResult.Method.LEGACY);
        }

        // 아주 옛날 형식: MOTD§접속자§최대
        int last = text.lastIndexOf('§');
        int prev = last > 0 ? text.lastIndexOf('§', last - 1) : -1;
        if (prev < 0) {
            throw new IOException("unknown legacy format");
        }
        return new PingResult(true, parseCountOrNull(text.substring(prev + 1, last)),
                parseIntOrNull(text.substring(last + 1)), pingMs, null, null,
                truncate(text.substring(0, prev), MAX_MOTD_CHARS), null, false, PingResult.Method.LEGACY);
    }

    // ---------------------------------------------------------------- 공통

    /**
     * 주소를 직접 IP 로 바꾼 뒤, 허용된 주소일 때만 그 IP 로 접속한다.
     * (이름으로 접속하면 검사한 IP 와 실제 접속 IP 가 달라질 수 있음)
     */
    private Socket connect(String host, int port) throws ConnectFailedException {
        InetAddress address;
        try {
            address = InetAddress.getByName(host);
        } catch (UnknownHostException | IllegalArgumentException e) {
            throw new ConnectFailedException(e.toString());
        }
        if (!addressPolicy.isAllowed(address)) {
            log.info("blocked non-public address: {} -> {}", host, address.getHostAddress());
            throw new ConnectFailedException("blocked non-public address");
        }
        var socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(address, port), (int) timeout.toMillis());
            socket.setSoTimeout((int) timeout.toMillis());
            socket.setTcpNoDelay(true);
            return socket;
        } catch (IOException | IllegalArgumentException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 무시
            }
            throw new ConnectFailedException(e.toString());
        }
    }

    /** 길이(VarInt) + 내용을 읽어서 내용만 돌려준다. */
    private static DataInputStream readPacket(DataInputStream in, long deadline) throws IOException {
        int length = readVarInt(in);
        if (length < 1 || length > MAX_PACKET_BYTES) {
            throw new IOException("bad packet length " + length);
        }
        return new DataInputStream(new ByteArrayInputStream(readFully(in, length, deadline)));
    }

    /** 조금씩 보내서 시간을 끄는 서버를 막기 위해 전체 마감 시간을 확인하며 읽는다 (DeadlineInputStream 과 이중 확인). */
    private static byte[] readFully(InputStream in, int length, long deadline) throws IOException {
        byte[] buf = new byte[length];
        int off = 0;
        while (off < length) {
            if (System.nanoTime() > deadline) {
                throw new DeadlineInputStream.TooSlowException();
            }
            int n = in.read(buf, off, Math.min(length - off, 8192));
            if (n < 0) {
                throw new IOException("connection closed");
            }
            off += n;
        }
        return buf;
    }

    private long deadline() {
        return System.nanoTime() + timeout.toNanos() * 2;
    }

    private static int elapsedMs(long startNanos) {
        return (int) Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }

    static boolean isIpLiteral(String host) {
        return IPV4.matcher(host).matches() || host.contains(":");
    }

    private static String validFavicon(String favicon) {
        if (favicon == null || !favicon.startsWith(PNG_DATA_URI) || favicon.length() > MAX_FAVICON_CHARS) {
            return null;
        }
        return favicon.replace("\n", ""); // 일부 옛 서버는 base64 중간에 줄바꿈을 넣음
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static Integer parseIntOrNull(String s) {
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 접속자 수 글자. 정수 모양인데 int 범위를 넘으면 OUT_OF_RANGE */
    private static Integer parseCountOrNull(String s) {
        Integer v = parseIntOrNull(s);
        if (v == null && s != null && INTEGER.matcher(s.trim()).matches()) {
            return OUT_OF_RANGE;
        }
        return v;
    }

    /** 접속 단계 실패 (꺼진 서버, 없는 주소, 시간 초과) */
    private static final class ConnectFailedException extends IOException {
        ConnectFailedException(String message) {
            super(message);
        }
    }
}
