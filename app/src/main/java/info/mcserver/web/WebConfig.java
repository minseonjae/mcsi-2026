package info.mcserver.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import info.mcserver.web.visitor.VisitorInterceptor;

@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

    private final VisitorInterceptor visitors;

    public WebConfig(VisitorInterceptor visitors) {
        this.visitors = visitors;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(visitors)
                .addPathPatterns("/", "/server/**", "/rank/**", "/search", "/terms", "/privacy", "/add", "/premium");
    }
}
