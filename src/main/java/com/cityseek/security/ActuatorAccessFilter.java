package com.cityseek.security;

import com.cityseek.utils.RefreshTokenInterceptor;
import com.cityseek.utils.UserHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Actuator has its own handler mapping, outside the MVC controller interceptors. */
public class ActuatorAccessFilter extends OncePerRequestFilter {
    private final RefreshTokenInterceptor sessions;

    public ActuatorAccessFilter(RefreshTokenInterceptor sessions) {
        this.sessions = sessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getRequestURI().equals(request.getContextPath() + "/actuator/health/readiness")
                && ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))) {
            chain.doFilter(request, response);
            return;
        }
        try {
            sessions.restoreSession(request.getHeader("Authorization"));
            if (RoleInterceptor.authorize(UserRole.ADMIN, response)) {
                chain.doFilter(request, response);
            }
        } finally {
            UserHolder.removeUser();
        }
    }
}
