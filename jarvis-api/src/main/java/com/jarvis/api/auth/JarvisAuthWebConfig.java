package com.jarvis.api.auth;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class JarvisAuthWebConfig implements WebMvcConfigurer {

    private final JarvisAuthInterceptor interceptor;

    public JarvisAuthWebConfig(JarvisAuthInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/api/**", "/actuator", "/actuator/**");
    }
}
