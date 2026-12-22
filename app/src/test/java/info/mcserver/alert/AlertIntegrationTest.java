package info.mcserver.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import info.mcserver.MutableClock;
import info.mcserver.TestcontainersConfig;
import info.mcserver.collector.CollectorService;
import info.mcserver.member.Member;
import info.mcserver.member.MemberService;
import info.mcserver.owner.OwnerService;
import info.mcserver.ping.FakeMinecraftServer;
import info.mcserver.ping.FakeMinecraftServer.Mode;
import info.mcserver.web.SiteCache;
import tools.jackson.databind.json.JsonMapper;

/**
 * 디스코드 장애 알림. 수집은 가짜 마인크래프트 서버(127.0.0.1)로, 디스코드는 가짜 웹후크 서버로 한다.
 * 주소 검사는 운영과 같고, 보내는 곳만 가짜 서버로 바꾼다 (FakeDiscord.client).
 */
@SpringBootTest(properties = {
        "mcsi.collector.enabled=false",
        "mcsi.collector.timeout=PT0.5S",
        "mcsi.alerts.key=" + AlertIntegrationTest.KEY
})
@AutoConfigureMockMvc
@Import({TestcontainersConfig.class, AlertIntegrationTest.Config.class})
class AlertIntegrationTest {

    /** 32바이트 0 (테스트 전용 키) */
    static final String KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    /** 서울 2026-12-08 12:00 */
    static final Instant NOON_KST = Instant.parse("2026-12-08T03:00:00Z");
    static final String URL = DiscordWebhookTest.URL;
    static final String OTHER_URL = "https://discordapp.com/api/webhooks/987654321098765432/"
            + "Zz".repeat(30) + "-_9876";
    static final FakeDiscord DISCORD = startDiscord();

    private static FakeDiscord startDiscord() {
        try {
            return new FakeDiscord();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOON_KST);
        }

        @Bean
        @Primary
        DiscordClient fakeDiscordClient(JsonMapper json) {
            return DISCORD.client(json, Duration.ofSeconds(2));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired MemberService members;
    @Autowired OwnerService owners;
    @Autowired AlertService alerts;
    @Autowired SiteCache cache;
    @Autowired CollectorService collector;
    @Autowired MutableClock clock;
    @Autowired JsonMapper json;

    FakeMinecraftServer mc;
    long leaf;
    Member a;
    Member b;

    @BeforeEach
    void setUp() throws Exception {
        alerts.awaitIdle();
        jdbc.sql("DELETE FROM servers").update();
        jdbc.sql("DELETE FROM users").update();
        jdbc.sql("DELETE FROM global_snapshots").update();
        clock.set(NOON_KST);
        DISCORD.reset();
        mc = new FakeMinecraftServer(Mode.MODERN, """
                {"version": {"name": "Paper 1.21.4", "protocol": 769},
                 "players": {"max": 100, "online": 3}, "description": "풀잎"}
                """);
        leaf = addServer("leaf", mc.port(), false);
        a = members.login("google", "alert-a");
        b = members.login("google", "alert-b");
        own(a, leaf);
        setPremium(leaf, true);
    }

    @AfterEach
    void tearDown() throws Exception {
        alerts.awaitIdle();
        mc.close();
    }

    @AfterAll
    static void stopDiscord() {
        DISCORD.close();
    }

    // ---------------------------------------------------------------- 설정 화면

    @Test
    void ownerSavesTestsAndRemovesTheWebhookWhichIsNeverShownInFull() throws Exception {
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("디스코드 장애 알림")))
                .andExpect(content().string(containsString("name=\"webhook\"")))
                .andExpect(content().string(not(containsString("테스트 보내기"))));

        mvc.perform(post("/me/servers/{id}/alerts", leaf).param("webhook", URL).with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf))
                .andExpect(flash().attribute("message", containsString("저장했습니다")));

        // 저장된 값은 암호문이고, 끝 4글자만 따로 둔다
        byte[] enc = jdbc.sql("SELECT webhook_enc FROM server_alerts WHERE server_id = :s")
                .param("s", leaf).query(byte[].class).single();
        assertThat(new String(enc, StandardCharsets.ISO_8859_1)).doesNotContain(DiscordWebhookTest.TOKEN)
                .doesNotContain("discord");
        assertThat(jdbc.sql("SELECT webhook_hint FROM server_alerts").query(String.class).single()).isEqualTo("WXYZ");

        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("…WXYZ")))
                .andExpect(content().string(containsString("켜짐")))
                .andExpect(content().string(containsString("테스트 보내기")))
                .andExpect(content().string(not(containsString(DiscordWebhookTest.TOKEN))))
                .andExpect(content().string(not(containsString(DiscordWebhookTest.ID))));

        // 테스트 보내기
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf))
                .andExpect(flash().attribute("message", containsString("테스트 메시지를 보냈습니다")));
        assertThat(DISCORD.contents(json)).singleElement().asString()
                .startsWith("🔔 MCSI 알림 테스트").contains("**leaf** (127.0.0.1:" + mc.port() + ")")
                .contains("2026-12-08 12:00 (서울)").contains("<https://mc-server.info/server/leaf>");
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("12월 8일 12:00 · 성공")));

        // 디스코드에서 웹후크를 지우면 (404) 멈추고 화면에 알린다
        DISCORD.respond(404);
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("웹후크를 찾을 수 없어 알림을 멈췄습니다")));
        assertThat(jdbc.sql("SELECT disabled_reason FROM server_alerts").query(String.class).single())
                .isEqualTo("GONE");
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("디스코드에서 웹후크가 지워졌습니다")))
                .andExpect(content().string(not(containsString("테스트 보내기"))));
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("알림이 멈춰 있습니다")));
        assertThat(DISCORD.requests()).hasSize(2);

        // 새 주소를 넣으면 다시 켜진다
        DISCORD.respond(204);
        mvc.perform(post("/me/servers/{id}/alerts", leaf).param("webhook", OTHER_URL).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("message", containsString("저장했습니다")));
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("…9876")))
                .andExpect(content().string(containsString("켜짐")))
                .andExpect(content().string(not(containsString("마지막 전송"))));

        // 알림 끄기
        mvc.perform(post("/me/servers/{id}/alerts/delete", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("message", containsString("껐습니다")));
        assertThat(count("SELECT COUNT(*) FROM server_alerts")).isZero();
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(not(containsString("…9876"))));
    }

    @Test
    void onlyDiscordWebhooksOnPremiumServersByTheOwner() throws Exception {
        for (String bad : List.of("http://127.0.0.1:8080/hook", "https://discord.com.evil.kr/api/webhooks/1/2",
                "https://discord.com/api/webhooks/" + DiscordWebhookTest.ID + "/" + DiscordWebhookTest.TOKEN + "?x=1",
                "", "javascript:alert(1)")) {
            mvc.perform(post("/me/servers/{id}/alerts", leaf).param("webhook", bad).with(as(a)).with(csrf()))
                    .andExpect(redirectedUrl("/me/servers/" + leaf))
                    .andExpect(flash().attribute("error", containsString("웹후크 주소")));
        }
        assertThat(count("SELECT COUNT(*) FROM server_alerts")).isZero();
        assertThat(DISCORD.requests()).isEmpty();

        // 주인이 아니면 404, 로그인 전이면 로그인으로, CSRF 토큰이 없으면 403
        for (String path : List.of("", "/test", "/delete")) {
            mvc.perform(post("/me/servers/{id}/alerts" + path, leaf).param("webhook", URL).with(as(b)).with(csrf()))
                    .andExpect(status().isNotFound());
            mvc.perform(post("/me/servers/{id}/alerts" + path, leaf + 999).param("webhook", URL).with(as(a))
                    .with(csrf())).andExpect(status().isNotFound());
            mvc.perform(post("/me/servers/{id}/alerts" + path, leaf).param("webhook", URL).with(csrf()))
                    .andExpect(redirectedUrl("/login"));
            mvc.perform(post("/me/servers/{id}/alerts" + path, leaf).param("webhook", URL).with(as(a)))
                    .andExpect(status().isForbidden());
        }
        assertThat(count("SELECT COUNT(*) FROM server_alerts")).isZero();

        // 무료 서버
        setPremium(leaf, false);
        mvc.perform(post("/me/servers/{id}/alerts", leaf).param("webhook", URL).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("유료 서버만")));
        assertThat(count("SELECT COUNT(*) FROM server_alerts")).isZero();
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("디스코드 알림은 유료 서버만 쓸 수 있습니다")))
                .andExpect(content().string(not(containsString("name=\"webhook\""))));

        // 유료가 끝나면 저장된 설정은 남지만 보내지 않는다고 알리고, 끌 수는 있다
        setPremium(leaf, true);
        alerts.save(a.id(), leaf, URL);
        setPremium(leaf, false);
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("유료 서버만")));
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("유료 기간이 끝나 보내지 않습니다")))
                .andExpect(content().string(containsString("알림 끄기")));
        assertThat(DISCORD.requests()).isEmpty();
    }

    @Test
    void testMessagesAreLimitedPerMember() throws Exception {
        alerts.save(a.id(), leaf, URL);
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                    .andExpect(flash().attribute("message", containsString("보냈습니다")));
        }
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("10분에 5번")));
        assertThat(DISCORD.requests()).hasSize(5);
        clock.advance(Duration.ofMinutes(11));
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("message", containsString("보냈습니다")));
    }

    // ---------------------------------------------------------------- 장애 알림

    @Test
    void outageIsAlertedOnceAndRecoveryOnce() throws Exception {
        alerts.save(a.id(), leaf, URL);
        round(true);    // 12:01
        round(false);   // 12:02 한 번 놓친 것은 장애가 아님
        round(true);    // 12:03
        assertThat(DISCORD.requests()).isEmpty();

        round(false);   // 12:04 장애 시작
        assertThat(DISCORD.requests()).isEmpty();
        round(false);   // 12:05 두 번째 → 알림
        assertThat(DISCORD.contents(json)).singleElement().asString()
                .startsWith("🔴 서버가 응답하지 않습니다\n")
                .contains("**leaf** (127.0.0.1:1)")
                .contains("2026-12-08 12:04 (서울)부터")
                .contains("<https://mc-server.info/server/leaf>");
        assertThat(jdbc.sql("SELECT alerted_down_at FROM server_alerts").query(LocalDateTime.class).single())
                .isEqualTo(LocalDateTime.ofInstant(NOON_KST.plus(Duration.ofMinutes(4)), ZoneOffset.UTC));

        round(false);   // 12:06 같은 장애는 다시 알리지 않는다
        alerts.process(); // 앱을 다시 시작해 같은 회차를 또 봐도 (상태는 DB 에 있음)
        assertThat(DISCORD.requests()).hasSize(1);
        // 같은 주소를 다시 저장해도 (설정 화면에서 저장을 또 누름) 이미 알린 장애는 다시 알리지 않는다
        alerts.save(a.id(), leaf, URL);
        alerts.process();
        assertThat(jdbc.sql("SELECT alerted_down_at FROM server_alerts").query(LocalDateTime.class).single())
                .isEqualTo(LocalDateTime.ofInstant(NOON_KST.plus(Duration.ofMinutes(4)), ZoneOffset.UTC));
        assertThat(DISCORD.requests()).hasSize(1);

        round(true);    // 12:07 복구 → 중단 3분 (12:04 ~ 12:07)
        round(true);
        alerts.process();
        List<String> sent = DISCORD.contents(json);
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1)).startsWith("🟢 다시 연결됨 (중단 3분)\n")
                .contains("**leaf** (127.0.0.1:" + mc.port() + ")")
                .contains("2026-12-08 12:07 (서울)");
        assertThat(jdbc.sql("SELECT alerted_down_at FROM server_alerts").query(LocalDateTime.class).optional())
                .isEmpty();
        assertThat(jdbc.sql("SELECT last_status FROM server_alerts").query(Integer.class).single()).isEqualTo(204);

        // 다음 장애는 또 알린다
        round(false);
        round(false);
        assertThat(DISCORD.requests()).hasSize(3);
    }

    @Test
    void newWebhookDuringAnOutageGetsTheOutageOnce() throws Exception {
        alerts.save(a.id(), leaf, URL);
        round(false);
        round(false);
        assertThat(DISCORD.requests()).hasSize(1);
        // 다른 채널로 바꾸면 그 채널에도 진행 중인 장애를 한 번 알린다
        alerts.save(a.id(), leaf, OTHER_URL);
        alerts.process();
        assertThat(DISCORD.contents(json)).hasSize(2).last().asString().startsWith("🔴");
        alerts.save(a.id(), leaf, OTHER_URL);
        alerts.process();
        assertThat(DISCORD.requests()).hasSize(2);
    }

    @Test
    void expiredPremiumStopsAlertsAndForgetsTheOutage() throws Exception {
        alerts.save(a.id(), leaf, URL);
        round(false);
        round(false);
        assertThat(DISCORD.requests()).hasSize(1);

        setPremium(leaf, false);
        round(true);    // 복구 알림 없음
        round(false);
        round(false);   // 새 장애 알림도 없음
        round(true);
        assertThat(DISCORD.requests()).hasSize(1);

        // 다시 유료가 돼도 지난 장애의 복구 알림은 가지 않는다
        setPremium(leaf, true);
        round(true);
        assertThat(DISCORD.requests()).hasSize(1);
        round(false);
        round(false);
        assertThat(DISCORD.contents(json)).hasSize(2).last().asString().startsWith("🔴");
    }

    @Test
    void slowOrFailingDiscordNeverHoldsUpCollection() throws Exception {
        alerts.save(a.id(), leaf, URL);
        round(false);
        DISCORD.delay(Duration.ofMillis(1500));
        clock.advance(Duration.ofMinutes(1));
        setOnline(false);
        long started = System.nanoTime();
        var summary = collector.collectOnce(); // 알림은 다른 스레드에서
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(1400));
        assertThat(summary.servers()).isEqualTo(1);
        alerts.awaitIdle();
        assertThat(DISCORD.requests()).hasSize(1);

        // 디스코드가 실패해도 회차는 그대로 끝나고, 결과만 남긴다. 같은 장애를 다시 보내지는 않는다
        DISCORD.reset();
        DISCORD.respond(500);
        round(true);
        assertThat(DISCORD.requests()).hasSize(1);
        assertThat(jdbc.sql("SELECT last_status FROM server_alerts").query(Integer.class).single()).isEqualTo(500);
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("실패 (응답 500)")));
        round(true);
        assertThat(DISCORD.requests()).hasSize(1);

        // 404 를 받으면 그 뒤로는 보내지 않는다
        DISCORD.respond(404);
        round(false);
        round(false);
        assertThat(DISCORD.requests()).hasSize(2);
        assertThat(jdbc.sql("SELECT disabled_reason FROM server_alerts").query(String.class).single())
                .isEqualTo("GONE");
        round(true);
        round(false);
        round(false);
        assertThat(DISCORD.requests()).hasSize(2);
    }

    @Test
    void settingsGoAwayWithTheOwnerAndUnreadableAddressesStop() throws Exception {
        alerts.save(a.id(), leaf, URL);
        owners.release(a.id(), leaf);
        assertThat(count("SELECT COUNT(*) FROM server_alerts")).isZero();

        // 다른 키로 암호화된 값 (키가 바뀐 경우)
        own(b, leaf);
        jdbc.sql("""
                INSERT INTO server_alerts (server_id, webhook_enc, webhook_hint, updated_at)
                VALUES (:s, :enc, 'WXYZ', NOW())
                """)
                .param("s", leaf)
                .param("enc", new AlertCrypto(AlertCryptoTest.OTHER_KEY).encrypt(leaf, URL)).update();
        mvc.perform(get("/me/servers/{id}", leaf).with(as(b)))
                .andExpect(content().string(containsString("저장된 주소를 읽을 수 없습니다")));
        round(false);
        round(false);
        assertThat(DISCORD.requests()).isEmpty();
        assertThat(jdbc.sql("SELECT disabled_reason FROM server_alerts").query(String.class).single())
                .isEqualTo("KEY");
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(b)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("알림이 멈춰 있습니다")));
        // 주소를 다시 넣으면 된다
        alerts.save(b.id(), leaf, URL);
        round(false);
        assertThat(DISCORD.contents(json)).singleElement().asString().startsWith("🔴");
    }

    @Test
    void settingsRenderForEveryKindOfServer() throws Exception {
        long offline = addServer("offsrv", 7, false);
        long banned = addServer("bansrv", 5, true);
        long free = addServer("freesrv", 6, false);
        collector.collectOnce();
        alerts.awaitIdle();
        long fresh = addServer("newsrv", 2, false); // 아직 한 번도 확인 안 됨
        for (long id : new long[] {offline, banned, free, fresh}) {
            own(a, id);
        }
        for (long id : new long[] {offline, banned, fresh}) {
            setPremium(id, true);
            alerts.save(a.id(), id, URL);
        }
        round(false);
        for (long id : new long[] {leaf, offline, banned, free, fresh}) {
            mvc.perform(get("/me/servers/{id}", id).with(as(a))).andExpect(status().isOk())
                    .andExpect(content().string(containsString("디스코드 장애 알림")));
        }
        for (String name : List.of("leaf", "offsrv", "bansrv", "freesrv", "newsrv")) {
            mvc.perform(get("/server/{n}", name)).andExpect(status().isOk());
        }
        // 유료인 오프라인 서버(순위 밴 서버 포함)는 알림을 받는다
        assertThat(String.join("\n", DISCORD.contents(json))).contains("**offsrv**").contains("**bansrv**");
        // 숨긴 서버로는 보내지 않는다
        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE id IN (:ids)").param("ids", List.of(offline, fresh))
                .update();
        int before = DISCORD.requests().size();
        round(false);
        round(false);
        assertThat(DISCORD.contents(json).subList(before, DISCORD.requests().size()))
                .noneMatch(text -> text.contains("**offsrv**") || text.contains("**newsrv**"));
    }

    // ---------------------------------------------------------------- 도우미

    /** 1분 뒤 한 회차 수집 (leaf 는 online 에 따라 켜거나 끔) 하고 알림 처리가 끝날 때까지 기다린다 */
    private void round(boolean online) throws Exception {
        clock.advance(Duration.ofMinutes(1));
        setOnline(online);
        collector.collectOnce();
        alerts.awaitIdle();
    }

    /** 꺼진 상태는 아무도 듣지 않는 포트(1)로 바꿔서 만든다 */
    private void setOnline(boolean online) {
        jdbc.sql("UPDATE servers SET port = :p WHERE id = :id")
                .param("p", online ? mc.port() : 1).param("id", leaf).update();
    }

    private static RequestPostProcessor as(Member m) {
        return oauth2Login().oauth2User(m);
    }

    private void own(Member m, long serverId) {
        jdbc.sql("INSERT INTO server_owners (server_id, user_id, verified_at) VALUES (:s, :u, NOW())")
                .param("s", serverId).param("u", m.id()).update();
    }

    private long addServer(String name, int port, boolean banned) {
        jdbc.sql("""
                INSERT INTO servers (name, host, port, banned, created_at) VALUES (:name, '127.0.0.1', :port, :banned, NOW())
                """)
                .param("name", name).param("port", port).param("banned", banned).update();
        return jdbc.sql("SELECT id FROM servers WHERE name = :name").param("name", name).query(Long.class).single();
    }

    /** 유료 기간은 테스트 시계 기준 (켜면 한 달 뒤까지, 끄면 하루 전에 끝남) */
    private void setPremium(long id, boolean on) {
        Instant until = on ? clock.instant().plus(Duration.ofDays(30)) : clock.instant().minus(Duration.ofDays(1));
        jdbc.sql("UPDATE servers SET premium_until = :t WHERE id = :id")
                .param("t", LocalDateTime.ofInstant(until, ZoneOffset.UTC)).param("id", id).update();
        cache.refresh();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
