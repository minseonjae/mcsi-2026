package info.mcserver;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * application.yml 의 {@code mcsi.*} 설정. 꼭 있어야 하는 값이 빠지면 앱이 시작하지 않는다.
 * login, security, alerts 는 없어도 되는 설정이라 검사하지 않는다 (코드에서 null 을 확인함).
 *
 * @param showTrends 서버 화면에 순위 추이·업데이트 효과를 보일지 (ServerTrends). 기본은 숨김
 */
@Validated
@ConfigurationProperties("mcsi")
public record McsiProperties(@NotNull ZoneId zone, @NotNull @Valid Collector collector, Visitors visitors,
                             Security security, @NotNull @Valid Add add, @NotNull @Valid Admin admin,
                             Login login, Alerts alerts, boolean showTrends) {

    /**
     * @param snapshotRetention 1분 기록 보관 기간
     * @param historyRetention  시간별 요약·버전/MOTD 기록 보관 기간 (화면에 보이는 1년 + 여유)
     * @param internetCheck     우리 쪽 인터넷이 되는지 볼 때 접속해 보는 곳 ("주소:포트"). 값을 비우면 확인하지 않는다
     *                          (설정이 아예 없으면 시작하지 않는다. 이름을 잘못 적어 모르는 사이 꺼지지 않게)
     */
    public record Collector(@NotNull Duration interval, @NotNull Duration timeout, @Min(1) int concurrency,
                            @NotNull Duration snapshotRetention, @NotNull Duration historyRetention,
                            @NotNull List<@Pattern(regexp = "[^:\\s]+:\\d{1,5}",
                                    message = "\"주소:포트\" 형식이어야 합니다") String> internetCheck) {
    }

    /** @param legacyTotal 옛 사이트에서 이어받는 누적 방문자 수 */
    public record Visitors(long legacyTotal) {
    }

    /** @param allowLoopback 127.0.0.1 같은 이 컴퓨터 주소 허용 (테스트·로컬 개발 전용, 운영에선 false) */
    public record Security(boolean allowLoopback) {
    }

    /**
     * 서버 추가.
     *
     * @param requireKoreanVisitor Cloudflare 가 알려주는 등록자 국가(CF-IPCountry)가 KR 이어야 함
     * @param turnstileSiteKey     Cloudflare Turnstile 사이트 키 (화면에 노출되는 값)
     * @param turnstileSecretKey   Turnstile 비밀 키
     * @param kisaApiKey           서버 IP 국가 확인용 KISA WHOIS OpenAPI 키
     * @param attemptsPerIp        IP 하나가 window 동안 시도할 수 있는 횟수
     * @param attemptWindow        시도 횟수를 세는 기간
     */
    public record Add(boolean requireKoreanVisitor, String turnstileSiteKey, String turnstileSecretKey,
                      String kisaApiKey, @Min(1) int attemptsPerIp, @NotNull Duration attemptWindow) {

        /** 키가 하나라도 없으면 서버 추가를 막는다 (검사 없이 열리는 것 방지) */
        public boolean configured() {
            return notBlank(turnstileSiteKey) && notBlank(turnstileSecretKey) && notBlank(kisaApiKey);
        }

        private static boolean notBlank(String s) {
            return s != null && !s.isBlank();
        }
    }

    /** @param password 관리자 비밀번호. 비어 있으면 관리자 로그인을 막는다 */
    public record Admin(String username, String password) {
    }

    /** 회원 로그인(구글) 키. 키가 있을 때만 로그인 버튼이 나온다 */
    public record Login(String googleClientId, String googleClientSecret) {
    }

    /**
     * 디스코드 장애 알림.
     *
     * @param key 웹후크 주소를 암호화하는 AES-256 키 (32바이트를 base64 로). 비어 있으면 알림 기능을 닫는다
     */
    public record Alerts(String key) {
    }
}
