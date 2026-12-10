package info.mcserver.ping;

/**
 * 서버 1곳을 확인한 결과.
 *
 * @param online     응답을 받았는지
 * @param players    현재 접속자 (오프라인이면 null)
 * @param maxPlayers 최대 접속자
 * @param pingMs     왕복 시간(ms)
 * @param version    서버가 알려준 버전 이름 (예: "Paper 1.21.4")
 * @param protocol   프로토콜 번호 (옛날 방식 응답이면 없을 수 있음)
 * @param motd       § 색 코드가 포함된 MOTD
 * @param favicon    data:image/png;base64,... (없으면 null)
 * @param srvUsed    SRV 레코드로 실제 주소를 찾았는지
 * @param method     어떤 방식으로 응답을 받았는지
 */
public record PingResult(
        boolean online,
        Integer players,
        Integer maxPlayers,
        Integer pingMs,
        String version,
        Integer protocol,
        String motd,
        String favicon,
        boolean srvUsed,
        Method method) {

    public enum Method { MODERN, LEGACY, NONE }

    public static PingResult offline(boolean srvUsed) {
        return new PingResult(false, null, null, null, null, null, null, null, srvUsed, Method.NONE);
    }

    PingResult withSrvUsed(boolean srv) {
        return new PingResult(online, players, maxPlayers, pingMs, version, protocol, motd, favicon, srv, method);
    }
}
