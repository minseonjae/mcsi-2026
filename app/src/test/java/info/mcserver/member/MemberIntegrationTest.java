package info.mcserver.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.test.web.servlet.MockMvc;

import info.mcserver.TestcontainersConfig;

/** 구글 키가 있는 상태. 실제 구글에는 접속하지 않는다 */
@SpringBootTest(properties = {
        "mcsi.collector.enabled=false",
        "mcsi.login.google-client-id=test-google-id",
        "mcsi.login.google-client-secret=test-google-secret",
        "mcsi.admin.username=admin",
        "mcsi.admin.password=correct-horse-battery"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class MemberIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired MemberService members;
    @Autowired LoginProviders providers;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void reset() {
        jdbc.sql("DELETE FROM users").update();
    }

    @Test
    void loginPageListsGoogleOnlyAndNavShowsLogin() throws Exception {
        assertThat(providers.ids()).containsExactly("google");
        mvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Google 계정으로 로그인")))
                .andExpect(content().string(not(containsString("/oauth2/authorization/naver"))))
                .andExpect(content().string(containsString("href=\"/login\"")));
    }

    @Test
    void googleButtonAsksOnlyForTheAccountId() throws Exception {
        mvc.perform(get("/oauth2/authorization/google"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("accounts.google.com")))
                .andExpect(header().string("Location", containsString("scope=openid&")))
                .andExpect(header().string("Location", not(containsString("profile"))))
                .andExpect(header().string("Location", not(containsString("email"))));
    }

    @Test
    void myPageNeedsMemberLoginButAdminKeepsItsOwnLogin() throws Exception {
        mvc.perform(get("/me")).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/admin")).andExpect(redirectedUrl("/admin/login"));
    }

    @Test
    void memberCannotUseAdminAndAdminIsNotAMember() throws Exception {
        Member m = members.login("google", "g-1");
        mvc.perform(get("/admin").with(oauth2Login().oauth2User(m)))
                .andExpect(redirectedUrl("/admin/login"));
        mvc.perform(post("/admin/notices").param("message", "x").with(oauth2Login().oauth2User(m)).with(csrf()))
                .andExpect(redirectedUrl("/admin/login"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notices WHERE message = 'x'").query(Long.class).single()).isZero();

        mvc.perform(get("/me").with(user("admin").roles("ADMIN"))).andExpect(redirectedUrl("/login"));
        // 관리자 POST 도 CSRF 토큰이 없으면 막힌다
        mvc.perform(post("/admin/notices").param("message", "x").with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminLoginOnMemberSessionGetsTheShortAdminTimeout() throws Exception {
        // 회원 로그인으로 7일이 된 세션에서 관리자로 로그인한 경우
        var session = new MockHttpSession();
        session.setMaxInactiveInterval((int) java.time.Duration.ofDays(7).toSeconds());

        mvc.perform(post("/admin/login").session(session).with(csrf())
                        .param("username", "admin").param("password", "correct-horse-battery"))
                .andExpect(redirectedUrl("/admin"));

        assertThat(session.getMaxInactiveInterval()).isEqualTo(30 * 60);
    }

    @Test
    void logoutEndsTheLogin() throws Exception {
        Member m = members.login("google", "g-1");
        mvc.perform(post("/logout").with(oauth2Login().oauth2User(m)).with(csrf()))
                .andExpect(redirectedUrl("/"));
        mvc.perform(post("/admin/logout").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/"));
    }

    @Test
    void googleLoginUsesOnlyTheAccountIdAndNeverTheProfileName() {
        Member first = (Member) members.loadUser(googleRequest(Map.of("sub", "g-123", "name", "홍길동")));
        Member again = (Member) members.loadUser(googleRequest(Map.of("sub", "g-123", "name", "다른 이름")));

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(first.nickname()).isEqualTo("Google 회원");
        assertThat(members.account(first.id()).orElseThrow().nickname()).isEqualTo("Google 회원");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM users WHERE nickname LIKE '%홍길동%' OR nickname LIKE '%다른%'")
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT subject FROM user_logins WHERE user_id = :id").param("id", first.id())
                .query(String.class).single()).isEqualTo("g-123");

        Member other = (Member) members.loadUser(googleRequest(Map.of("sub", "g-456")));
        assertThat(other.id()).isNotEqualTo(first.id());
    }

    @Test
    void blankAccountIdIsRejected() {
        assertThatThrownBy(() -> members.loadUser(googleRequest(Map.of("sub", " "))))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .hasMessageContaining("invalid_user_info");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM users").query(Long.class).single()).isZero();
    }

    @Test
    void myPageShowsAccountAndDeleteRemovesIt() throws Exception {
        Member m = members.login("google", "g-1");

        mvc.perform(get("/me").with(oauth2Login().oauth2User(m)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Google 회원")))
                .andExpect(content().string(containsString("Google 계정")))
                .andExpect(content().string(not(containsString("href=\"/login\""))));

        // 확인 체크 없이 보내면 지우지 않는다
        mvc.perform(post("/me/delete").with(oauth2Login().oauth2User(m)).with(csrf()))
                .andExpect(redirectedUrl("/me?confirm"));
        assertThat(members.account(m.id())).isPresent();

        mvc.perform(post("/me/delete").param("confirm", "true").with(oauth2Login().oauth2User(m)).with(csrf()))
                .andExpect(redirectedUrl("/?deleted"));
        assertThat(members.account(m.id())).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM user_logins").query(Long.class).single()).isZero();
    }

    @Test
    void deleteRedirectsShowFeedback() throws Exception {
        Member m = members.login("google", "g-2");
        mvc.perform(get("/me").param("confirm", "").with(oauth2Login().oauth2User(m)))
                .andExpect(content().string(containsString("탈퇴합니다에 체크해 주세요.")));
        mvc.perform(get("/me").with(oauth2Login().oauth2User(m)))
                .andExpect(content().string(not(containsString("탈퇴합니다에 체크해 주세요."))));
        mvc.perform(get("/").param("deleted", ""))
                .andExpect(content().string(containsString("탈퇴가 완료되었습니다.")));
        mvc.perform(get("/"))
                .andExpect(content().string(not(containsString("탈퇴가 완료되었습니다."))));
    }

    @Test
    void deleteNeedsCsrfToken() throws Exception {
        Member m = members.login("google", "g-1");
        mvc.perform(post("/me/delete").param("confirm", "true").with(oauth2Login().oauth2User(m)))
                .andExpect(status().isForbidden());
        assertThat(members.account(m.id())).isPresent();
    }

    private OidcUserRequest googleRequest(Map<String, Object> claims) {
        Instant now = Instant.now();
        var registration = providers.repository().findByRegistrationId("google");
        var accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "token", now,
                now.plusSeconds(60), Set.of("openid"));
        var idToken = new OidcIdToken("id-token", now, now.plusSeconds(60), claims);
        return new OidcUserRequest(registration, accessToken, idToken);
    }
}
