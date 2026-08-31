package com.dy.liveauction.api.config;

import com.dy.liveauction.api.auth.JwtAuthFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 过滤器注册配置 — 显式控制 JWT 过滤器的生效范围与优先级，
 * 避免 @Component Filter 被自动注册后与其他过滤器顺序冲突
 */
@Configuration
@RequiredArgsConstructor
public class FilterConfig {

    private final JwtAuthFilter jwtAuthFilter;

    /**
     * 将 JWT 过滤器注册到 /* 全路径，order=1 保证最先执行，
     * 后续业务异常都能拿到已解析的 userId/role
     *
     * @return 过滤器注册 Bean
     */
    @Bean
    public FilterRegistrationBean<JwtAuthFilter> registerJwtFilter() {
        FilterRegistrationBean<JwtAuthFilter> reg = new FilterRegistrationBean<>();
        reg.setFilter(jwtAuthFilter);
        reg.addUrlPatterns("/*");
        reg.setOrder(1);
        return reg;
    }
}
