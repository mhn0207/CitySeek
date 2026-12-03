package com.cityseek.utils;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import com.cityseek.dto.UserDTO;
import com.cityseek.mapper.UserMapper;
import com.cityseek.security.UserRole;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.cityseek.utils.RedisConstants.LOGIN_USER_KEY;
import static com.cityseek.utils.RedisConstants.LOGIN_USER_TTL;

@Component
public class RefreshTokenInterceptor implements HandlerInterceptor {

    private final StringRedisTemplate stringRedisTemplate;
    private final UserMapper users;

    public RefreshTokenInterceptor(StringRedisTemplate stringRedisTemplate, UserMapper users) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.users = users;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        restoreSession(request.getHeader("authorization"));
        return true;
    }

    public void restoreSession(String authorization) {
        UserHolder.removeUser();
        String token = normalizeToken(authorization);
        if (StrUtil.isBlank(token)) {
            return;
        }
        String key = LOGIN_USER_KEY + token;
        Map<Object, Object> userMap = stringRedisTemplate.opsForHash().entries(key);
        if (userMap.isEmpty()) {
            return;
        }
        UserDTO userDTO = BeanUtil.fillBeanWithMap(userMap, new UserDTO(), false);
        if (userDTO.getId() == null || !Boolean.TRUE.equals(
                stringRedisTemplate.expire(key, LOGIN_USER_TTL, TimeUnit.MINUTES))) {
            return;
        }
        userDTO.setRole(UserRole.USER);
        // An ADMIN session is a candidate for privilege. The database is authoritative on each request.
        if (UserRole.ADMIN.name().equals(userMap.get("role"))) {
            String role = users.findRoleById(userDTO.getId());
            if (role == null) {
                return;
            }
            if (UserRole.ADMIN.name().equals(role)) {
                userDTO.setRole(UserRole.ADMIN);
            }
        }
        UserHolder.saveUser(userDTO);
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserHolder.removeUser();
    }

    private String normalizeToken(String authorization) {
        if (StrUtil.isBlank(authorization)) {
            return authorization;
        }
        return authorization.startsWith("Bearer ") ? authorization.substring(7).trim() : authorization.trim();
    }
}
