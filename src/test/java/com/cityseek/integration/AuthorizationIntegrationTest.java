package com.cityseek.integration;

import com.cityseek.dto.LoginFormDTO;
import com.cityseek.dto.Result;
import com.cityseek.security.UserRole;
import com.cityseek.service.IUserService;
import com.cityseek.service.LoginCodeSender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.cityseek.utils.RedisConstants.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "app.login-code.mode=local")
@AutoConfigureObservability
@Testcontainers(disabledWithoutDocker = true)
class AuthorizationIntegrationTest extends ContainerIntegrationTest {

    @LocalServerPort
    private int port;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private ApplicationContext context;
    @Autowired
    private IUserService userService;
    @MockitoSpyBean
    private LoginCodeSender loginCodeSender;

    @Test
    void publicReadinessWaitsForInitializationAndOnlyPublishesStatus() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port + "/actuator/health";
        HttpRequest readiness = HttpRequest.newBuilder(URI.create(base + "/readiness")).GET().build();
        var body = HttpResponse.BodyHandlers.ofString();
        assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(base)).GET().build(), body).statusCode());
        seedSession("readiness-user", 2L, UserRole.USER);
        seedSession("readiness-admin", 1L, UserRole.ADMIN);
        var metrics = URI.create("http://127.0.0.1:" + port + "/actuator/prometheus");
        assertEquals(403, client.send(HttpRequest.newBuilder(metrics)
                .header("Authorization", "Bearer readiness-user").GET().build(), body).statusCode());
        assertEquals(200, client.send(HttpRequest.newBuilder(metrics)
                .header("Authorization", "Bearer readiness-admin").GET().build(), body).statusCode());
        try {
            AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
            assertEquals(503, client.send(readiness, body).statusCode());
        } finally {
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        }
        var ready = client.send(readiness, body);
        assertEquals(200, ready.statusCode());
        assertEquals(objectMapper.readTree("{\"status\":\"UP\"}"), objectMapper.readTree(ready.body()));
    }

    @Test
    void failedDeliveryRevokesOnlyTheIssueAndAllowsRetryThenSingleUseLogin() {
        String phone = "13800138000";
        doReturn(false).doCallRealMethod().when(loginCodeSender).send(anyString(), anyString());
        assertFalse(userService.sendCode(phone).getSuccess());
        assertFalse(redisTemplate.hasKey(LOGIN_CODE_KEY + phone));
        assertFalse(redisTemplate.hasKey(LOGIN_CODE_COOLDOWN_KEY + phone));

        Result sent = userService.sendCode(phone);
        assertTrue(sent.getSuccess());
        assertNull(sent.getData());
        String code = redisTemplate.opsForValue().get(LOGIN_CODE_KEY + phone);
        assertNotNull(code);
        assertTrue(code.matches("[0-9]{6}"));
        assertFalse(userService.sendCode(phone).getSuccess());
        LoginFormDTO form = new LoginFormDTO();
        form.setPhone(phone);
        form.setCode(code);
        assertTrue(userService.login(form).getSuccess());
        assertFalse(userService.login(form).getSuccess());
    }

    @Test
    void onlyAdministratorCanCreateShop() throws Exception {
        seedSession("normal-user", 2L, UserRole.USER);
        seedSession("administrator", 1L, UserRole.ADMIN);
        String body = """
                {"name":"authorized shop","typeId":1,"images":"/shop.jpg",
                 "address":"authorized address","x":120.1,"y":30.2,
                 "sold":999,"comments":999,"score":50}
                """;

        assertEquals(403, postShop("normal-user", body).statusCode());
        HttpResponse<String> adminResponse = postShop("administrator", body);
        assertEquals(200, adminResponse.statusCode());
        long shopId = objectMapper.readTree(adminResponse.body()).path("data").asLong();
        Map<String, Object> statistics = jdbcTemplate.queryForMap(
                "SELECT sold, comments, score FROM tb_shop WHERE id = ?", shopId);
        assertEquals(0, ((Number) statistics.get("sold")).intValue());
        assertEquals(0, ((Number) statistics.get("comments")).intValue());
        assertEquals(0, ((Number) statistics.get("score")).intValue());
    }

    private HttpResponse<String> postShop(String token, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/shop"))
                .header("Authorization", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return HttpClient.newHttpClient().send(
                request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void seedSession(String token, long userId, UserRole role) {
        redisTemplate.opsForHash().putAll(LOGIN_USER_KEY + token, Map.of(
                "id", Long.toString(userId),
                "nickName", "integration-user-" + userId,
                "icon", "",
                "role", role.name()));
        redisTemplate.expire(LOGIN_USER_KEY + token, 30, TimeUnit.MINUTES);
    }
}
