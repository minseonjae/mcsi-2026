package info.mcserver.web.visitor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import info.mcserver.web.ClientIp;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 화면(HTML) GET 요청만 방문자로 센다. 아이콘, css/js, 헬스체크는 제외 */
@Component
public class VisitorInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(VisitorInterceptor.class);

    private final VisitorCounter counter;

    public VisitorInterceptor(VisitorCounter counter) {
        this.counter = counter;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("GET".equals(request.getMethod())) {
            try {
                counter.record(ClientIp.of(request), request.getHeader("User-Agent"));
            } catch (RuntimeException e) {
                log.debug("visitor count failed", e); // 방문자 수 때문에 화면이 실패하면 안 된다
            }
        }
        return true;
    }
}
