package info.mcserver.owner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;

import javax.imageio.ImageIO;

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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import info.mcserver.MutableClock;
import info.mcserver.TestcontainersConfig;
import info.mcserver.collector.CollectorService;
import info.mcserver.member.Member;
import info.mcserver.member.MemberService;
import info.mcserver.ping.FakeMinecraftServer;
import info.mcserver.ping.FakeMinecraftServer.Mode;
import info.mcserver.web.SiteCache;

/** 서버 주인 인증과 서버 소개. 인증은 가짜 마인크래프트 서버(127.0.0.1)의 MOTD 로 확인한다 */
@SpringBootTest(properties = {
        "mcsi.collector.enabled=false",
        "mcsi.collector.timeout=PT0.5S",
        "mcsi.admin.username=admin",
        "mcsi.admin.password=correct-horse-battery"
})
@AutoConfigureMockMvc
@Import({TestcontainersConfig.class, OwnerIntegrationTest.ClockConfig.class})
class OwnerIntegrationTest {

    /** 서울 2026-12-08 12:00 */
    static final Instant NOON_KST = Instant.parse("2026-12-08T03:00:00Z");

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOON_KST);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired MemberService members;
    @Autowired OwnerService owners;
    @Autowired SiteCache cache;
    @Autowired CollectorService collector;
    @Autowired MutableClock clock;

    FakeMinecraftServer mc;
    long leaf;
    Member a;
    Member b;

    @BeforeEach
    void setUp() throws IOException {
        jdbc.sql("DELETE FROM servers").update();
        jdbc.sql("DELETE FROM users").update();
        jdbc.sql("DELETE FROM global_snapshots").update();
        clock.set(NOON_KST);
        mc = new FakeMinecraftServer(Mode.MODERN, statusJson("§a풀잎 서버"));
        leaf = addServer("leaf", mc.port(), false);
        cache.refresh();
        a = members.login("google", "owner-a");
        b = members.login("google", "owner-b");
    }

    @AfterEach
    void tearDown() throws IOException {
        mc.close();
    }

    // ---------------------------------------------------------------- 인증

    @Test
    void codeInMotdMakesTheMemberTheOwner() throws Exception {
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(containsString("내 서버 인증")))
                .andExpect(content().string(not(containsString("다른 회원이 이미 인증한 서버"))));
        String code = codeOf(a, leaf);
        assertThat(code).matches("mcsi-[A-Z2-7]{6}");
        // 다시 열어도 같은 코드
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)))
                .andExpect(content().string(containsString(code)));
        assertThat(codeOf(a, leaf)).isEqualTo(code);

        // 색 코드 사이에 넣어도, 소문자로 바뀌어도 찾는다
        mc.setStatusJson(statusJson("§a풀잎 서버 §7" + code.toLowerCase()));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf))
                .andExpect(flash().attribute("message", containsString("인증되었습니다")));

        assertThat(owners.owner(leaf)).get().extracting(OwnerService.Owner::memberId).isEqualTo(a.id());
        assertThat(count("SELECT COUNT(*) FROM owner_codes")).isZero();

        mvc.perform(get("/me").with(as(a)))
                .andExpect(content().string(containsString("href=\"/me/servers/" + leaf + "\"")))
                .andExpect(content().string(not(containsString("인증한 서버가 없습니다"))));
        mvc.perform(get("/me").with(as(b)))
                .andExpect(content().string(containsString("인증한 서버가 없습니다")));
        // 주인이 인증 화면에 들어오면 관리 화면으로
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)))
                .andExpect(redirectedUrl("/me/servers/" + leaf));
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("leaf 관리</h1>")));

        // 서버 화면: 인증 표시, 로그인 전에는 로그인으로, 주인에게는 서버 관리, 다른 회원에게는 인증 링크
        mvc.perform(get("/server/leaf"))
                .andExpect(content().string(containsString("인증된 주인")))
                .andExpect(content().string(containsString("<a class=\"owner-link\" href=\"/login\">내 서버 인증</a>")))
                .andExpect(content().string(not(containsString("서버 소개</h2>")))); // 쓴 내용이 없으면 패널 없음
        mvc.perform(get("/server/leaf").with(as(a)))
                .andExpect(content().string(containsString("href=\"/me/servers/" + leaf + "\">서버 관리</a>")));
        mvc.perform(get("/server/leaf").with(as(b)))
                .andExpect(content().string(containsString("href=\"/me/servers/" + leaf + "/verify\">내 서버 인증</a>")));
    }

    @Test
    void missingCodeOrOfflineServerFails() throws Exception {
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf + "/verify"))
                .andExpect(flash().attribute("error", containsString("MOTD에서 인증 코드를 찾지 못했습니다")));
        // 코드 일부만 있으면 안 된다
        mc.setStatusJson(statusJson(codeOf(a, leaf).substring(0, 9)));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("찾지 못했습니다")));

        mc.setStatusJson(statusJson(codeOf(a, leaf)));
        mc.close();
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("서버에 접속할 수 없습니다")));
        assertThat(owners.owner(leaf)).isEmpty();

        // 오류는 인증 화면에 보인다
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)).flashAttr("error", "서버에 접속할 수 없습니다."))
                .andExpect(content().string(containsString("서버에 접속할 수 없습니다.")));
    }

    @Test
    void codeExpiresAfterADay() throws Exception {
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)));
        String first = codeOf(a, leaf);
        mc.setStatusJson(statusJson(first));

        clock.advance(Duration.ofHours(24).plusMinutes(1));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("만료")));
        assertThat(owners.owner(leaf)).isEmpty();

        // 다시 열면 새 코드
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)))
                .andExpect(content().string(matchesPattern("(?s).*mcsi-[A-Z2-7]{6}.*")));
        String second = codeOf(a, leaf);
        assertThat(second).isNotEqualTo(first);
        mc.setStatusJson(statusJson(second));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf));

        // 만료된 코드 정리
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(b)));
        assertThat(count("SELECT COUNT(*) FROM owner_codes")).isEqualTo(1);
        owners.cleanupCodes();
        assertThat(count("SELECT COUNT(*) FROM owner_codes")).isEqualTo(1);
        clock.advance(Duration.ofHours(25));
        owners.cleanupCodes();
        assertThat(count("SELECT COUNT(*) FROM owner_codes")).isZero();
    }

    @Test
    void checksAreLimitedPerMember() throws Exception {
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)));
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                    .andExpect(flash().attribute("error", containsString("찾지 못했습니다")));
        }
        mc.setStatusJson(statusJson(codeOf(a, leaf)));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("확인 횟수가 너무 많습니다")));
        assertThat(owners.owner(leaf)).isEmpty();

        // 다른 회원은 따로 센다
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(b)));
        mc.setStatusJson(statusJson(codeOf(b, leaf)));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(b)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf));

        // 한 시간이 지나면 다시 된다
        clock.advance(Duration.ofHours(1).plusSeconds(1));
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(a)));
        mc.setStatusJson(statusJson(codeOf(a, leaf)));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf));
    }

    @Test
    void newVerificationReplacesTheOwnerAndClearsTheOldIntro() throws Exception {
        verify(a);
        saveProfile(a, "A가 쓴 소개", "discord", "https://discord.gg/a");
        mvc.perform(multipart("/me/servers/{id}/banner", leaf).file(banner(png(400, 100))).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("message", "배너를 올렸습니다."));
        assertThat(count("SELECT COUNT(*) FROM server_banners")).isEqualTo(1);

        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(b)))
                .andExpect(content().string(containsString("다른 회원이 이미 인증한 서버")));
        verify(b);

        assertThat(owners.owner(leaf)).get().extracting(OwnerService.Owner::memberId).isEqualTo(b.id());
        assertThat(count("SELECT COUNT(*) FROM server_owners")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM server_profiles")).isZero();
        assertThat(count("SELECT COUNT(*) FROM server_links")).isZero();
        assertThat(count("SELECT COUNT(*) FROM server_banners")).isZero();
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a))).andExpect(status().isNotFound());
        mvc.perform(post("/me/servers/{id}/profile", leaf).param("intro", "다시").with(as(a)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/server/leaf")).andExpect(content().string(not(containsString("A가 쓴 소개"))));
    }

    // ---------------------------------------------------------------- 권한

    @Test
    void onlyTheOwnerCanManageTheServer() throws Exception {
        verify(a);
        saveProfile(a, "주인 글", "home", "https://example.com");

        mvc.perform(get("/me/servers/{id}", leaf).with(as(b))).andExpect(status().isNotFound());
        mvc.perform(post("/me/servers/{id}/profile", leaf).param("intro", "가로채기").with(as(b)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(multipart("/me/servers/{id}/banner", leaf).file(banner(png(400, 100))).with(as(b)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/me/servers/{id}/banner/delete", leaf).with(as(b)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/me/servers/{id}/release", leaf).param("confirm", "true").with(as(b)).with(csrf()))
                .andExpect(status().isNotFound());
        assertThat(owners.intro(leaf)).get().extracting(OwnerService.Intro::text).isEqualTo("주인 글");
        assertThat(owners.owner(leaf)).get().extracting(OwnerService.Owner::memberId).isEqualTo(a.id());
        assertThat(count("SELECT COUNT(*) FROM server_banners")).isZero();

        // 로그인 전, 관리자는 회원 로그인으로
        mvc.perform(get("/me/servers/{id}", leaf)).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/me/servers/{id}/verify", leaf)).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/me/servers/{id}", leaf).with(user("admin").roles("ADMIN"))).andExpect(redirectedUrl("/login"));
        // CSRF 토큰 없이는 저장되지 않는다
        mvc.perform(post("/me/servers/{id}/profile", leaf).param("intro", "토큰 없음").with(as(a)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(b))).andExpect(status().isForbidden());
        assertThat(owners.intro(leaf)).get().extracting(OwnerService.Intro::text).isEqualTo("주인 글");

        // 없는 서버, 삭제된 서버
        mvc.perform(get("/me/servers/{id}/verify", leaf + 999).with(as(a))).andExpect(status().isNotFound());
        jdbc.sql("UPDATE servers SET deleted_at = NOW() WHERE id = :id").param("id", leaf).update();
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a))).andExpect(status().isNotFound());
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(b))).andExpect(status().isNotFound());
        mvc.perform(get("/me").with(as(a))).andExpect(content().string(containsString("인증한 서버가 없습니다")));
    }

    @Test
    void discordAlertsAreUnavailableWithoutAKey() throws Exception {
        // 이 테스트 설정에는 MCSI_ALERT_KEY 가 없다: 알림 칸은 "준비 중"이고 아무것도 저장하지 않는다
        verify(a);
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("디스코드 알림은 준비 중입니다.")))
                .andExpect(content().string(not(containsString("name=\"webhook\""))));
        mvc.perform(post("/me/servers/{id}/alerts", leaf).with(as(a)).with(csrf())
                        .param("webhook", "https://discord.com/api/webhooks/123456789012345678/" + "a".repeat(68)))
                .andExpect(redirectedUrl("/me/servers/" + leaf))
                .andExpect(flash().attribute("error", containsString("지금 쓸 수 없습니다")));
        mvc.perform(post("/me/servers/{id}/alerts/test", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("지금 쓸 수 없습니다")));
        assertThat(count("SELECT COUNT(*) FROM server_alerts")).isZero();
    }

    @Test
    void withdrawnMemberSessionCannotVerify() throws Exception {
        members.delete(b.id());
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(b))).andExpect(redirectedUrl("/login"));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(b)).with(csrf())).andExpect(redirectedUrl("/login"));
        assertThat(count("SELECT COUNT(*) FROM owner_codes")).isZero();
    }

    // ---------------------------------------------------------------- 소개

    @Test
    void introIsEscapedAndLinksOpenSafely() throws Exception {
        verify(a);
        mvc.perform(post("/me/servers/{id}/profile", leaf).with(as(a)).with(csrf())
                        .param("intro", "<script>alert('x')</script>\r\n둘째 줄 & <b>굵게</b>")
                        .param("linkKind", "discord", "home", "cafe")
                        .param("linkUrl", "https://discord.gg/abc,def", "", "https://cafe.naver.com/leaf"))
                .andExpect(redirectedUrl("/me/servers/" + leaf))
                .andExpect(flash().attribute("message", "소개를 저장했습니다."));
        // 쉼표가 든 주소도 쪼개지지 않는다
        assertThat(owners.intro(leaf).orElseThrow().links()).containsExactly(
                new ServerLink(LinkKind.DISCORD, "https://discord.gg/abc,def"),
                new ServerLink(LinkKind.CAFE, "https://cafe.naver.com/leaf"));

        String html = mvc.perform(get("/server/leaf")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("서버 소개</h2>")
                .contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;\n둘째 줄 &amp; &lt;b&gt;굵게&lt;/b&gt;")
                .doesNotContain("<script>alert").doesNotContain("<b>굵게");
        assertThat(html).contains("href=\"https://discord.gg/abc,def\" rel=\"nofollow ugc noopener\" target=\"_blank\"")
                .contains("<span class=\"intro-host\">cafe.naver.com</span>");

        // 관리 화면에서도 이스케이프된 채로 다시 보인다
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;")))
                .andExpect(content().string(not(containsString("<script>alert"))))
                .andExpect(content().string(containsString("value=\"https://cafe.naver.com/leaf\"")));
    }

    @Test
    void invalidInputIsRejectedAndKeptOnScreen() throws Exception {
        verify(a);
        mvc.perform(post("/me/servers/{id}/profile", leaf).with(as(a)).with(csrf())
                        .param("intro", "새 소개")
                        .param("linkKind", "discord").param("linkUrl", "http://insecure.example.com"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("https:// 로 시작하는 주소만")))
                .andExpect(content().string(containsString(">새 소개</textarea>")))
                .andExpect(content().string(containsString("value=\"http://insecure.example.com\"")));
        mvc.perform(post("/me/servers/{id}/profile", leaf).with(as(a)).with(csrf())
                        .param("linkKind", "home").param("linkUrl", "javascript:alert(1)"))
                .andExpect(content().string(containsString("https:// 로 시작하는 주소만")));
        mvc.perform(post("/me/servers/{id}/profile", leaf).with(as(a)).with(csrf())
                        .param("intro", "가".repeat(1001)))
                .andExpect(content().string(containsString("1000자까지 쓸 수 있습니다")));
        assertThat(count("SELECT COUNT(*) FROM server_profiles")).isZero();
        assertThat(count("SELECT COUNT(*) FROM server_links")).isZero();
    }

    // ---------------------------------------------------------------- 배너

    @Test
    void bannerIsCheckedAndShownOnTheServerPage() throws Exception {
        verify(a);
        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(content().string(containsString("enctype=\"multipart/form-data\"")))
                .andExpect(content().string(containsString("data-max-bytes=\"1048576\"")));
        mvc.perform(multipart("/me/servers/{id}/banner", leaf)
                        .file(new MockMultipartFile("banner", "x.png", "image/png", "<html>hi</html>".getBytes()))
                        .with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("PNG, JPEG, GIF")));
        mvc.perform(multipart("/me/servers/{id}/banner", leaf)
                        .file(new MockMultipartFile("banner", "big.png", "image/png", new byte[BannerImage.MAX_BYTES + 1]))
                        .with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("1MB")));
        mvc.perform(multipart("/me/servers/{id}/banner", leaf)
                        .file(new MockMultipartFile("banner", "", "application/octet-stream", new byte[0]))
                        .with(as(a)).with(csrf()))
                .andExpect(flash().attribute("error", containsString("골라")));
        mvc.perform(multipart("/me/servers/{id}/banner", leaf).file(banner(png(400, 100))).with(as(a)))
                .andExpect(status().isForbidden()); // CSRF
        assertThat(count("SELECT COUNT(*) FROM server_banners")).isZero();

        mvc.perform(multipart("/me/servers/{id}/banner", leaf).file(banner(png(1920, 480))).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("message", "배너를 올렸습니다."));
        var row = jdbc.sql("SELECT id, width, height, etag FROM server_banners WHERE server_id = :s").param("s", leaf)
                .query((rs, n) -> new Object[] {rs.getLong("id"), rs.getInt("width"), rs.getInt("height"), rs.getString("etag")})
                .single();
        long bannerId = (Long) row[0];
        assertThat(row[1]).isEqualTo(960);
        assertThat(row[2]).isEqualTo(240);

        var image = mvc.perform(get("/banner-image/{id}.png", bannerId))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("ETag", "\"" + row[3] + "\""))
                .andExpect(header().string("Cache-Control", containsString("max-age=3600")))
                .andExpect(header().string("Cache-Control", not(containsString("immutable"))))
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(ImageIO.read(new java.io.ByteArrayInputStream(image)).getWidth()).isEqualTo(960);
        mvc.perform(get("/banner-image/{id}.png", bannerId).header("If-None-Match", "\"" + row[3] + "\""))
                .andExpect(status().isNotModified());

        // 소개글이 없어도 배너만으로 소개 패널이 보인다
        mvc.perform(get("/server/leaf"))
                .andExpect(content().string(containsString("src=\"/banner-image/" + bannerId + ".png\"")))
                .andExpect(content().string(containsString("width=\"960\" height=\"240\"")))
                .andExpect(content().string(containsString("서버 소개</h2>")));

        // 다시 올리면 새 주소
        mvc.perform(multipart("/me/servers/{id}/banner", leaf).file(banner(png(300, 100))).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("message", "배너를 올렸습니다."));
        mvc.perform(get("/banner-image/{id}.png", bannerId)).andExpect(status().isNotFound());
        long newId = jdbc.sql("SELECT id FROM server_banners").query(Long.class).single();
        assertThat(newId).isNotEqualTo(bannerId);

        mvc.perform(post("/me/servers/{id}/banner/delete", leaf).with(as(a)).with(csrf()))
                .andExpect(flash().attribute("message", "배너를 지웠습니다."));
        mvc.perform(get("/server/leaf"))
                .andExpect(content().string(not(containsString("/banner-image/"))))
                .andExpect(content().string(not(containsString("서버 소개</h2>"))));
        assertThat(count("SELECT COUNT(*) FROM server_banners")).isZero();
        mvc.perform(get("/banner-image/{id}.png", newId)).andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- 성적표

    @Test
    void reportCardIsOnlyForTheOwner() throws Exception {
        collector.collectOnce();
        clock.advance(Duration.ofDays(7));
        mc.setStatusJson(statusJson("§a풀잎 서버").replace("\"online\": 3", "\"online\": 6"));
        collector.collectOnce(); // 지난 주 3명, 이번 주 6명
        verify(a);

        mvc.perform(get("/me/servers/{id}", leaf).with(as(a)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(containsString("<h2>성적표</h2>")))
                .andExpect(content().string(containsString("서버 주인에게만 보입니다")))
                .andExpect(content().string(containsString("aria-labelledby=\"report-week\"")))
                .andExpect(content().string(containsString("aria-labelledby=\"report-month\"")))
                .andExpect(content().string(containsString("지난 주 12월 7일~12월 13일 · 이번 주 12월 14일~오늘")))
                .andExpect(content().string(matchesPattern("(?s).*<td>평균 접속자</td>\\s*<td class=\"num\">3.0명</td>"
                        + "\\s*<td class=\"num\">6.0명</td>\\s*<td class=\"num\"><span class=\"chg chg-good\">\\+100%</span>.*")))
                .andExpect(content().string(not(containsString("유료"))));
        // 다른 회원과 로그인하지 않은 사람은 관리 화면을 열 수 없고, 공개 화면에는 주인에게도 나오지 않는다
        mvc.perform(get("/me/servers/{id}", leaf).with(as(b))).andExpect(status().isNotFound());
        mvc.perform(get("/me/servers/{id}", leaf)).andExpect(redirectedUrl("/login"));
        for (RequestPostProcessor who : new RequestPostProcessor[] {null, as(a), as(b)}) {
            MockHttpServletRequestBuilder req = get("/server/leaf");
            mvc.perform(who == null ? req : req.with(who)).andExpect(status().isOk())
                    .andExpect(content().string(not(containsString("성적표"))))
                    .andExpect(content().string(not(containsString("report-table"))));
        }
    }

    @Test
    void settingsOpenForServersTheCacheDoesNotKnowYet() throws Exception {
        long fresh = addServer("newsrv", 2, false); // 화면 캐시를 새로 만들기 전
        own(a, fresh, null);
        mvc.perform(get("/me/servers/{id}", fresh).with(as(a))).andExpect(status().isOk())
                .andExpect(content().string(containsString("아직 기록이 없습니다.")));
    }

    // ---------------------------------------------------------------- 해제

    @Test
    void ownerCanBeReleasedByThemselvesAdminOrWithdrawal() throws Exception {
        verify(a);
        saveProfile(a, "소개", "home", "https://example.com");
        mvc.perform(post("/me/servers/{id}/release", leaf).with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf))
                .andExpect(flash().attribute("error", containsString("체크")));
        mvc.perform(post("/me/servers/{id}/release", leaf).param("confirm", "true").with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/me?released"));
        assertThat(owners.owner(leaf)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM server_profiles")).isZero();

        // 관리자 해제
        verify(a);
        saveProfile(a, "소개", "home", "https://example.com");
        mvc.perform(get("/admin").with(user("admin").roles("ADMIN")))
                .andExpect(content().string(containsString("회원 #" + a.id())));
        mvc.perform(post("/admin/servers/{id}/owner/delete", leaf).with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/admin"))
                .andExpect(flash().attribute("message", containsString("주인을 해제했습니다")));
        assertThat(owners.owner(leaf)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM server_links")).isZero();
        mvc.perform(post("/admin/servers/{id}/owner/delete", leaf).with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(flash().attribute("message", "주인이 없는 서버입니다."));

        // 탈퇴
        verify(a);
        saveProfile(a, "소개", "home", "https://example.com");
        mvc.perform(post("/me/delete").param("confirm", "true").with(as(a)).with(csrf()))
                .andExpect(redirectedUrl("/?deleted"));
        assertThat(owners.owner(leaf)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM server_profiles")).isZero();
    }

    // ---------------------------------------------------------------- 서버 화면

    @Test
    void introRendersForEveryKindOfServer() throws Exception {
        long offline = addServer("offsrv", 1, false);
        long banned = addServer("bansrv", 5, true);
        collector.collectOnce();
        long fresh = addServer("newsrv", 2, false); // 아직 한 번도 확인 안 됨
        for (long id : new long[] {leaf, offline, banned, fresh}) {
            own(a, id, "소개 " + id);
        }
        // 주인만 있고 쓴 내용은 없는 서버
        long empty = addServer("emptysrv", 3, false);
        own(b, empty, null);
        cache.refresh();

        for (String name : new String[] {"leaf", "offsrv", "bansrv", "newsrv"}) {
            for (RequestPostProcessor who : new RequestPostProcessor[] {null, as(a), as(b)}) {
                MockHttpServletRequestBuilder req = get("/server/{n}", name);
                if (who != null) {
                    req = req.with(who);
                }
                mvc.perform(req).andExpect(status().isOk())
                        .andExpect(content().string(containsString("서버 소개</h2>")))
                        .andExpect(content().string(containsString("인증된 주인")));
            }
        }
        mvc.perform(get("/server/emptysrv")).andExpect(status().isOk())
                .andExpect(content().string(containsString("인증된 주인")))
                .andExpect(content().string(not(containsString("서버 소개</h2>"))));
        // 주인이 없는 서버
        addServer("nobody", 4, false);
        cache.refresh();
        mvc.perform(get("/server/nobody")).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("인증된 주인"))))
                .andExpect(content().string(containsString("내 서버 인증")));
    }

    // ---------------------------------------------------------------- 도우미

    private static RequestPostProcessor as(Member m) {
        return oauth2Login().oauth2User(m);
    }

    private void verify(Member m) throws Exception {
        mvc.perform(get("/me/servers/{id}/verify", leaf).with(as(m)));
        mc.setStatusJson(statusJson("§b" + codeOf(m, leaf)));
        mvc.perform(post("/me/servers/{id}/verify", leaf).with(as(m)).with(csrf()))
                .andExpect(redirectedUrl("/me/servers/" + leaf));
    }

    private void saveProfile(Member m, String intro, String kind, String url) throws Exception {
        mvc.perform(post("/me/servers/{id}/profile", leaf).with(as(m)).with(csrf())
                        .param("intro", intro).param("linkKind", kind).param("linkUrl", url))
                .andExpect(redirectedUrl("/me/servers/" + leaf));
    }

    /** 인증 절차 없이 주인과 소개를 바로 넣는다 */
    private void own(Member m, long serverId, String intro) {
        jdbc.sql("INSERT INTO server_owners (server_id, user_id, verified_at) VALUES (:s, :u, NOW())")
                .param("s", serverId).param("u", m.id()).update();
        if (intro != null) {
            jdbc.sql("INSERT INTO server_profiles (server_id, intro, updated_at) VALUES (:s, :i, NOW())")
                    .param("s", serverId).param("i", intro).update();
        }
    }

    private String codeOf(Member m, long serverId) {
        return jdbc.sql("SELECT code FROM owner_codes WHERE user_id = :u AND server_id = :s")
                .param("u", m.id()).param("s", serverId).query(String.class).single();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private long addServer(String name, int port, boolean banned) {
        jdbc.sql("""
                INSERT INTO servers (name, host, port, banned, created_at) VALUES (:name, '127.0.0.1', :port, :banned, NOW())
                """)
                .param("name", name).param("port", port).param("banned", banned).update();
        return jdbc.sql("SELECT id FROM servers WHERE name = :name").param("name", name).query(Long.class).single();
    }

    private static MockMultipartFile banner(byte[] bytes) {
        return new MockMultipartFile("banner", "banner.png", "image/png", bytes);
    }

    private static byte[] png(int w, int h) throws IOException {
        var img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.ORANGE);
        g.fillRect(0, 0, w, h);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static String statusJson(String motd) {
        return """
                {"version": {"name": "Paper 1.21.4", "protocol": 769},
                 "players": {"max": 100, "online": 3},
                 "description": "%s"}
                """.formatted(motd.replace("\\", "\\\\").replace("\"", "\\\""));
    }
}
