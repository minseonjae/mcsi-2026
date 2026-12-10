package info.mcserver.add;

/** 사람이 보낸 요청인지 Cloudflare Turnstile 로 확인 */
public interface TurnstileVerifier {

    boolean verify(String token, String remoteIp);
}
