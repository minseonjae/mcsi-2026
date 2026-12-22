package info.mcserver.admin;

import static info.mcserver.support.DbTime.fromDb;
import static info.mcserver.support.DbTime.toDb;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import info.mcserver.McsiProperties;
import info.mcserver.web.SiteCache;
import info.mcserver.web.visitor.VisitorCounter;
import jakarta.servlet.http.HttpServletResponse;

/** 관리자: 서버 순위 제외(밴)·삭제·복구·유료 기간, 공지 관리. 바꾼 내용은 모두 로그에 남긴다 */
@Controller
@RequestMapping("/admin")
public class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class);
    static final int NOTICE_MAX = 500;
    /** 유료 기간은 최대 10년 뒤까지 */
    static final int PREMIUM_MAX_YEARS = 10;
    private static final String NOT_FOUND = "대상을 찾을 수 없습니다.";

    private final JdbcClient jdbc;
    private final SiteCache cache;
    private final Clock clock;
    private final VisitorCounter visitors;
    private final ZoneId zone;
    private final TransactionTemplate tx;

    public AdminController(JdbcClient jdbc, SiteCache cache, Clock clock, VisitorCounter visitors,
                           McsiProperties props, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.cache = cache;
        this.clock = clock;
        this.visitors = visitors;
        this.zone = props.zone();
    }

    @ModelAttribute
    void noStore(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    @GetMapping("/login")
    String login() {
        return "admin/login";
    }

    @GetMapping
    String index(Model model) {
        model.addAttribute("servers", jdbc.sql("""
                SELECT s.id, s.name, s.host, s.port, s.banned, s.created_at, s.deleted_at, s.premium_until,
                       st.online, st.players, st.last_checked_at, o.user_id AS owner_id, o.verified_at
                FROM servers s LEFT JOIN server_status st ON st.server_id = s.id
                LEFT JOIN server_owners o ON o.server_id = s.id
                ORDER BY s.deleted_at IS NOT NULL, s.id
                """)
                .query((rs, n) -> new ServerRow(rs.getLong("id"), rs.getString("name"), rs.getString("host"),
                        rs.getInt("port"), rs.getBoolean("banned"),
                        fromDb(rs.getObject("created_at", LocalDateTime.class)),
                        fromDb(rs.getObject("deleted_at", LocalDateTime.class)),
                        rs.getBoolean("online"), (Integer) rs.getObject("players"),
                        premiumDate(fromDb(rs.getObject("premium_until", LocalDateTime.class))),
                        rs.getObject("owner_id", Long.class),
                        fromDb(rs.getObject("verified_at", LocalDateTime.class))))
                .list());
        model.addAttribute("notices", jdbc.sql("""
                SELECT id, message, active, created_at FROM notices ORDER BY id DESC
                """)
                .query((rs, n) -> new NoticeRow(rs.getLong("id"), rs.getString("message"), rs.getBoolean("active"),
                        fromDb(rs.getObject("created_at", LocalDateTime.class))))
                .list());
        model.addAttribute("noticeMax", NOTICE_MAX);
        model.addAttribute("today", LocalDate.ofInstant(clock.instant(), zone));
        // 방문자 수는 공개 화면에서 빼고 여기서만 본다
        model.addAttribute("visitorsToday", visitors.today());
        model.addAttribute("visitorsTotal", visitors.total());
        model.addAttribute("visitorDays", jdbc.sql("""
                SELECT visit_date, visitors FROM visitor_daily ORDER BY visit_date DESC LIMIT 14
                """)
                .query((rs, n) -> new VisitorDay(rs.getObject("visit_date", java.time.LocalDate.class),
                        rs.getInt("visitors")))
                .list());
        return "admin/index";
    }

    // ---------------------------------------------------------------- 서버

    // 바뀐 줄 수(rows)는 MariaDB 드라이버 기본값(useAffectedRows=false)이라 "찾은 줄 수"다.
    // 그래서 이미 같은 값이어도 1 이고, 0 이면 그런 서버(공지)가 없다는 뜻이다.

    /**
     * 순위 제외(밴)는 전체 합계에서도 빠진다. 이미 쌓인 전체 기록(global_snapshots)도
     * 남아 있는 1분 기록(snapshots, 30일 보관)으로 이 서버 몫을 빼거나(밴) 다시 더한다(해제).
     * 1분 기록이 없는 30일 이전 전체 기록은 고칠 수 없어서 그대로 둔다.
     * 값이 실제로 바뀔 때만 고친다 (같은 요청을 두 번 보내도 두 번 빼지 않도록).
     */
    @PostMapping("/servers/{id}/ban")
    String ban(@PathVariable long id, @RequestParam boolean banned, RedirectAttributes ra) {
        Integer adjusted = tx.execute(status -> {
            var current = jdbc.sql("SELECT banned FROM servers WHERE id = :id FOR UPDATE")
                    .param("id", id).query(Boolean.class).optional();
            if (current.isEmpty()) {
                return null;
            }
            if (current.get() == banned) {
                return 0;
            }
            update("UPDATE servers SET banned = :v WHERE id = :id", id, banned);
            return jdbc.sql("""
                    UPDATE global_snapshots g
                        JOIN snapshots s ON s.checked_at = g.checked_at AND s.server_id = :id AND s.online
                    SET g.total_players = GREATEST(0, g.total_players + :sign * COALESCE(s.players, 0)),
                        g.online_servers = GREATEST(0, g.online_servers + :sign)
                    """)
                    .param("id", id).param("sign", banned ? -1 : 1).update();
        });
        log.info("admin: server {} banned={} (global rows adjusted={})", id, banned, adjusted);
        return done(ra, adjusted == null ? NOT_FOUND
                : banned ? "순위에서 제외했습니다. (전체 기록은 최근 30일만 다시 계산, 그 이전은 그대로)"
                : "순위에 다시 포함했습니다. (전체 기록은 최근 30일만 다시 계산, 그 이전은 그대로)");
    }

    /** 삭제는 숨김 처리(복구 가능). 수집과 화면에서 빠진다 */
    @PostMapping("/servers/{id}/delete")
    String delete(@PathVariable long id, RedirectAttributes ra) {
        int n = jdbc.sql("UPDATE servers SET deleted_at = :at WHERE id = :id AND deleted_at IS NULL")
                .param("at", toDb(clock.instant())).param("id", id).update();
        log.info("admin: server {} deleted (rows={})", id, n);
        return done(ra, n == 0 ? NOT_FOUND : "삭제했습니다. (복구 가능)");
    }

    @PostMapping("/servers/{id}/restore")
    String restore(@PathVariable long id, RedirectAttributes ra) {
        int n = jdbc.sql("UPDATE servers SET deleted_at = NULL WHERE id = :id").param("id", id).update();
        log.info("admin: server {} restored (rows={})", id, n);
        return done(ra, n == 0 ? NOT_FOUND : "복구했습니다.");
    }

    /** 완전 삭제: 삭제된 서버만, 확인 체크가 있을 때만. 기록까지 모두 지워지고 같은 이름·주소로 다시 등록할 수 있게 된다 */
    @PostMapping("/servers/{id}/purge")
    String purge(@PathVariable long id, @RequestParam(defaultValue = "false") boolean confirm,
                 RedirectAttributes ra) {
        if (!confirm) {
            return done(ra, "완전 삭제하려면 확인에 체크해 주세요.");
        }
        int n = jdbc.sql("DELETE FROM servers WHERE id = :id AND deleted_at IS NOT NULL").param("id", id).update();
        log.info("admin: server {} purged (rows={})", id, n);
        return done(ra, n > 0 ? "완전히 삭제했습니다." : "먼저 삭제(숨김)한 서버만 완전 삭제할 수 있습니다.");
    }

    /**
     * 유료 기간 설정. 날짜(그날 끝까지, 한국 시각)를 넣으면 그때까지 유료, 비우면 해제.
     * 결제 기능이 생기기 전까지는 여기서만 정한다.
     */
    @PostMapping("/servers/{id}/premium")
    String premium(@PathVariable long id, @RequestParam(defaultValue = "") String until, RedirectAttributes ra) {
        Instant end = null;
        String raw = until.strip();
        if (!raw.isEmpty()) {
            LocalDate date;
            try {
                date = LocalDate.parse(raw);
            } catch (DateTimeParseException e) {
                return done(ra, "날짜 형식이 올바르지 않습니다. 예: 2027-01-31");
            }
            LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
            if (date.isBefore(today) || date.isAfter(today.plusYears(PREMIUM_MAX_YEARS))) {
                return done(ra, "유료 기간은 오늘부터 " + PREMIUM_MAX_YEARS + "년 안의 날짜로 정해 주세요.");
            }
            end = date.atTime(LocalTime.of(23, 59, 59)).atZone(zone).toInstant();
        }
        int n = jdbc.sql("UPDATE servers SET premium_until = :until WHERE id = :id AND deleted_at IS NULL")
                .param("until", toDb(end)).param("id", id).update();
        log.info("admin: server {} premium_until={} (rows={})", id, end, n);
        if (n == 0) {
            return done(ra, NOT_FOUND);
        }
        return done(ra, end == null ? "유료 기간을 해제했습니다." : "유료 기간을 " + raw + " 까지로 정했습니다.");
    }

    /** 서버 주인 해제. 주인이 쓴 소개·링크·배너도 함께 지워진다 (FK) */
    @PostMapping("/servers/{id}/owner/delete")
    String removeOwner(@PathVariable long id, RedirectAttributes ra) {
        int n = jdbc.sql("DELETE FROM server_owners WHERE server_id = :id").param("id", id).update();
        log.info("admin: server {} owner removed (rows={})", id, n);
        return done(ra, n == 0 ? "주인이 없는 서버입니다." : "주인을 해제했습니다. (소개·링크·배너도 지워짐)");
    }

    // ---------------------------------------------------------------- 공지

    @PostMapping("/notices")
    String addNotice(@RequestParam String message, RedirectAttributes ra) {
        String m = message.strip();
        if (m.isEmpty() || m.length() > NOTICE_MAX) {
            return done(ra, "공지는 1~" + NOTICE_MAX + "자로 입력해 주세요.");
        }
        var key = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO notices (message, active, created_at) VALUES (:m, TRUE, :at)")
                .param("m", m).param("at", toDb(clock.instant())).update(key);
        log.info("admin: notice {} added", key.getKey());
        return done(ra, "공지를 올렸습니다.");
    }

    @PostMapping("/notices/{id}/active")
    String toggleNotice(@PathVariable long id, @RequestParam boolean active, RedirectAttributes ra) {
        int n = update("UPDATE notices SET active = :v WHERE id = :id", id, active);
        log.info("admin: notice {} active={} (rows={})", id, active, n);
        return done(ra, n == 0 ? NOT_FOUND : active ? "공지를 켰습니다." : "공지를 껐습니다.");
    }

    @PostMapping("/notices/{id}/delete")
    String deleteNotice(@PathVariable long id, RedirectAttributes ra) {
        int n = jdbc.sql("DELETE FROM notices WHERE id = :id").param("id", id).update();
        log.info("admin: notice {} deleted (rows={})", id, n);
        return done(ra, n == 0 ? NOT_FOUND : "공지를 지웠습니다.");
    }

    // ---------------------------------------------------------------- 공통

    private int update(String sql, long id, boolean value) {
        return jdbc.sql(sql).param("v", value).param("id", id).update();
    }

    /** 저장된 유료 끝 시각을 화면용 날짜(한국)로 */
    private LocalDate premiumDate(Instant until) {
        return until == null ? null : until.atZone(zone).toLocalDate();
    }

    private String done(RedirectAttributes ra, String message) {
        cache.refresh();
        ra.addFlashAttribute("message", message);
        return "redirect:/admin";
    }

    public record ServerRow(long id, String name, String host, int port, boolean banned,
                            java.time.Instant createdAt, java.time.Instant deletedAt,
                            boolean online, Integer players, LocalDate premiumUntil,
                            Long ownerId, java.time.Instant ownerVerifiedAt) {
        public String address() {
            return info.mcserver.web.ServerView.displayAddress(host, port);
        }

        public boolean deleted() {
            return deletedAt != null;
        }
    }

    public record NoticeRow(long id, String message, boolean active, java.time.Instant createdAt) {
    }

    public record VisitorDay(java.time.LocalDate date, int visitors) {
    }
}
