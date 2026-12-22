package com.banking.apigateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.sun.net.httpserver.HttpServer;

import reactor.core.publisher.Mono;

/**
 * Sends real requests through the gateway to small fake services.
 * Keycloak is replaced by a fake token checker: "good-token" is valid, anything else is not.
 * Redis is not needed: the gateway lets requests through when it can't reach Redis.
 */
// the limits are pinned to their defaults, so load-test values in a local .env can't change the result
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "GATEWAY_RATE_LIMIT_PER_SECOND=10", "GATEWAY_RATE_LIMIT_BURST=20", "GATEWAY_PAYMENT_RATE_LIMIT_PER_SECOND=5",
        "CORS_ALLOWED_ORIGINS=http://localhost:3000, https://*.vercel.app" })
class GatewayRoutesTest {

    private static final HttpServer ACCOUNT = fakeService("account-service");
    private static final HttpServer TRANSACTION = fakeService("transaction-service");
    private static final HttpServer PAYMENT = fakeService("payment-service");
    private static final HttpServer AUDIT = fakeService("audit-service");

    @Autowired
    private RedisRateLimiter rateLimiter;

    @MockitoBean
    private ReactiveJwtDecoder jwtDecoder;

    @Value("${local.server.port}")
    private int gatewayPort;

    @DynamicPropertySource
    static void serviceUrls(DynamicPropertyRegistry registry) {
        registry.add("ACCOUNT_SERVICE_URL", () -> url(ACCOUNT));
        registry.add("TRANSACTION_SERVICE_URL", () -> url(TRANSACTION));
        registry.add("PAYMENT_SERVICE_URL", () -> url(PAYMENT));
        registry.add("AUDIT_SERVICE_URL", () -> url(AUDIT));
    }

    @BeforeEach
    void fakeKeycloak() {
        when(jwtDecoder.decode(anyString())).thenAnswer(call -> "good-token".equals(call.getArgument(0))
                ? Mono.just(Jwt.withTokenValue("good-token").header("alg", "RS256").subject("alice-id")
                        .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build())
                : Mono.error(new BadJwtException("invalid token")));
    }

    @AfterAll
    static void stopFakeServices() {
        List.of(ACCOUNT, TRANSACTION, PAYMENT, AUDIT).forEach(server -> server.stop(0));
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/accounts,                account-service,     10",
            "/api/v1/accounts/111/balance,    account-service,     10",
            "/api/v1/transactions/transfer,   transaction-service, 10",
            "/api/v1/payments/create-order,   payment-service,     5",
            "/api/v1/audit/events,            audit-service,       10"
    })
    void requestWithTokenReachesTheRightServiceWithItsRateLimit(String path, String service, int requestsPerSecond)
            throws Exception {
        HttpResponse<String> response = send("GET", path, "good-token");

        assertThat(response.statusCode()).isEqualTo(200);
        // the token is passed on, so the service can check it again
        assertThat(response.body()).isEqualTo(service + " " + path + " token=Bearer good-token");
        assertThat(rateLimiter.getConfig().get(service).getReplenishRate()).isEqualTo(requestsPerSecond);
        assertThat(rateLimiter.getConfig().get(service).getBurstCapacity()).isEqualTo(20);
    }

    @ParameterizedTest
    @ValueSource(strings = { "/api/v1/accounts/111/balance", "/api/v1/transactions/tx-1", "/api/v1/payments/x",
            "/api/v1/audit/events" })
    void requestWithoutTokenIsRejectedWith401(String path) throws Exception {
        assertThat(send("GET", path, null).statusCode()).isEqualTo(401);
    }

    @Test
    void invalidTokenIsRejectedWith401() throws Exception {
        assertThat(send("GET", "/api/v1/accounts/111/balance", "forged-token").statusCode()).isEqualTo(401);
    }

    @Test
    void razorpayWebhookNeedsNoToken() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/payments/webhook", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).startsWith("payment-service /api/v1/payments/webhook");
    }

    @ParameterizedTest
    @ValueSource(strings = { "/api/v1/accounts/111/deduct", "/api/v1/accounts/111/credit" })
    void internalMoneyEndpointsAreBlockedEvenWithAToken(String path) throws Exception {
        assertThat(send("PUT", path + "?amount=1000000", "good-token").statusCode()).isEqualTo(403);
    }

    @Test
    void unknownPathIsNotFound() throws Exception {
        assertThat(send("GET", "/api/v1/unknown", "good-token").statusCode()).isEqualTo(404);
    }

    @Test
    void healthCheckIsPublic() throws Exception {
        assertThat(send("GET", "/actuator/health", null).statusCode()).isNotIn(401, 403);
    }

    // ---------------------------------------------------------------- CORS (web frontend)

    @ParameterizedTest
    @ValueSource(strings = { "http://localhost:3000", "https://banking-front.vercel.app" })
    void preflightFromTheFrontendIsAllowedWithoutAToken(String origin) throws Exception {
        HttpResponse<String> response = preflight("/api/v1/transactions/transfer", origin, "POST");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).hasValue(origin);
        assertThat(response.headers().firstValue("Access-Control-Allow-Methods").orElse("")).contains("POST");
        assertThat(response.headers().firstValue("Access-Control-Allow-Headers").orElse("").toLowerCase())
                .contains("authorization");
        // tokens are sent in a header, never as cookies
        assertThat(response.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
    }

    @Test
    void preflightFromAnUnknownOriginIsRejected() throws Exception {
        HttpResponse<String> response = preflight("/api/v1/accounts/mine", "https://evil.example.com", "GET");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    @Test
    void requestFromTheFrontendGetsTheAllowOriginHeaderOnce() throws Exception {
        HttpResponse<String> response = send("GET", "/api/v1/accounts/mine", "good-token",
                "Origin", "http://localhost:3000");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Access-Control-Allow-Origin")).containsExactly("http://localhost:3000");
    }

    @Test
    void corsDoesNotBypassAuthentication() throws Exception {
        HttpResponse<String> response = send("GET", "/api/v1/accounts/mine", null, "Origin", "http://localhost:3000");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> preflight(String path, String origin, String method) throws Exception {
        return send("OPTIONS", path, null,
                "Origin", origin,
                "Access-Control-Request-Method", method,
                "Access-Control-Request-Headers", "authorization,content-type");
    }

    private HttpResponse<String> send(String method, String path, String token, String... headers)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Answers every request with its own name, the path it received and the token it was given. */
    private static HttpServer fakeService(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = (name + " " + exchange.getRequestURI().getPath()
                        + " token=" + exchange.getRequestHeaders().getFirst("Authorization")).getBytes();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
