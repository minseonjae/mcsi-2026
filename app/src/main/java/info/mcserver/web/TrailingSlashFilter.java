package info.mcserver.web;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 주소 끝의 "/" 를 떼고 301 로 보낸다 (예: /rank/ → /rank). 옛 사이트가 폴더식 주소를 써서 끝에 "/" 를 붙이는 사람이 많다.
 *
 * <p>GET/HEAD 만 처리한다. 옛 주소(/Server/, /Search/ 처럼 대문자로 시작)는 옛 주소 이동 컨트롤러가
 * 한 번에 새 주소로 보내므로 건드리지 않는다. 첫 글자가 영어 소문자인 주소만 다뤄서
 * "//다른사이트" 같은 주소로 다른 사이트에 보내지는 일이 없게 한다.
 *
 * <p>필터 빈이라 스프링 부트가 모든 주소(/*)에 자동으로 건다. 보안 필터보다 먼저 돌지만 GET/HEAD 의 주소만 바꾸므로 문제없다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class TrailingSlashFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String target = target(request.getMethod(), request.getRequestURI());
        if (target == null) {
            chain.doFilter(request, response);
            return;
        }
        String query = request.getQueryString();
        response.setStatus(HttpServletResponse.SC_MOVED_PERMANENTLY);
        response.setHeader("Location", query == null ? target : target + "?" + query);
    }

    /** 옮길 주소. 옮기지 않을 요청이면 null */
    static String target(String method, String uri) {
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            return null;
        }
        if (uri == null || uri.length() < 3 || !uri.endsWith("/")) {
            return null;
        }
        char first = uri.charAt(1);
        if (uri.charAt(0) != '/' || first < 'a' || first > 'z') {
            return null;
        }
        int end = uri.length();
        while (end > 1 && uri.charAt(end - 1) == '/') {
            end--;
        }
        return uri.substring(0, end);
    }
}
