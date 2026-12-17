package io.nocode.framework.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Exposes the workspace script at both {@code /js/app.js} (existing markup) and
 * {@code /app.js} (documented public asset) without duplicating the file.
 */
@Configuration(proxyBeanMethods = false)
public class StaticResourceConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/app.js")
                .addResourceLocations("classpath:/static/js/");
    }
}
