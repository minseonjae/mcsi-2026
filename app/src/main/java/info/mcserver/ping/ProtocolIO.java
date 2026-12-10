package info.mcserver.ping;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** 마인크래프트 프로토콜의 VarInt / 문자열 읽기·쓰기. */
final class ProtocolIO {

    private ProtocolIO() {
    }

    static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    /** VarInt 는 최대 5바이트. 그보다 길면 잘못된(또는 악의적인) 응답. */
    static int readVarInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            int b = in.readUnsignedByte();
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException("VarInt too long");
    }

    static void writeString(ByteArrayOutputStream out, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    /** 패킷 ID + 내용 앞에 전체 길이(VarInt)를 붙인다. */
    static byte[] packet(int packetId, byte[] body) {
        var payload = new ByteArrayOutputStream();
        writeVarInt(payload, packetId);
        payload.writeBytes(body);

        var framed = new ByteArrayOutputStream();
        writeVarInt(framed, payload.size());
        framed.writeBytes(payload.toByteArray());
        return framed.toByteArray();
    }
}
