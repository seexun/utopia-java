package tech.seexun.jknow.web.knowledge.ingest;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@link PushBodyLimitFilter} 装配（PersonalTokenAuthConfig 同款）：挂 servlet 链最前
 * （HIGHEST_PRECEDENCE，先于 RepeatableFilter 的整体缓冲），内部匹配三条推送路径。
 */
@Configuration
public class PushBodyLimitConfig {

    @Bean
    public FilterRegistrationBean<PushBodyLimitFilter> pushBodyLimitFilterRegistration() {
        FilterRegistrationBean<PushBodyLimitFilter> registration =
                new FilterRegistrationBean<>(new PushBodyLimitFilter());
        registration.setName("pushBodyLimitFilter");
        registration.setOrder(FilterRegistrationBean.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }
}
