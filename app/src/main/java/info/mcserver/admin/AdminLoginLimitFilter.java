package info.mcserver.admin;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import info.mcserver.add.AttemptLimiter;
import info.mcserver.web.ClientIp;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 관리자 로그인 시도 횟수 제한. POST /admin/login 을 IP 별로 세고, 넘으면 429 로 막는다.
 * 전체 잠금은 하지 않는다 (누구나 관리자를 잠가 버릴 수 있게 되므로).
 */
class AdminLoginLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AdminLoginLimitFilter.class);
    private static final RequestMatcher LOGIN = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/admin/login");

    private final AttemptLimiter limiter;

    AdminLoginLimitFilter(AttemptLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (LOGIN.matches(request)) {
            String ip = ClientIp.of(request);
            if (!limiter.tryAcquire(ip)) {
                log.warn("admin login blocked: too many attempts from {}", ip);
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setHeader("Retry-After", Long.toString(SecurityConfig.ADMIN_LOGIN_WINDOW.toSeconds()));
                response.setContentType("text/plain;charset=UTF-8");
                response.getWriter().write("로그인 시도가 너무 많습니다. 10분 뒤에 다시 시도해 주세요.");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
