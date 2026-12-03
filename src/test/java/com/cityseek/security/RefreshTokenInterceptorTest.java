package com.cityseek.security;

import com.cityseek.dto.UserDTO;
import com.cityseek.mapper.UserMapper;
import com.cityseek.utils.RefreshTokenInterceptor;
import com.cityseek.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RefreshTokenInterceptorTest {
    @AfterEach
    void clearThread() {
        UserHolder.removeUser();
    }

    @Test
    @SuppressWarnings("unchecked")
    void identityIsEmptyWhenRenewalFailsOrSessionDisappears() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.entries("login:token:session")).thenReturn(Map.of("id", "1", "role", "ADMIN"));
        when(redis.expire("login:token:session", 30L, TimeUnit.MINUTES))
                .thenThrow(new IllegalStateException("renewal failed")).thenReturn(false);
        var sessions = new RefreshTokenInterceptor(redis, mock(UserMapper.class));

        UserHolder.saveUser(new UserDTO());
        assertThrows(IllegalStateException.class, () -> sessions.restoreSession("session"));
        assertNull(UserHolder.getUser());
        sessions.restoreSession("session");
        assertNull(UserHolder.getUser());
        UserHolder.saveUser(new UserDTO());
        sessions.restoreSession(null);
        assertNull(UserHolder.getUser());
    }

    @Test
    @SuppressWarnings("unchecked")
    void ordinarySessionsSkipRoleLookupAndAFailedAdministratorLookupDoesNotBindIdentity() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        UserMapper users = mock(UserMapper.class);
        when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.entries("login:token:session")).thenReturn(
                Map.of("id", "1", "role", "USER"), Map.of("id", "1", "role", "ADMIN"));
        when(redis.expire("login:token:session", 30L, TimeUnit.MINUTES)).thenReturn(true);
        var sessions = new RefreshTokenInterceptor(redis, users);

        sessions.restoreSession("session");
        assertEquals(UserRole.USER, UserHolder.getUser().getRole());
        verifyNoInteractions(users);

        when(users.findRoleById(1L)).thenThrow(new IllegalStateException("database unavailable"));
        assertThrows(IllegalStateException.class, () -> sessions.restoreSession("session"));
        assertNull(UserHolder.getUser());
    }
}
