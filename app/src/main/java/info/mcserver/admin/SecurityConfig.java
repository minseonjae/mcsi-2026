package info.mcserver.admin;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.header.writers.CacheControlHeadersWriter;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import info.mcserver.McsiProperties;
import info.mcserver.add.AttemptLimiter;
import info.mcserver.member.LoginProviders;
import info.mcserver.member.MemberService;
import info.mcserver.web.ClientIp;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * /admin 은 관리자 로그인(아이디·비밀번호), /me 는 회원 로그인(구글)이 필요하고 나머지는 모두 공개.
 * POST 폼(서버 추가, 관리자 기능)은 CSRF 토큰으로 보호된다 (Thymeleaf 가 폼에 자동으로 넣어 줌).
 *
 * <p>세션은 기본 30분(application.yml). 회원 로그인에 성공한 세션만 7일로 늘린다.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    static final int MIN_PASSWORD_LENGTH = 12;
    /** 관리자 로그인은 IP 하나당 10분에 5번까지 */
    static final int ADMIN_LOGIN_ATTEMPTS = 5;
    static final Duration ADMIN_LOGIN_WINDOW = Duration.ofMinutes(10);
    /** 회원 로그인 세션: 7일 동안 아무것도 안 하면 끝난다 */
    static final Duration MEMBER_SESSION = Duration.ofDays(7);
    /**
     * 관리자 세션: 30분. 회원으로 로그인했던 세션(7일)에서 관리자로 로그인해도 세션 객체가 그대로 이어지므로
     * 로그인 성공 때 다시 정해 준다 (application.yml 의 server.servlet.session.timeout 과 같은 값)
     */
    static final Duration ADMIN_SESSION = Duration.ofMinutes(30);

    /**
     * 화면이 지키는 규칙. 스크립트는 이 사이트 파일과 Turnstile(서버 추가 화면)만.
     * 인라인 스크립트·onclick 같은 속성은 막힌다. 스타일은 막대 너비(th:style) 때문에 인라인 허용.
     * Cloudflare 의 Web Analytics·Rocket Loader 처럼 스크립트를 끼워 넣는 기능을 켜면 여기에도 더해야 한다.
     */
    static final String CONTENT_SECURITY_POLICY = String.join("; ",
            "default-src 'self'",
            "script-src 'self' https://challenges.cloudflare.com",
            "frame-src https://challenges.cloudflare.com",
            "style-src 'self' 'unsafe-inline'",
            "img-src 'self' data:",
            "font-src 'self'",
            "connect-src 'self'",
            "object-src 'none'",
            "base-uri 'self'",
            "form-action 'self'",
            "frame-ancestors 'none'");

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, LoginProviders providers, MemberService members,
                                            @Qualifier("adminLoginLimiter") AttemptLimiter adminLoginLimiter)
            throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var adminLoginSuccess = new SimpleUrlAuthenticationSuccessHandler("/admin");
        adminLoginSuccess.setAlwaysUseDefaultTargetUrl(true);
        var adminLoginFailure = new SimpleUrlAuthenticationFailureHandler("/admin/login?error");
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/admin/login").permitAll()
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .requestMatchers("/me", "/me/**").hasRole("USER")
                        .anyRequest().permitAll())
                .addFilterBefore(new AdminLoginLimitFilter(adminLoginLimiter), UsernamePasswordAuthenticationFilter.class)
                .formLogin(form -> form
                        .loginPage("/admin/login")
                        .successHandler((request, response, auth) -> {
                            log.info("admin login: {} from {}", auth.getName(), ClientIp.of(request));
                            request.getSession().setMaxInactiveInterval((int) ADMIN_SESSION.toSeconds());
                            adminLoginSuccess.onAuthenticationSuccess(request, response, auth);
                        })
                        .failureHandler((request, response, e) -> {
                            log.warn("admin login failed: user '{}' from {}",
                                    safe(request.getParameter("username")), ClientIp.of(request));
                            adminLoginFailure.onAuthenticationFailure(request, response, e);
                        })
                        .permitAll())
                // 로그인 전 주소를 세션에 저장하지 않는다 (로그인 안 한 요청마다 세션이 생기는 것 방지)
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                // 로그인이 필요한 화면에 그냥 들어오면: 관리자 화면은 관리자 로그인, 나머지는 회원 로그인으로.
                // 회원이 관리자 화면에(또는 관리자가 /me 에) 들어와도 해당 로그인 화면으로 보낸다
                .exceptionHandling(ex -> ex
                        .defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint("/admin/login"),
                                paths.matcher("/admin/**"))
                        .defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint("/login"),
                                AnyRequestMatcher.INSTANCE)
                        .defaultAccessDeniedHandlerFor(redirectTo("/admin/login"), paths.matcher("/admin/**"))
                        .defaultAccessDeniedHandlerFor(redirectTo("/login"),
                                new OrRequestMatcher(paths.matcher("/me"), paths.matcher("/me/**"))))
                .logout(logout -> logout
                        .logoutRequestMatcher(new OrRequestMatcher(
                                paths.matcher(HttpMethod.POST, "/logout"),
                                paths.matcher(HttpMethod.POST, "/admin/logout")))
                        .logoutSuccessUrl("/"))
                .headers(headers -> headers
                        // 공개 화면과 css/js 는 앱이 정한 캐시 설정을 그대로 쓴다 (관리자 화면은 컨트롤러에서 no-store)
                        .cacheControl(cache -> cache.disable())
                        // 세션이 있는 사람(로그인, CSRF 토큰이 든 폼)에게는 화면을 저장하지 말라고 알린다.
                        // 이미 Cache-Control 을 정한 응답(css/js, 아이콘)은 건드리지 않는다
                        .addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(hasSession(),
                                new CacheControlHeadersWriter()))
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)));
        if (providers.enabled()) {
            var memberLoginSuccess = new SimpleUrlAuthenticationSuccessHandler("/");
            http.oauth2Login(oauth -> oauth
                    .clientRegistrationRepository(providers.repository())
                    // 로그인 서비스의 토큰은 로그인 직후 버린다 (다른 API 를 부르지 않음)
                    .authorizedClientRepository(new DiscardingAuthorizedClientRepository())
                    .loginPage("/login")
                    .failureUrl("/login?error")
                    .successHandler((request, response, auth) -> {
                        request.getSession().setMaxInactiveInterval((int) MEMBER_SESSION.toSeconds());
                        memberLoginSuccess.onAuthenticationSuccess(request, response, auth);
                    })
                    .userInfoEndpoint(info -> info.oidcUserService(members)));
        } else {
            log.info("member login disabled: no GOOGLE_* keys in .env");
        }
        return http.build();
    }

    /** 관리자 로그인 시도 제한 (서버 추가용과 따로 센다) */
    @Bean
    AttemptLimiter adminLoginLimiter(Clock clock) {
        return new AttemptLimiter(clock, ADMIN_LOGIN_ATTEMPTS, ADMIN_LOGIN_WINDOW);
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder(); // bcrypt
    }

    /** 관리자 계정은 .env 의 ADMIN_USERNAME / ADMIN_PASSWORD 하나. 비밀번호가 없거나 짧으면 로그인 불가 */
    @Bean
    UserDetailsService userDetailsService(McsiProperties props, PasswordEncoder encoder) {
        var admin = props.admin();
        if (admin == null || admin.password() == null || admin.password().length() < MIN_PASSWORD_LENGTH) {
            log.warn("admin login disabled: ADMIN_PASSWORD is missing or shorter than {} characters", MIN_PASSWORD_LENGTH);
            return new InMemoryUserDetailsManager();
        }
        return new InMemoryUserDetailsManager(User.withUsername(admin.username())
                .password(encoder.encode(admin.password()))
                .roles("ADMIN")
                .build());
    }

    private static RequestMatcher hasSession() {
        return request -> request.getSession(false) != null;
    }

    /** 권한이 모자란 로그인 상태면 맞는 로그인 화면으로. CSRF 토큰 오류는 그대로 403 */
    private static AccessDeniedHandler redirectTo(String path) {
        var forbidden = new AccessDeniedHandlerImpl();
        return (request, response, e) -> {
            if (e instanceof CsrfException) {
                forbidden.handle(request, response, e);
            } else {
                response.sendRedirect(request.getContextPath() + path);
            }
        };
    }

    /** 로그에 남기는 아이디: 줄바꿈 등 제어 문자를 빼고 앞 32자만 */
    static String safe(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replaceAll("\\p{Cntrl}", "?");
        return clean.length() > 32 ? clean.substring(0, 32) + "..." : clean;
    }

    /** 로그인 서비스의 액세스 토큰을 어디에도 저장하지 않는다 */
    static final class DiscardingAuthorizedClientRepository implements OAuth2AuthorizedClientRepository {

        @Override
        public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String clientRegistrationId,
                Authentication principal, HttpServletRequest request) {
            return null;
        }

        @Override
        public void saveAuthorizedClient(OAuth2AuthorizedClient authorizedClient,
                Authentication principal, HttpServletRequest request,
                HttpServletResponse response) {
            // 저장하지 않음
        }

        @Override
        public void removeAuthorizedClient(String clientRegistrationId,
                Authentication principal, HttpServletRequest request,
                HttpServletResponse response) {
            // 저장한 것이 없음
        }
    }
}
