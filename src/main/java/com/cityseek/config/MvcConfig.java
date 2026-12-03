package com.cityseek.config;

import com.cityseek.security.RoleInterceptor;
import com.cityseek.mapper.UploadFileMapper;
import com.cityseek.security.ActuatorAccessFilter;
import com.cityseek.utils.LoginInterceptor;
import com.cityseek.utils.RefreshTokenInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import jakarta.annotation.Resource;
import java.nio.file.Paths;


@Configuration
public class MvcConfig implements WebMvcConfigurer {

    @Resource
    private RefreshTokenInterceptor sessions;
    @Value("${app.upload-dir:./data/images}")
    private String uploadDir;
    @Resource
    private UploadFileMapper uploadFileMapper;

    @Bean
    FilterRegistrationBean<ActuatorAccessFilter> actuatorAccessFilter() {
        var filter = new ActuatorAccessFilter(sessions);
        var registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/actuator", "/actuator/*");
        return registration;
    }


    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new LoginInterceptor()).addPathPatterns("/**")
                .excludePathPatterns("/actuator/health/readiness").order(1);
        registry.addInterceptor(new RoleInterceptor()).addPathPatterns("/**")
                .excludePathPatterns("/actuator/health/readiness").order(2);
        registry.addInterceptor(sessions).addPathPatterns("/**").order(0);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Paths.get(uploadDir).toAbsolutePath().normalize().toUri().toString();
        if (!location.endsWith("/")) {
            location += "/";
        }
        registry.addResourceHandler("/blogs/**").addResourceLocations(location)
                .resourceChain(false).addResolver(new UploadResourceResolver(uploadFileMapper));
    }
}
