package info.mcserver.alert;

import static info.mcserver.support.DbTime.fromDb;
import static info.mcserver.support.DbTime.toDb;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import info.mcserver.McsiProperties;
import info.mcserver.add.AttemptLimiter;
import info.mcserver.alert.AlertMessages.Target;
import info.mcserver.alert.DiscordClient.Outcome;
import info.mcserver.alert.DiscordClient.Result;
import info.mcserver.collector.CollectorService.RoundSummary;
import info.mcserver.owner.NotOwner;
import info.mcserver.owner.Rejected;
import info.mcserver.web.SiteQueries;

/**
 * 디스코드 장애 알림 (유료 서버, 인증된 주인이 설정).
 *
 * <p>장애는 서버 화면의 장애 기록과 같게 "연속 {@value SiteQueries#OUTAGE_MIN_CHECKS}회 이상 오프라인"이다.
 * 수집 회차가 저장된 뒤 1분 기록(snapshots)을 보고, 장애가 시작되면 한 번, 그 장애가 끝나면 한 번 보낸다.
 * 보낸 장애는 server_alerts.alerted_down_at 에 남겨 앱을 다시 시작해도 같은 장애를 두 번 알리지 않는다.
 * DB 에 먼저 표시하고 보내므로, 보내다 실패한 알림은 다시 보내지 않는다 (같은 글이 여러 번 가는 것보다 낫다).
 *
 * <p>모든 처리는 수집과 다른 스레드 하나에서 차례로 하고, 보내기는 서버마다 가상 스레드로 동시에 한다.
 * 그래서 디스코드가 느리거나 실패해도 수집 회차는 기다리지도 실패하지도 않는다.
 * 유료 기간이 끝난 서버, 디스코드에서 지워진 웹후크(404)로는 보내지 않는다.
 */
@Service
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    static final String STOP_GONE = "GONE";
    static final String STOP_KEY = "KEY";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AlertCrypto crypto;
    private final DiscordClient discord;
    private final AttemptLimiter testLimiter;
    private final TransactionTemplate tx;
    private final ZoneId zone;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("alerts").factory());

    public AlertService(JdbcClient jdbc, Clock clock, AlertCrypto crypto, DiscordClient discord,
                        @Qualifier("alertTestLimiter") AttemptLimiter testLimiter,
                        PlatformTransactionManager transactions, McsiProperties props) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.crypto = crypto;
        this.discord = discord;
        this.testLimiter = testLimiter;
        this.tx = new TransactionTemplate(transactions);
        this.zone = props.zone();
    }

    /** 암호 키가 설정돼 있어 알림 기능을 쓸 수 있는지 */
    public boolean available() {
        return crypto.configured();
    }

    // ---------------------------------------------------------------- 설정 화면

    /** 관리 화면에 보여 줄 상태. 주소는 끝 4글자만 */
    public Settings settings(long serverId) {
        if (!crypto.configured()) {
            return new Settings(false, false, null, null, null, null);
        }
        return row(serverId)
                .map(r -> {
                    String stopped = r.stopped();
                    if (stopped == null && crypto.decrypt(serverId, r.enc()).isEmpty()) {
                        stopped = STOP_KEY; // 키가 바뀜. 다음 회차에서 멈춤으로 기록된다
                    }
                    return new Settings(true, true, r.hint(), stopped, r.lastSentAt(), r.lastStatus());
                })
                .orElseGet(() -> new Settings(true, false, null, null, null, null));
    }

    /** 웹후크 주소 저장 (바꾸기). 멈춰 있던 알림도 다시 켜진다 */
    public void save(long memberId, long serverId, String rawUrl) throws Rejected {
        requireAvailable();
        DiscordWebhook hook = DiscordWebhook.parse(rawUrl);
        requirePremium(memberId, serverId);
        byte[] enc = crypto.encrypt(serverId, hook.url());
        tx.executeWithoutResult(status -> {
            lockAsOwner(memberId, serverId);
            // 켜져 있는 같은 주소를 다시 저장한 것이면 아무것도 바꾸지 않는다: 이미 알린 장애를 다시 알리지 않게
            boolean unchanged = jdbc.sql("""
                    SELECT webhook_enc FROM server_alerts
                    WHERE server_id = :s AND disabled_at IS NULL FOR UPDATE
                    """)
                    .param("s", serverId).query(byte[].class).optional()
                    .flatMap(old -> crypto.decrypt(serverId, old))
                    .filter(hook.url()::equals)
                    .isPresent();
            if (unchanged) {
                return;
            }
            // 다른 주소(또는 멈춘 알림)면 진행 중인 장애 표시도 지운다: 지금 장애 중이면 새 채널에도 장애 알림이 한 번 간다
            jdbc.sql("""
                    INSERT INTO server_alerts (server_id, webhook_enc, webhook_hint, updated_at)
                    VALUES (:s, :enc, :hint, :at)
                    ON DUPLICATE KEY UPDATE webhook_enc = VALUES(webhook_enc), webhook_hint = VALUES(webhook_hint),
                        alerted_down_at = NULL, disabled_at = NULL, disabled_reason = NULL,
                        last_sent_at = NULL, last_status = NULL, updated_at = VALUES(updated_at)
                    """)
                    .param("s", serverId).param("enc", enc).param("hint", hook.hint())
                    .param("at", toDb(clock.instant())).update();
        });
        log.info("alert webhook saved: server {} member {}", serverId, memberId);
    }

    /** 알림 끄기 (주소 삭제) */
    public void delete(long memberId, long serverId) {
        tx.executeWithoutResult(status -> {
            lockAsOwner(memberId, serverId);
            jdbc.sql("DELETE FROM server_alerts WHERE server_id = :s").param("s", serverId).update();
        });
        log.info("alert webhook deleted: server {} member {}", serverId, memberId);
    }

    /** 테스트 메시지를 지금 보내고 결과 문구를 돌려준다 */
    public String sendTest(long memberId, long serverId) throws Rejected {
        requireAvailable();
        Target target = requirePremium(memberId, serverId);
        AlertRow row = row(serverId).orElseThrow(() -> new Rejected("먼저 웹후크 주소를 저장해 주세요."));
        if (row.stopped() != null) {
            throw new Rejected("알림이 멈춰 있습니다. 새 웹후크 주소를 넣어 주세요.");
        }
        DiscordWebhook hook = webhook(serverId, row.enc())
                .orElseThrow(() -> new Rejected("저장된 주소를 읽을 수 없습니다. 주소를 다시 넣어 주세요."));
        if (!testLimiter.tryAcquireKey("member:" + memberId)) {
            throw new Rejected("테스트는 10분에 5번까지 보낼 수 있습니다. 잠시 후 다시 시도해 주세요.");
        }
        Result result = discord.send(hook, AlertMessages.test(target, clock.instant(), zone));
        record(serverId, row.enc(), result);
        return switch (result.outcome()) {
            case SENT -> "테스트 메시지를 보냈습니다. 디스코드 채널을 확인해 주세요.";
            case GONE -> throw new Rejected("디스코드에서 웹후크를 찾을 수 없어 알림을 멈췄습니다. 새 웹후크 주소를 넣어 주세요.");
            case RATE_LIMITED -> throw new Rejected("디스코드가 잠시 요청을 막았습니다. 잠시 후 다시 시도해 주세요.");
            case FAILED -> throw new Rejected("디스코드에 보내지 못했습니다. 잠시 후 다시 시도해 주세요.");
        };
    }

    // ---------------------------------------------------------------- 수집 회차

    /** 수집 회차 저장이 끝나면 (CollectorService 가 보냄). 여기서는 일을 넘기기만 하고 바로 돌아간다 */
    @EventListener
    public void roundSaved(RoundSummary round) {
        if (!crypto.configured()) {
            return;
        }
        try {
            worker.execute(this::processSafely);
        } catch (RejectedExecutionException e) {
            log.debug("alert worker stopped, skipping round");
        }
    }

    private void processSafely() {
        try {
            process();
        } catch (RuntimeException e) {
            log.error("alert round failed", e);
        }
    }

    /** 알림 대상 서버마다 장애 시작·끝을 확인하고 보낸다. 한 번에 하나만 돈다 (worker 스레드) */
    void process() {
        Instant now = clock.instant();
        // 유료가 끝났거나 숨긴 서버는 진행 중인 장애 표시를 지운다 (나중에 다시 유료가 됐을 때 지난 장애의 복구 알림이 가지 않게)
        jdbc.sql("""
                UPDATE server_alerts a JOIN servers s ON s.id = a.server_id
                SET a.alerted_down_at = NULL
                WHERE a.alerted_down_at IS NOT NULL
                  AND (s.premium_until IS NULL OR s.premium_until <= :now OR s.deleted_at IS NOT NULL)
                """)
                .param("now", toDb(now)).update();

        List<ActiveRow> rows = jdbc.sql("""
                SELECT a.server_id, a.webhook_enc, a.alerted_down_at, s.name, s.host, s.port
                FROM server_alerts a JOIN servers s ON s.id = a.server_id
                WHERE a.disabled_at IS NULL AND s.deleted_at IS NULL AND s.premium_until > :now
                """)
                .param("now", toDb(now))
                .query((rs, n) -> new ActiveRow(
                        new Target(rs.getLong("server_id"), nfc(rs.getString("name")), rs.getString("host"),
                                rs.getInt("port")),
                        rs.getBytes("webhook_enc"),
                        fromDb(rs.getObject("alerted_down_at", LocalDateTime.class))))
                .list();

        List<Send> sends = new ArrayList<>();
        for (ActiveRow row : rows) {
            Optional<DiscordWebhook> hook = webhook(row.target().id(), row.enc());
            if (hook.isEmpty()) {
                stop(row.target().id(), row.enc(), STOP_KEY, null);
                log.warn("alert webhook unreadable (key changed?): server {}", row.target().id());
                continue;
            }
            check(row).ifPresent(message -> sends.add(new Send(row, hook.get(), message)));
        }
        if (sends.isEmpty()) {
            return;
        }
        try (var senders = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Send s : sends) {
                senders.execute(() -> {
                    Result result = discord.send(s.hook(), s.message());
                    record(s.row().target().id(), s.row().enc(), result);
                    log.info("alert sent: server {} -> {} ({})", s.row().target().id(), result.outcome(),
                            result.status());
                });
            }
        }
    }

    /**
     * 이번에 보낼 글. 장애 시작이면 DB 에 그 장애를 표시하고, 끝났으면 표시를 지운다.
     * 표시를 바꾼 경우에만 글을 돌려준다 (같은 장애를 두 번 보내지 않음).
     */
    private Optional<String> check(ActiveRow row) {
        long id = row.target().id();
        List<Snap> last = jdbc.sql("""
                SELECT checked_at, online FROM snapshots WHERE server_id = :id ORDER BY checked_at DESC LIMIT :n
                """)
                .param("id", id).param("n", SiteQueries.OUTAGE_MIN_CHECKS)
                .query((rs, n) -> new Snap(fromDb(rs.getObject("checked_at", LocalDateTime.class)),
                        rs.getBoolean("online")))
                .list();
        if (last.isEmpty()) {
            return Optional.empty();
        }
        Instant alerted = row.alertedDownAt();
        if (last.getFirst().online()) {
            if (alerted == null) {
                return Optional.empty();
            }
            // 다시 응답한 첫 확인 (회차를 건너뛰었어도 정확하게)
            Instant back = instant("""
                    SELECT MIN(checked_at) FROM snapshots WHERE server_id = :id AND online AND checked_at > :start
                    """, id, alerted).orElse(last.getFirst().at());
            int claimed = jdbc.sql("""
                    UPDATE server_alerts SET alerted_down_at = NULL WHERE server_id = :id AND alerted_down_at = :start
                    """)
                    .param("id", id).param("start", toDb(alerted)).update();
            return claimed == 1
                    ? Optional.of(AlertMessages.up(row.target(), Duration.between(alerted, back), back, zone))
                    : Optional.empty();
        }
        boolean outage = last.size() >= SiteQueries.OUTAGE_MIN_CHECKS && last.stream().noneMatch(Snap::online);
        if (alerted != null || !outage) {
            return Optional.empty();
        }
        // 장애 시작 = 마지막 온라인 확인 다음의 첫 오프라인 확인
        Instant start = instant("""
                SELECT MIN(checked_at) FROM snapshots
                WHERE server_id = :id AND NOT online
                  AND checked_at > COALESCE(
                      (SELECT MAX(checked_at) FROM snapshots WHERE server_id = :id AND online AND checked_at < :start),
                      '1000-01-01')
                """, id, last.getFirst().at()).orElse(last.getLast().at());
        int claimed = jdbc.sql("""
                UPDATE server_alerts SET alerted_down_at = :start WHERE server_id = :id AND alerted_down_at IS NULL
                """)
                .param("id", id).param("start", toDb(start)).update();
        return claimed == 1 ? Optional.of(AlertMessages.down(row.target(), start, zone)) : Optional.empty();
    }

    private Optional<Instant> instant(String sql, long id, Instant start) {
        return jdbc.sql(sql).param("id", id).param("start", toDb(start))
                .query((rs, n) -> Optional.ofNullable(fromDb(rs.getObject(1, LocalDateTime.class))))
                .list().stream().flatMap(Optional::stream).findFirst();
    }

    /** 보낸 결과 기록. 그사이 주소가 바뀌었으면 (암호문이 다르면) 새 주소의 상태는 건드리지 않는다 */
    private void record(long serverId, byte[] enc, Result result) {
        if (result.outcome() == Outcome.GONE) {
            stop(serverId, enc, STOP_GONE, result.status());
            return;
        }
        jdbc.sql("""
                UPDATE server_alerts SET last_sent_at = :at, last_status = :status
                WHERE server_id = :s AND webhook_enc = :enc
                """)
                .param("at", toDb(clock.instant())).param("status", result.status())
                .param("s", serverId).param("enc", enc).update();
    }

    private void stop(long serverId, byte[] enc, String reason, Integer status) {
        Instant now = clock.instant();
        jdbc.sql("""
                UPDATE server_alerts SET disabled_at = :at, disabled_reason = :reason,
                    last_sent_at = COALESCE(:sent, last_sent_at), last_status = COALESCE(:status, last_status)
                WHERE server_id = :s AND webhook_enc = :enc
                """)
                .param("at", toDb(now)).param("reason", reason)
                .param("sent", status == null ? null : toDb(now)).param("status", status)
                .param("s", serverId).param("enc", enc).update();
        log.info("alert webhook stopped: server {} ({})", serverId, reason);
    }

    // ---------------------------------------------------------------- 공통

    private Optional<AlertRow> row(long serverId) {
        return jdbc.sql("""
                SELECT webhook_enc, webhook_hint, disabled_reason, disabled_at, last_sent_at, last_status
                FROM server_alerts WHERE server_id = :s
                """)
                .param("s", serverId)
                .query((rs, n) -> new AlertRow(rs.getBytes("webhook_enc"), rs.getString("webhook_hint"),
                        rs.getObject("disabled_at") == null ? null : rs.getString("disabled_reason"),
                        fromDb(rs.getObject("last_sent_at", LocalDateTime.class)),
                        rs.getObject("last_status", Integer.class)))
                .optional();
    }

    /** 저장된 주소를 풀어 다시 검사한다. 키가 바뀌었으면 비어 있다 */
    private Optional<DiscordWebhook> webhook(long serverId, byte[] enc) {
        return crypto.decrypt(serverId, enc).flatMap(url -> {
            try {
                return Optional.of(DiscordWebhook.parse(url));
            } catch (Rejected e) {
                return Optional.empty();
            }
        });
    }

    private void requireAvailable() throws Rejected {
        if (!crypto.configured()) {
            throw new Rejected("디스코드 알림은 지금 쓸 수 없습니다.");
        }
    }

    /** 이 회원이 주인인 유료 서버. 주인이 아니면 404, 유료가 아니면 거절 */
    private Target requirePremium(long memberId, long serverId) throws Rejected {
        Optional<OwnedRow> owned = jdbc.sql("""
                SELECT s.id, s.name, s.host, s.port, s.premium_until > :now AS premium
                FROM server_owners o JOIN servers s ON s.id = o.server_id
                WHERE o.server_id = :s AND o.user_id = :u AND s.deleted_at IS NULL
                """)
                .param("s", serverId).param("u", memberId).param("now", toDb(clock.instant()))
                .query((rs, n) -> new OwnedRow(
                        new Target(rs.getLong("id"), nfc(rs.getString("name")), rs.getString("host"), rs.getInt("port")),
                        rs.getBoolean("premium")))
                .optional();
        OwnedRow row = owned.orElseThrow(NotOwner::new);
        if (!row.premium()) {
            throw new Rejected("디스코드 알림은 유료 서버만 쓸 수 있습니다.");
        }
        return row.target();
    }

    /** 트랜잭션 안에서: 이 회원이 주인인지 확인하고 주인 줄을 잠근다 */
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

    /** 테스트용: 넘겨 둔 회차 처리가 모두 끝날 때까지 기다린다 */
    void awaitIdle() throws Exception {
        worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
    }

    @jakarta.annotation.PreDestroy
    void shutdown() throws InterruptedException {
        worker.shutdown();
        if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
            worker.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- 타입

    /**
     * 관리 화면의 알림 상태.
     *
     * @param available  암호 키가 있어 기능을 쓸 수 있음
     * @param saved      저장된 웹후크가 있음
     * @param hint       주소 끝 4글자
     * @param stopped    멈춘 이유 (GONE, KEY), 켜져 있으면 null
     * @param lastStatus 마지막 응답 코드 (0: 연결 실패)
     */
    public record Settings(boolean available, boolean saved, String hint, String stopped, Instant lastSentAt,
                           Integer lastStatus) {

        public boolean active() {
            return saved && stopped == null;
        }

        public boolean gone() {
            return STOP_GONE.equals(stopped);
        }

        public boolean keyChanged() {
            return STOP_KEY.equals(stopped);
        }

        /** "성공" / "실패 (응답 500)" / "실패 (연결 안 됨)", 보낸 적 없으면 null */
        public String lastResult() {
            if (lastStatus == null) {
                return null;
            }
            if (lastStatus >= 200 && lastStatus < 300) {
                return "성공";
            }
            return lastStatus == 0 ? "실패 (연결 안 됨)" : "실패 (응답 " + lastStatus + ")";
        }
    }

    private record AlertRow(byte[] enc, String hint, String stopped, Instant lastSentAt, Integer lastStatus) {
    }

    private record ActiveRow(Target target, byte[] enc, Instant alertedDownAt) {
    }

    private record OwnedRow(Target target, boolean premium) {
    }

    private record Snap(Instant at, boolean online) {
    }

    private record Send(ActiveRow row, DiscordWebhook hook, String message) {
    }
}
