package info.mcserver.ping;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * 테스트용 가짜 마인크래프트 서버. 127.0.0.1 의 빈 포트에서 동작한다.
 */
public class FakeMinecraftServer implements AutoCloseable {

    public enum Mode {
        /** 1.7+ 정상 서버 */
        MODERN,
        /** 상태는 주지만 Ping/Pong 에 응답하지 않음 */
        MODERN_NO_PONG,
        /** 1.6 이하: 0xFE 에만 응답하고 최신 방식 요청은 끊음 */
        LEGACY_ONLY,
        /** 접속만 받고 아무 응답도 하지 않음 */
        SILENT,
        /** 터무니없이 큰 패킷 길이를 보냄 */
        HUGE_LENGTH,
        /** 응답을 1바이트씩 아주 천천히 보냄 (각 바이트는 SO_TIMEOUT 안에 도착) */
        DRIP
    }

    /** DRIP 모드에서 바이트 사이 간격 */
    public static final long DRIP_INTERVAL_MS = 250;

    private final ServerSocket socket;
    private final Mode mode;
    private volatile String statusJson;
    private volatile boolean answering = true;
    private volatile String legacyText = "§1\0" + "61\0" + "1.5.2\0" + "§a옛날 서버\0" + "3\0" + "20";
    private final Thread acceptor;

    public FakeMinecraftServer(Mode mode, String statusJson) throws IOException {
        this.mode = mode;
        this.statusJson = statusJson;
        this.socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        this.acceptor = Thread.ofVirtual().start(this::acceptLoop);
    }

    /** 다음 접속부터 이 상태 JSON 으로 응답 (접속자 수 변화 테스트용) */
    public void setStatusJson(String statusJson) {
        this.statusJson = statusJson;
    }

    /** false 면 접속하자마자 끊는다. 꺼진 서버처럼 보이지만 같은 포트로 다시 켤 수 있다 */
    public void setAnswering(boolean answering) {
        this.answering = answering;
    }

    /** 옛날 방식 응답 글자를 바꾼다 (이상한 값 테스트용) */
    public void setLegacyText(String legacyText) {
        this.legacyText = legacyText;
    }

    public int port() {
        return socket.getLocalPort();
    }

    private void acceptLoop() {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                Thread.ofVirtual().start(() -> handle(client));
            } catch (IOException e) {
                return; // 닫힘
            }
        }
    }

    private void handle(Socket client) {
        try (client) {
            if (!answering) {
                return;
            }
            var in = new DataInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            int first = in.readUnsignedByte();

            if (mode == Mode.SILENT) {
                Thread.sleep(10_000);
                return;
            }
            if (mode == Mode.DRIP) {
                if (first == 0xFE) {
                    out.write(0xFF); // 옛날 방식 응답 시작만 보내고 나머지는 천천히
                }
                for (int i = 0; i < 40; i++) {
                    out.write(i < 4 ? 0x80 : 0x00); // VarInt 이어짐 표시 → 길이를 다 읽기 전에 계속 기다리게 함
                    out.flush();
                    Thread.sleep(DRIP_INTERVAL_MS);
                }
                return;
            }
            if (first == 0xFE) {
                if (mode == Mode.LEGACY_ONLY || mode == Mode.HUGE_LENGTH) {
                    writeLegacy(out);
                }
                return;
            }
            if (mode == Mode.LEGACY_ONLY) {
                return; // 최신 방식은 이해 못 하고 끊음
            }
            if (mode == Mode.HUGE_LENGTH) {
                out.write(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x07});
                out.flush();
                return;
            }

            // first 는 Handshake 길이(VarInt 1바이트로 충분한 크기)
            in.readNBytes(first);
            readPacket(in); // Status Request

            var body = new ByteArrayOutputStream();
            ProtocolIO.writeString(body, statusJson);
            out.write(ProtocolIO.packet(0x00, body.toByteArray()));
            out.flush();

            if (mode == Mode.MODERN_NO_PONG) {
                Thread.sleep(10_000);
                return;
            }
            byte[] ping = readPacket(in);
            long payload = ByteBuffer.wrap(ping, 1, Long.BYTES).getLong();
            out.write(ProtocolIO.packet(0x01, ByteBuffer.allocate(Long.BYTES).putLong(payload).array()));
            out.flush();
        } catch (IOException | InterruptedException e) {
            // 클라이언트가 먼저 끊은 경우 등은 무시
        }
    }

    private static byte[] readPacket(DataInputStream in) throws IOException {
        int length = ProtocolIO.readVarInt(in);
        return in.readNBytes(length);
    }

    private void writeLegacy(OutputStream out) throws IOException {
        String text = legacyText;
        byte[] chars = text.getBytes(StandardCharsets.UTF_16BE);
        out.write(0xFF);
        out.write((text.length() >> 8) & 0xFF);
        out.write(text.length() & 0xFF);
        out.write(chars);
        out.flush();
    }

    @Override
    public void close() throws IOException {
        socket.close();
        acceptor.interrupt();
    }
}
