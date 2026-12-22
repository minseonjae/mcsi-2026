package info.mcserver.alert;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;

/**
 * 웹후크 주소 암호화 (AES-256-GCM). 키는 MCSI_ALERT_KEY (32바이트를 base64 로 쓴 값).
 * 저장 값은 nonce(12바이트) + 암호문 + tag(16바이트). 서버 번호를 AAD 로 넣어 다른 서버 줄로 옮겨 붙이면 풀리지 않는다.
 * 키가 없으면 configured() 가 false 이고 알림 기능 전체가 닫힌다. 키가 있는데 형식이 틀리면 앱이 시작하지 않는다.
 */
@Component
public class AlertCrypto {

    static final int KEY_BYTES = 32;
    static final int NONCE_BYTES = 12;
    static final int TAG_BITS = 128;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public AlertCrypto(McsiProperties props) {
        this(props.alerts() == null ? null : props.alerts().key());
    }

    AlertCrypto(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            this.key = null;
            return;
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(base64Key.strip());
        } catch (IllegalArgumentException e) {
            raw = new byte[0];
        }
        if (raw.length != KEY_BYTES) {
            throw new IllegalStateException(
                    "MCSI_ALERT_KEY 는 32바이트를 base64 로 쓴 값이어야 합니다 (예: openssl rand -base64 32)");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    public boolean configured() {
        return key != null;
    }

    public byte[] encrypt(long serverId, String plain) {
        requireKey();
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(serverId));
            byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(NONCE_BYTES + sealed.length).put(nonce).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("encrypt failed", e);
        }
    }

    /** 키가 바뀌었거나 값이 망가졌으면 비어 있다 */
    public Optional<String> decrypt(long serverId, byte[] stored) {
        requireKey();
        if (stored == null || stored.length <= NONCE_BYTES) {
            return Optional.empty();
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, stored, 0, NONCE_BYTES));
            cipher.updateAAD(aad(serverId));
            byte[] plain = cipher.doFinal(stored, NONCE_BYTES, stored.length - NONCE_BYTES);
            return Optional.of(new String(plain, StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            return Optional.empty();
        }
    }

    private void requireKey() {
        if (key == null) {
            throw new IllegalStateException("alert key not configured");
        }
    }

    private static byte[] aad(long serverId) {
        return ("mcsi-alert:" + serverId).getBytes(StandardCharsets.US_ASCII);
    }
}
