package com.banking.apigateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

/**
 * Sends real requests through the gateway to small fake services.
 * Redis is not needed: the gateway lets requests through when it can't reach Redis.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayRoutesTest {

    private static final HttpServer ACCOUNT = fakeService("account-service");
    private static final HttpServer TRANSACTION = fakeService("transaction-service");
    private static final HttpServer PAYMENT = fakeService("payment-service");

    @Autowired
    private RedisRateLimiter rateLimiter;

    @Value("${local.server.port}")
    private int gatewayPort;

    @DynamicPropertySource
    static void serviceUrls(DynamicPropertyRegistry registry) {
        registry.add("ACCOUNT_SERVICE_URL", () -> url(ACCOUNT));
        registry.add("TRANSACTION_SERVICE_URL", () -> url(TRANSACTION));
        registry.add("PAYMENT_SERVICE_URL", () -> url(PAYMENT));
    }

    @AfterAll
    static void stopFakeServices() {
        List.of(ACCOUNT, TRANSACTION, PAYMENT).forEach(server -> server.stop(0));
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/accounts,                account-service,     10",
            "/api/v1/accounts/111/balance,    account-service,     10",
            "/api/v1/transactions/transfer,   transaction-service, 10",
            "/api/v1/payments/webhook,        payment-service,     5"
    })
    void requestReachesTheRightServiceWithItsRateLimit(String path, String service, int requestsPerSecond)
            throws Exception {
        HttpResponse<String> response = get(path);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(service + " " + path);
        assertThat(rateLimiter.getConfig().get(service).getReplenishRate()).isEqualTo(requestsPerSecond);
        assertThat(rateLimiter.getConfig().get(service).getBurstCapacity()).isEqualTo(20);
    }

    @Test
    void unknownPathIsNotFound() throws Exception {
        assertThat(get("/api/v1/unknown").statusCode()).isEqualTo(404);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Answers every request with its own name and the path it received. */
    private static HttpServer fakeService(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = (name + " " + exchange.getRequestURI().getPath()).getBytes();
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
