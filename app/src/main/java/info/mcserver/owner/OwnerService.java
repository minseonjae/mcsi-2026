package info.mcserver.owner;

import static info.mcserver.support.DbTime.fromDb;
import static info.mcserver.support.DbTime.toDb;

import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import info.mcserver.add.AttemptLimiter;
import info.mcserver.ping.MinecraftPinger;
import info.mcserver.ping.PingResult;

/**
 * 서버 주인 인증과 주인이 쓰는 서버 소개(소개글·링크·배너).
 *
 * <p>인증: 회원이 받은 코드(mcsi-XXXXXX)를 서버 MOTD 에 넣고 확인을 누르면 그 자리에서 서버에 접속해
 * MOTD 에 코드가 있는지 본다. 접속은 수집기와 같은 MinecraftPinger 로 하므로 SRV 와 내부망 차단 규칙도 같다.
 * 서버 하나에 주인은 한 명이고, 다른 회원이 새로 인증하면 주인이 바뀐다. 이때 이전 주인이 쓴 소개·링크·배너는
 * 함께 지워진다 (DB 의 FK 로 주인 줄에 묶여 있음). 주인 탈퇴, 관리자 해제도 마찬가지.
 */
@Service
public class OwnerService {

    private static final Logger log = LoggerFactory.getLogger(OwnerService.class);

    static final Duration CODE_TTL = Duration.ofHours(24);
    static final String CODE_PREFIX = "mcsi-";
    static final int CODE_CHARS = 6;
    private static final char[] BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();
    /** § 색·서식 코드 (16진수 색 §x§r§r... 도 한 글자씩 지워짐) */
    private static final Pattern FORMAT_CODE = Pattern.compile("§.?", Pattern.DOTALL);
    /** 배너를 동시에 처리하는 수. 큰 이미지 여러 장이 한꺼번에 메모리를 쓰지 않도록 */
    static final int IMAGE_SLOTS = 2;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final MinecraftPinger pinger;
    private final AttemptLimiter limiter;
    private final SecureRandom random = new SecureRandom();
    private final Semaphore imageSlots = new Semaphore(IMAGE_SLOTS);

    public OwnerService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactions, MinecraftPinger pinger,
                        @Qualifier("ownerVerifyLimiter") AttemptLimiter limiter) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        this.pinger = pinger;
        this.limiter = limiter;
    }

    // ---------------------------------------------------------------- 인증

    /** 삭제되지 않은 서버 */
    public Optional<Target> server(long serverId) {
        return jdbc.sql("""
                SELECT id, name, host, port, premium_until FROM servers WHERE id = :id AND deleted_at IS NULL
                """)
                .param("id", serverId)
                .query((rs, n) -> {
                    Instant until = fromDb(rs.getObject("premium_until", LocalDateTime.class));
                    return new Target(rs.getLong("id"), nfc(rs.getString("name")), rs.getString("host"),
                            rs.getInt("port"), until != null && until.isAfter(clock.instant()));
                })
                .optional();
    }

    public Optional<Owner> owner(long serverId) {
        return jdbc.sql("SELECT user_id, verified_at FROM server_owners WHERE server_id = :s")
                .param("s", serverId)
                .query((rs, n) -> new Owner(rs.getLong("user_id"),
                        fromDb(rs.getObject("verified_at", LocalDateTime.class))))
                .optional();
    }

    public boolean isOwner(long memberId, long serverId) {
        return owner(serverId).map(o -> o.memberId() == memberId).orElse(false);
    }

    /** 이 회원의 아직 유효한 코드. 없거나 만료됐으면 새로 만든다 (회원·서버마다 하나) */
    public Code code(long memberId, long serverId) {
        Instant now = clock.instant();
        // 유효한 코드가 있으면 그대로 두고, 없거나 만료됐을 때만 새 값으로 바꾼다.
        // 오른쪽 expires_at 은 아직 바뀌기 전 값 (code 를 먼저 계산함)
        jdbc.sql("""
                INSERT INTO owner_codes (user_id, server_id, code, expires_at) VALUES (:u, :s, :code, :exp)
                ON DUPLICATE KEY UPDATE code = IF(expires_at > :now, code, VALUES(code)),
                                        expires_at = IF(expires_at > :now, expires_at, VALUES(expires_at))
                """)
                .param("u", memberId).param("s", serverId).param("code", newCode())
                .param("exp", toDb(now.plus(CODE_TTL))).param("now", toDb(now))
                .update();
        return activeCode(memberId, serverId).orElseThrow();
    }

    private Optional<Code> activeCode(long memberId, long serverId) {
        return jdbc.sql("""
                SELECT code, expires_at FROM owner_codes WHERE user_id = :u AND server_id = :s AND expires_at > :now
                """)
                .param("u", memberId).param("s", serverId).param("now", toDb(clock.instant()))
                .query((rs, n) -> new Code(rs.getString("code"), fromDb(rs.getObject("expires_at", LocalDateTime.class))))
                .optional();
    }

    String newCode() {
        var sb = new StringBuilder(CODE_PREFIX);
        for (int i = 0; i < CODE_CHARS; i++) {
            sb.append(BASE32[random.nextInt(BASE32.length)]);
        }
        return sb.toString();
    }

    /**
     * 지금 서버에 접속해 MOTD 에 코드가 있는지 확인하고, 있으면 이 회원을 주인으로 기록한다.
     *
     * @return 이전 주인 회원 번호 (없었거나 같은 회원이면 null)
     */
    public Long verify(long memberId, long serverId) throws Rejected {
        Target server = server(serverId).orElseThrow(NotOwner::new);
        if (!limiter.tryAcquireKey("member:" + memberId)) {
            throw new Rejected("확인 횟수가 너무 많습니다. 1시간 뒤에 다시 시도해 주세요.");
        }
        Code code = activeCode(memberId, serverId)
                .orElseThrow(() -> new Rejected("인증 코드가 만료되었습니다. 새 코드를 MOTD에 넣고 다시 확인해 주세요."));
        PingResult ping = pinger.ping(server.host(), server.port());
        if (!ping.online()) {
            throw new Rejected("서버에 접속할 수 없습니다. 서버가 켜져 있는지 확인해 주세요.");
        }
        if (!containsCode(ping.motd(), code.code())) {
            throw new Rejected("MOTD에서 인증 코드를 찾지 못했습니다. 코드를 넣은 MOTD가 서버에 적용됐는지 확인해 주세요.");
        }
        Long previous = tx.execute(status -> {
            // 서버 줄을 잠가 같은 서버의 동시 인증을 차례로 처리한다
            boolean exists = jdbc.sql("SELECT id FROM servers WHERE id = :s AND deleted_at IS NULL FOR UPDATE")
                    .param("s", serverId).query(Long.class).optional().isPresent();
            if (!exists) {
                throw new NotOwner();
            }
            Instant now = clock.instant();
            Long before = jdbc.sql("SELECT user_id FROM server_owners WHERE server_id = :s")
                    .param("s", serverId).query(Long.class).optional().orElse(null);
            if (before != null && before == memberId) {
                jdbc.sql("UPDATE server_owners SET verified_at = :at WHERE server_id = :s")
                        .param("at", toDb(now)).param("s", serverId).update();
            } else {
                // 줄을 지우면 이전 주인의 소개·링크·배너도 FK 로 함께 지워진다
                jdbc.sql("DELETE FROM server_owners WHERE server_id = :s").param("s", serverId).update();
                jdbc.sql("INSERT INTO server_owners (server_id, user_id, verified_at) VALUES (:s, :u, :at)")
                        .param("s", serverId).param("u", memberId).param("at", toDb(now)).update();
            }
            jdbc.sql("DELETE FROM owner_codes WHERE server_id = :s AND user_id = :u")
                    .param("s", serverId).param("u", memberId).update();
            return before != null && before != memberId ? before : null;
        });
        if (previous != null) {
            log.info("owner replaced: server {} member {} -> {}", serverId, previous, memberId);
        } else {
            log.info("owner verified: server {} member {}", serverId, memberId);
        }
        return previous;
    }

    /** 색·서식 코드를 뺀 MOTD 글자에 코드가 있는지 (대소문자 무시) */
    static boolean containsCode(String motd, String code) {
        if (motd == null || code == null || code.isEmpty()) {
            return false;
        }
        String plain = FORMAT_CODE.matcher(motd).replaceAll("").toLowerCase(Locale.ROOT);
        return plain.contains(code.toLowerCase(Locale.ROOT));
    }

    /** 주인 그만두기. 소개·링크·배너도 함께 지워진다 */
    public void release(long memberId, long serverId) {
        int n = jdbc.sql("DELETE FROM server_owners WHERE server_id = :s AND user_id = :u")
                .param("s", serverId).param("u", memberId).update();
        if (n == 0) {
            throw new NotOwner();
        }
        log.info("owner released: server {} member {}", serverId, memberId);
    }

    /** 만료된 코드 정리 */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
    public void cleanupCodes() {
        jdbc.sql("DELETE FROM owner_codes WHERE expires_at <= :now").param("now", toDb(clock.instant())).update();
    }

    // ---------------------------------------------------------------- 소개

    /** 내 정보 화면의 "내 서버" */
    public List<OwnedServer> ownedServers(long memberId) {
        return jdbc.sql("""
                SELECT s.id, s.name, o.verified_at
                FROM server_owners o JOIN servers s ON s.id = o.server_id
                WHERE o.user_id = :u AND s.deleted_at IS NULL
                ORDER BY s.name
                """)
                .param("u", memberId)
                .query((rs, n) -> new OwnedServer(rs.getLong("id"), nfc(rs.getString("name")),
                        fromDb(rs.getObject("verified_at", LocalDateTime.class))))
                .list();
    }

    /** 서버 화면의 소개. 주인이 없으면 비어 있다 */
    public Optional<Intro> intro(long serverId) {
        return owner(serverId).map(owner -> {
            String text = jdbc.sql("SELECT intro FROM server_profiles WHERE server_id = :s")
                    .param("s", serverId).query(String.class).optional().orElse("");
            return new Intro(owner.memberId(), owner.verifiedAt(), text, links(serverId), banner(serverId));
        });
    }

    private List<ServerLink> links(long serverId) {
        return jdbc.sql("SELECT kind, url FROM server_links WHERE server_id = :s ORDER BY position")
                .param("s", serverId)
                .query((rs, n) -> {
                    String url = rs.getString("url");
                    return LinkKind.of(rs.getString("kind")).map(k -> new ServerLink(k, url)).orElse(null);
                })
                .list().stream().filter(java.util.Objects::nonNull).toList();
    }

    private Banner banner(long serverId) {
        return jdbc.sql("SELECT id, width, height FROM server_banners WHERE server_id = :s")
                .param("s", serverId)
                .query((rs, n) -> new Banner(rs.getLong("id"), rs.getInt("width"), rs.getInt("height")))
                .optional().orElse(null);
    }

    /** 소개글과 링크를 한꺼번에 저장 (링크는 통째로 바꿈) */
    public void saveProfile(long memberId, long serverId, String rawIntro, List<String> kinds, List<String> urls)
            throws Rejected {
        String intro = ProfileInput.intro(rawIntro);
        List<ServerLink> links = ProfileInput.links(kinds, urls);
        tx.executeWithoutResult(status -> {
            lockAsOwner(memberId, serverId);
            jdbc.sql("""
                    INSERT INTO server_profiles (server_id, intro, updated_at) VALUES (:s, :intro, :at)
                    ON DUPLICATE KEY UPDATE intro = VALUES(intro), updated_at = VALUES(updated_at)
                    """)
                    .param("s", serverId).param("intro", intro).param("at", toDb(clock.instant())).update();
            jdbc.sql("DELETE FROM server_links WHERE server_id = :s").param("s", serverId).update();
            for (int i = 0; i < links.size(); i++) {
                jdbc.sql("INSERT INTO server_links (server_id, position, kind, url) VALUES (:s, :p, :k, :url)")
                        .param("s", serverId).param("p", i).param("k", links.get(i).kind().key())
                        .param("url", links.get(i).url()).update();
            }
        });
        log.info("owner profile saved: server {} member {} (intro {} chars, {} links)",
                serverId, memberId, intro.length(), links.size());
    }

    /** 배너 올리기 (유료 서버만). 이전 배너는 지우고 새 id 로 넣는다 */
    public void saveBanner(long memberId, long serverId, byte[] data) throws Rejected {
        Target server = server(serverId).orElseThrow(NotOwner::new);
        if (!isOwner(memberId, serverId)) {
            throw new NotOwner();
        }
        if (!server.premium()) {
            throw new Rejected("배너는 유료 서버만 올릴 수 있습니다.");
        }
        BannerImage.Png png = processImage(data);
        tx.executeWithoutResult(status -> {
            lockAsOwner(memberId, serverId);
            jdbc.sql("DELETE FROM server_banners WHERE server_id = :s").param("s", serverId).update();
            jdbc.sql("""
                    INSERT INTO server_banners (server_id, png, width, height, etag, created_at)
                    VALUES (:s, :png, :w, :h, :etag, :at)
                    """)
                    .param("s", serverId).param("png", png.bytes()).param("w", png.width()).param("h", png.height())
                    .param("etag", png.etag()).param("at", toDb(clock.instant())).update();
        });
        log.info("owner banner saved: server {} member {} ({}x{}, {} bytes)",
                serverId, memberId, png.width(), png.height(), png.bytes().length);
    }

    private BannerImage.Png processImage(byte[] data) throws Rejected {
        boolean acquired;
        try {
            acquired = imageSlots.tryAcquire(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            throw new Rejected("이미지를 처리하는 중입니다. 잠시 후 다시 시도해 주세요.");
        }
        try {
            return BannerImage.process(data);
        } finally {
            imageSlots.release();
        }
    }

    public void deleteBanner(long memberId, long serverId) {
        tx.executeWithoutResult(status -> {
            lockAsOwner(memberId, serverId);
            jdbc.sql("DELETE FROM server_banners WHERE server_id = :s").param("s", serverId).update();
        });
        log.info("owner banner deleted: server {} member {}", serverId, memberId);
    }

    /** 배너 파일. 삭제된 서버의 배너는 내보내지 않는다 */
    public Optional<BannerFile> bannerFile(long bannerId) {
        return jdbc.sql("""
                SELECT b.png, b.etag FROM server_banners b JOIN servers s ON s.id = b.server_id
                WHERE b.id = :id AND s.deleted_at IS NULL
                """)
                .param("id", bannerId)
                .query((rs, n) -> new BannerFile(rs.getBytes("png"), rs.getString("etag")))
                .optional();
    }

    /** 트랜잭션 안에서: 이 회원이 주인인지 확인하고 주인 줄을 잠근다 (그사이 주인이 바뀌지 않게) */
    private void lockAsOwner(long memberId, long serverId) {
        Optional<Long> owner = jdbc.sql("""
                SELECT o.user_id FROM server_owners o JOIN servers s ON s.id = o.server_id
                WHERE o.server_id = :s AND s.deleted_at IS NULL FOR UPDATE
                """)
                .param("s", serverId).query(Long.class).optional();
        if (owner.isEmpty() || owner.get() != memberId) {
            throw new NotOwner();
        }
    }

    private static String nfc(String s) {
        return s == null ? null : Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    // ---------------------------------------------------------------- 타입

    public record Target(long id, String name, String host, int port, boolean premium) {
        public String address() {
            return info.mcserver.web.ServerView.displayAddress(host, port);
        }
    }

    public record Owner(long memberId, Instant verifiedAt) {
    }

    public record Code(String code, Instant expiresAt) {
    }

    public record OwnedServer(long id, String name, Instant verifiedAt) {
    }

    public record Banner(long id, int width, int height) {
    }

    public record BannerFile(byte[] png, String etag) {
    }

    /**
     * 서버 화면의 소개.
     *
     * @param ownerId 화면에서 "내 서버인지" 비교할 때만 쓰고 내보내지 않는다
     */
    public record Intro(long ownerId, Instant verifiedAt, String text, List<ServerLink> links, Banner banner) {

        public boolean ownedBy(Long memberId) {
            return memberId != null && memberId == ownerId;
        }

        /** 배너는 유료 기간에만 보인다 (기간이 끝나도 지우지는 않음) */
        public Banner shownBanner(boolean premium) {
            return premium ? banner : null;
        }

        /** 보여 줄 내용이 있는지 (없으면 "인증된 주인" 표시만) */
        public boolean hasContent(boolean premium) {
            return !text.isEmpty() || !links.isEmpty() || shownBanner(premium) != null;
        }
    }
}
