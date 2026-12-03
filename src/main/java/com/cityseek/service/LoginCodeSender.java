package com.cityseek.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

@Component
public class LoginCodeSender {
    public enum Mode { DISABLED, LOCAL, WEBHOOK }

    private final Mode mode;
    private final URI webhook;
    private final String token;
    private final RestClient client;

    @Autowired
    public LoginCodeSender(@Value("${app.login-code.mode:disabled}") String mode,
                           @Value("${app.login-code.webhook-url:}") String url,
                           @Value("${app.login-code.webhook-token:}") String token) {
        this(Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT)), url, token, createClient());
    }

    LoginCodeSender(Mode mode, String url, String token, RestClient client) {
        this.mode = mode;
        this.webhook = mode == Mode.WEBHOOK ? URI.create(url) : null;
        if (mode == Mode.WEBHOOK && (!"https".equalsIgnoreCase(webhook.getScheme())
                || webhook.getHost() == null || webhook.getUserInfo() != null || webhook.getFragment() != null
                || token.isBlank())) {
            throw new IllegalArgumentException("短信 webhook 需要有效的 HTTPS 地址和认证令牌");
        }
        this.token = token;
        this.client = client;
    }

    private static RestClient createClient() {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().requestFactory(factory).build();
    }

    public boolean isEnabled() {
        return mode != Mode.DISABLED;
    }

    public boolean send(String phone, String code) {
        if (mode != Mode.WEBHOOK) {
            return mode == Mode.LOCAL;
        }
        try {
            return Boolean.TRUE.equals(client.post().uri(webhook).contentType(MediaType.APPLICATION_JSON)
                    .headers(headers -> headers.setBearerAuth(token))
                    .body(Map.of("phone", phone, "code", code))
                    .exchange((request, response) -> response.getStatusCode().is2xxSuccessful()));
        } catch (RestClientException exception) {
            return false;
        }
    }
}
