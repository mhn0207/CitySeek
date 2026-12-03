package com.cityseek.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class LoginCodeSenderTest {
    private static final String URL = "https://gateway.example.test/sms";

    @Test
    void webhookAuthenticatesAndTreatsOnlySuccessfulHttpResponsesAsAccepted() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        LoginCodeSender sender = new LoginCodeSender(LoginCodeSender.Mode.WEBHOOK, URL, "test-token", builder.build());
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-token"))
                .andExpect(content().json("{\"phone\":\"13800138000\",\"code\":\"012345\"}"))
                .andRespond(withSuccess());
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TEMPORARY_REDIRECT));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(URL)).andRespond(withException(new IOException("gateway unavailable")));

        assertTrue(sender.send("13800138000", "012345"));
        assertFalse(sender.send("13800138000", "012345"));
        assertFalse(sender.send("13800138000", "012345"));
        assertFalse(sender.send("13800138000", "012345"));
        server.verify();
    }

    @Test
    void localAndDisabledModesNeverContactTheGatewayAndWebhookRequiresHttpsAndCredentials() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.build();
        LoginCodeSender disabled = new LoginCodeSender(LoginCodeSender.Mode.DISABLED, "", "", client);
        assertFalse(disabled.isEnabled());
        assertFalse(disabled.send("13800138000", "012345"));
        assertTrue(new LoginCodeSender(LoginCodeSender.Mode.LOCAL, "", "", client).send("13800138000", "012345"));
        assertThrows(IllegalArgumentException.class,
                () -> new LoginCodeSender(LoginCodeSender.Mode.WEBHOOK, "http://example.test", "token", client));
        assertThrows(IllegalArgumentException.class,
                () -> new LoginCodeSender(LoginCodeSender.Mode.WEBHOOK, URL, "", client));
        server.verify();
    }
}
