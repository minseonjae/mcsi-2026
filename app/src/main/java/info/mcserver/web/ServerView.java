package info.mcserver.web;

import java.text.Normalizer;
import java.time.Instant;

import info.mcserver.ping.MinecraftPinger;
import info.mcserver.web.SiteQueries.Peak;

/**
 * 화면에 보여줄 서버 1곳의 정보. 수집 회차마다 SiteCache 가 새로 만든다.
 *
 * @param checked     한 번이라도 확인했는지 (막 등록된 서버는 false)
 * @param uptime      최근 30일 가동률 0~1, 기록 없으면 null
 * @param peakChange  어제 대비 오늘 최고 접속자 변화율(%), 어제 기록이 없으면 null
 * @param share       전체 동시 접속자 중 이 서버 비율 0~1
 * @param version     서버가 보낸 버전 글자 (주인이 바꿀 수 있음, 상세 화면에서만 보여줌)
 * @param protocol    프로토콜 번호 (통계에는 이것을 씀)
 * @param premium     유료 기간 중인지 (1년치 기록을 보여줌)
 * @param premiumUntil 유료 기간이 끝나는 시각 (유료가 아니면 null)
 */
public record ServerView(
        long id, String name, String host, int port, boolean banned,
        boolean checked, boolean online, Integer players, Integer maxPlayers, Integer pingMs,
        String version, Integer protocol, String motdHtml, boolean hasFavicon, boolean srvUsed,
        Instant lastCheckedAt, Instant lastOnlineAt,
        Peak allTimePeak, Peak todayPeak, Peak yesterdayPeak,
        Double uptime, Double peakChange, double share, boolean premium, Instant premiumUntil) {

    /**
     * 화면에 쓰는 이름. 이름이 이미 "서버"로 끝나면 그대로, 아니면 " 서버"를 붙인다.
     * 예: "풀잎" → "풀잎 서버", "사월서버" → "사월서버" ("사월서버 서버" 처럼 겹치지 않게)
     */
    public String displayName() {
        return displayName(name);
    }

    static String displayName(String name) {
        String n = name == null ? "" : Normalizer.normalize(name, Normalizer.Form.NFC);
        return n.endsWith("서버") ? n : n + " 서버";
    }

    /** 프로토콜 기준 공식 버전 이름 (순위표·분포용) */
    public String versionName() {
        return ProtocolVersions.name(protocol);
    }

    /** Velocity, BungeeCord 같은 프록시인지 (버전 글자로 판단) */
    public boolean proxy() {
        return ProtocolVersions.isProxy(version);
    }

    /** 프로토콜 번호가 실제 버전 번호인지 (없거나 음수면 false, 화면에서 " (번호)" 를 붙일지 정할 때) */
    public boolean knownProtocol() {
        return ProtocolVersions.isKnown(protocol);
    }

    /** 기본 포트면 주소만, 아니면 "주소:포트" (마인크래프트에 그대로 입력하는 형식) */
    public String address() {
        return displayAddress(host, port);
    }

    /** 화면에 보여줄 주소. 공개 화면과 관리자 화면이 같은 형식을 쓰도록 여기 한 곳에 둔다 */
    public static String displayAddress(String host, int port) {
        return port == MinecraftPinger.DEFAULT_PORT ? host : host + ":" + port;
    }
}
