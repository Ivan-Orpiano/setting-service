package com.accart.setting;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettingServiceApplicationTests {
    private static final String ROOT = "/api/v1/settings";
    private static final String PROFILE = ROOT + "/profile";
    private static final AtomicInteger checks = new AtomicInteger();
    private static volatile int authStatus;
    private static HttpServer auth;
    @Autowired MockMvc mvc;

    @DynamicPropertySource
    static void startAuth(DynamicPropertyRegistry properties) throws IOException {
        auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        auth.createContext("/api/v1/auth/settings/identity", request -> {
            checks.incrementAndGet();
            try (request) {
                int status = "Bearer live".equals(request.getRequestHeaders().getFirst("Authorization"))
                        ? authStatus : 401;
                byte[] identity = """
                        {"id":"2bbb7fc0-e5f7-4fe3-a7c8-b44244100cf7","sessionId":"21215596-a008-4943-9454-2692c6cfb3a8",
                         "email":"shopper@example.test","emailVerified":true,"fullName":"Ana","phone":null}
                        """.getBytes(UTF_8);
                request.getResponseHeaders().add("Content-Type", "application/json");
                request.sendResponseHeaders(status, status == 200 ? identity.length : -1);
                if (status == 200) request.getResponseBody().write(identity);
            }
        });
        auth.createContext("/api/v1/auth/password/forgot", request -> {
            try (request) {
                boolean anonymous = !request.getRequestHeaders().containsKey("Authorization");
                request.getRequestBody().readAllBytes();
                request.getResponseHeaders().add("Retry-After", "60");
                request.sendResponseHeaders(anonymous ? 429 : 401, -1);
            }
        });
        auth.start();
        properties.add("settings.auth-url", () -> "http://127.0.0.1:" + auth.getAddress().getPort());
    }

    @BeforeEach
    void reset() {
        checks.set(0);
        authStatus = 200;
    }

    @AfterAll
    static void stopAuth() {
        auth.stop(0);
    }

    @Test
    void identityCannotBeSuppliedByTheCallerOrReusedAfterLogout() throws Exception {
        mvc.perform(get(PROFILE).header("X-User-Id", "123")).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT + "/security/logout-all")).andExpect(status().isUnauthorized());
        mvc.perform(get(PROFILE).header("Authorization", "Basic invalid")).andExpect(status().isUnauthorized());
        assertThat(checks.get()).isZero();
        mvc.perform(get(PROFILE).header("Authorization", "Bearer live")).andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Ana")).andExpect(jsonPath("$.sessionId").doesNotExist());
        authStatus = 401;
        mvc.perform(get(PROFILE).header("Authorization", "Bearer live")).andExpect(status().isUnauthorized());
        authStatus = 500;
        mvc.perform(get(PROFILE).header("Authorization", "Bearer live")).andExpect(status().isServiceUnavailable());
        assertThat(checks.get()).isEqualTo(3);
    }

    @Test
    void publicPolicyAndRecoveryIgnoreStaleCredentialsAndKeepThrottling() throws Exception {
        mvc.perform(get(ROOT + "/privacy/policy").header("Authorization", "Bearer stale"))
                .andExpect(status().isOk());
        mvc.perform(post(ROOT + "/security/password/forgot").header("Authorization", "Bearer stale")
                        .contentType(APPLICATION_JSON).content("{\"email\":\"ana@example.test\"}"))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "60"))
                .andExpect(content().string(not(containsString("ana@example.test"))));
        assertThat(checks.get()).isZero();
    }

    @Test
    void corsOnlyAllowsConfiguredOrigins() throws Exception {
        mvc.perform(options(PROFILE).header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "PUT"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        mvc.perform(options(PROFILE).header("Origin", "https://other.example.test")
                        .header("Access-Control-Request-Method", "PUT"))
                .andExpect(status().isForbidden());
    }
}
