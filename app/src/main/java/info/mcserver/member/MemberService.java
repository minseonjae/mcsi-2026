package info.mcserver.member;

import static info.mcserver.support.DbTime.fromDb;
import static info.mcserver.support.DbTime.toDb;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 로그인 처리와 회원 정보. 처음 로그인하면 회원이 만들어진다.
 *
 * <p>구글은 openid 범위만 요청하므로 ID 토큰의 sub(계정 고유번호)만 쓴다.
 * 구글 프로필 이름은 받지도 저장하지도 않고, 별명은 "Google 회원"으로 둔다.
 */
@Service
public class MemberService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    static final int MAX_SUBJECT = 255;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate tx;

    public MemberService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 로그인 서비스에서 받은 계정 고유번호로 회원을 찾거나 만든다 */
    @Override
    public OidcUser loadUser(OidcUserRequest request) throws OAuth2AuthenticationException {
        String provider = request.getClientRegistration().getRegistrationId();
        String subject = request.getIdToken() == null ? null : request.getIdToken().getSubject();
        if (!LoginProviders.GOOGLE.equals(provider) || subject == null || subject.isBlank()
                || subject.length() > MAX_SUBJECT) {
            // 메시지에도 오류 코드를 넣어 로그에서 원인을 알 수 있게 한다
            throw new OAuth2AuthenticationException(new OAuth2Error("invalid_user_info"),
                    "invalid_user_info: 계정 고유번호가 없거나 올바르지 않음");
        }
        return login(provider, subject);
    }

    /**
     * 처음이면 가입, 아니면 마지막 로그인 시각만 갱신. 한 트랜잭션으로 처리한다.
     * 같은 계정이 동시에 처음 로그인해서 연결이 겹치면(중복 키, 교착) 한 번 더 시도해 먼저 만들어진 회원을 쓴다.
     */
    public Member login(String provider, String subject) {
        try {
            return tx.execute(status -> loginInTx(provider, subject));
        } catch (DuplicateKeyException | PessimisticLockingFailureException e) {
            return tx.execute(status -> loginInTx(provider, subject));
        }
    }

    private Member loginInTx(String provider, String subject) {
        LocalDateTime now = toDb(clock.instant());
        String name = defaultNickname(provider);
        Optional<Long> existing = jdbc.sql("""
                SELECT user_id FROM user_logins WHERE provider = :p AND subject = :s FOR UPDATE
                """)
                .param("p", provider).param("s", subject)
                .query(Long.class).optional();
        long userId;
        if (existing.isPresent()) {
            userId = existing.get();
            jdbc.sql("UPDATE users SET nickname = :n, last_login_at = :now WHERE id = :id")
                    .param("n", name).param("now", now).param("id", userId).update();
        } else {
            var key = new GeneratedKeyHolder();
            jdbc.sql("INSERT INTO users (nickname, created_at, last_login_at) VALUES (:n, :now, :now)")
                    .param("n", name).param("now", now).update(key);
            userId = key.getKeyAs(Number.class).longValue();
            jdbc.sql("""
                    INSERT INTO user_logins (provider, subject, user_id, created_at) VALUES (:p, :s, :id, :now)
                    """)
                    .param("p", provider).param("s", subject).param("id", userId).param("now", now).update();
        }
        return new Member(userId, name, provider);
    }

    public Optional<Account> account(long userId) {
        return jdbc.sql("SELECT nickname, created_at, last_login_at FROM users WHERE id = :id")
                .param("id", userId)
                .query((rs, n) -> new Account(rs.getString("nickname"),
                        fromDb(rs.getObject("created_at", LocalDateTime.class)),
                        fromDb(rs.getObject("last_login_at", LocalDateTime.class))))
                .optional();
    }

    /** 회원 탈퇴: 회원과 로그인 연결을 바로 지운다 (연결은 FK 로 함께 지워짐) */
    public void delete(long userId) {
        jdbc.sql("DELETE FROM users WHERE id = :id").param("id", userId).update();
    }

    /** 로그인 서비스의 프로필 이름은 실명인 경우가 많아 쓰지 않는다 */
    static String defaultNickname(String provider) {
        return LoginProviders.label(provider) + " 회원";
    }

    public record Account(String nickname, Instant createdAt, Instant lastLoginAt) {
    }
}
