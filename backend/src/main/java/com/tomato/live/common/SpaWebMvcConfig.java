package com.tomato.live.common;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Forwards React Router client-side routes to static index.html when the frontend
 * is served directly from file:./static/ inside the standalone Deployment folder.
 * Keeps /api/**, /docs, /swagger-ui/**, /v3/api-docs/**, and /actuator/** untouched.
 */
@Configuration
public class SpaWebMvcConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName("forward:/index.html");
        registry.addViewController("/ops").setViewName("forward:/index.html");
        registry.addViewController("/track").setViewName("forward:/index.html");
        registry.addViewController("/track/{orderId}").setViewName("forward:/index.html");
        registry.addViewController("/kitchen").setViewName("forward:/index.html");
        registry.addViewController("/rider").setViewName("forward:/index.html");
    }
}
