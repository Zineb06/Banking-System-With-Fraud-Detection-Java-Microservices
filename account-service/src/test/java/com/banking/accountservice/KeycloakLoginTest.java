package com.banking.accountservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import com.banking.accountservice.audit.AuditPublisher;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * logs in to a REAL Keycloak (started in Docker, with keycloak/banking-realm.json imported) and calls
 * account-service with the real tokens. Checks the realm itself (roles, token lifetime, audience,
 * service clients, refresh-token rotation, wrong passwords) and that the service accepts and checks them.
 * Skipped when Docker is not running; it runs in the CI, where Docker is available.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:keycloaklogin",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.kafka.listener.auto-startup=false" })
class KeycloakLoginTest {

    private static final String CUSTOMER = "alice@example.com";
    private static final String CUSTOMER_PASSWORD = "Customer-Test-Pass-1";
    private static final String ADMIN = "admin@banking.local";
    private static final String ADMIN_PASSWORD = "Admin-Test-Pass-1";
    private static final String LOADTEST = "loadtest@banking.local";
    private static final String LOADTEST_PASSWORD = "Loadtest-Test-Pass-1";
    private static final String TRANSACTION_SECRET = "transaction-test-secret";
    private static final String KEYCLOAK_ADMIN_PASSWORD = "keycloak-admin-test";

    @Container
    static final GenericContainer<?> KEYCLOAK = new GenericContainer<>("quay.io/keycloak/keycloak:26.8")
            .withCommand("start-dev", "--import-realm")
            .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
            .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", KEYCLOAK_ADMIN_PASSWORD)
            .withEnv("KC_HEALTH_ENABLED", "true")
            // the same placeholders docker-compose passes from .env
            .withEnv("TRANSACTION_SERVICE_CLIENT_SECRET", TRANSACTION_SECRET)
            .withEnv("FRAUD_SERVICE_CLIENT_SECRET", "fraud-test-secret")
            .withEnv("PAYMENT_SERVICE_CLIENT_SECRET", "payment-test-secret")
            .withEnv("DEMO_CUSTOMER_PASSWORD", CUSTOMER_PASSWORD)
            .withEnv("DEMO_BOB_PASSWORD", "Bob-Martin-Test-Pass-1")
            .withEnv("DEMO_ADMIN_PASSWORD", ADMIN_PASSWORD)
            .withEnv("LOADTEST_PASSWORD", LOADTEST_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath("../keycloak/banking-realm.json"),
                    "/opt/keycloak/data/import/banking-realm.json")
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(10)));

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @MockitoBean // no Kafka in this test
    private AuditPublisher auditPublisher;

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void keycloak(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", KeycloakLoginTest::realmUrl);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> realmUrl() + "/protocol/openid-connect/certs");
    }

    // --- the realm: login, roles, token lifetime --------------------------------------------

    @Test
    void customerLogsInAndGetsAShortLivedTokenForTheBankingApi() throws Exception {
        JsonNode tokens = login(CUSTOMER, CUSTOMER_PASSWORD);
        JsonNode claims = claims(tokens.get("access_token").asString());

        assertThat(claims.get("iss").asString()).isEqualTo(realmUrl());
        assertThat(claims.get("aud").toString()).contains("banking-api");
        assertThat(roles(claims)).contains("CUSTOMER").doesNotContain("ADMIN", "SERVICE");
        assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isEqualTo(300); // 5 minutes
        assertThat(tokens.get("expires_in").asInt()).isEqualTo(300);
    }

    @Test
    void adminGetsTheAdminRole() throws Exception {
        JsonNode claims = claims(login(ADMIN, ADMIN_PASSWORD).get("access_token").asString());

        assertThat(roles(claims)).contains("ADMIN").doesNotContain("SERVICE");
    }

    @Test
    void loadTestUserIsAnOrdinaryCustomerSeparateFromTheDemoUsers() throws Exception {
        JsonNode claims = claims(login(LOADTEST, LOADTEST_PASSWORD).get("access_token").asString());

        assertThat(roles(claims)).contains("CUSTOMER").doesNotContain("ADMIN", "SERVICE");
        assertThat(claims.get("sub").asString())
                .isNotEqualTo(claims(login(CUSTOMER, CUSTOMER_PASSWORD).get("access_token").asString())
                        .get("sub").asString());
    }

    @Test
    void wrongPasswordIsRefused() throws Exception {
        HttpResponse<String> response = tokenRequest(Map.of("grant_type", "password", "client_id", "banking-app",
                "username", CUSTOMER, "password", "not-the-password"));

        // OAuth2 answers a wrong password with 400 "invalid_grant" (no token is issued)
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("invalid_grant");
        assertThat(response.body()).doesNotContain("access_token");
    }

    @Test
    void serviceLogsInWithItsClientSecretAndGetsTheServiceRole() throws Exception {
        JsonNode claims = claims(serviceToken());

        assertThat(roles(claims)).contains("SERVICE").doesNotContain("CUSTOMER", "ADMIN");
        assertThat(claims.get("aud").toString()).contains("banking-api");
    }

    @Test
    void serviceWithAWrongSecretIsRefused() throws Exception {
        HttpResponse<String> response = tokenRequest(Map.of("grant_type", "client_credentials",
                "client_id", "transaction-service", "client_secret", "wrong-secret"));

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void aRefreshTokenWorksOnlyOnce() throws Exception {
        String refreshToken = login(CUSTOMER, CUSTOMER_PASSWORD).get("refresh_token").asString();
        Map<String, String> refresh = Map.of("grant_type", "refresh_token", "client_id", "banking-app",
                "refresh_token", refreshToken);

        assertThat(tokenRequest(refresh).statusCode()).isEqualTo(200);
        assertThat(tokenRequest(refresh).statusCode()).isEqualTo(400); // already used: refused
    }

    @Test
    void aNewUserBecomesACustomer() throws Exception {
        String adminToken = JSON.readTree(post(keycloakUrl() + "/realms/master/protocol/openid-connect/token",
                form(Map.of("grant_type", "password", "client_id", "admin-cli", "username", "admin",
                        "password", KEYCLOAK_ADMIN_PASSWORD)), null).body()).get("access_token").asString();
        String newUser = """
                {"username":"bob@example.com","email":"bob@example.com","enabled":true,"emailVerified":true,
                 "firstName":"Bob","lastName":"Test",
                 "credentials":[{"type":"password","value":"Bob-Test-Pass-1","temporary":false}]}""";
        HttpResponse<String> created = HTTP.send(HttpRequest.newBuilder(URI.create(keycloakUrl()
                + "/admin/realms/banking/users"))
                .header("Authorization", "Bearer " + adminToken).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(newUser)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(201);

        JsonNode claims = claims(login("bob@example.com", "Bob-Test-Pass-1").get("access_token").asString());

        assertThat(roles(claims)).contains("CUSTOMER").doesNotContain("ADMIN", "SERVICE");
    }

    // --- account-service with the real tokens --------------------------------------------

    @Test
    void customerCreatesAnAccountAndSeesOnlyTheirOwn() throws Exception {
        String token = login(CUSTOMER, CUSTOMER_PASSWORD).get("access_token").asString();

        HttpResponse<String> created = post(api("/api/v1/accounts"), """
                {"accountHolderName":"Alice","email":"alice-kc@example.com","phone":"0600000001",
                 "accountType":"SAVINGS","initialDeposit":500}""", token);
        assertThat(created.statusCode()).isEqualTo(201);
        String accountNumber = JSON.readTree(created.body()).get("accountNumber").asString();
        String ownerId = JSON.readTree(created.body()).get("ownerId").asString();
        assertThat(ownerId).isEqualTo(claims(token).get("sub").asString());

        HttpResponse<String> mine = get(api("/api/v1/accounts/mine"), token);
        assertThat(mine.statusCode()).isEqualTo(200);
        assertThat(mine.body()).contains(accountNumber);

        // an admin may read any account
        String adminToken = login(ADMIN, ADMIN_PASSWORD).get("access_token").asString();
        assertThat(get(api("/api/v1/accounts/" + accountNumber), adminToken).statusCode()).isEqualTo(200);
    }

    @Test
    void onlyAServiceTokenMayMoveMoneyDirectly() throws Exception {
        String customerToken = login(CUSTOMER, CUSTOMER_PASSWORD).get("access_token").asString();
        String accountNumber = JSON.readTree(post(api("/api/v1/accounts"), """
                {"accountHolderName":"Alice","email":"alice-deduct@example.com","phone":"0600000001",
                 "accountType":"SAVINGS","initialDeposit":500}""", customerToken).body())
                .get("accountNumber").asString();
        String deduct = api("/api/v1/accounts/" + accountNumber + "/deduct?amount=10");

        assertThat(put(deduct, customerToken).statusCode()).isEqualTo(403);
        assertThat(put(deduct, serviceToken()).statusCode()).isEqualTo(200);
    }

    @Test
    void requestsWithoutAValidTokenAreRejected() throws Exception {
        assertThat(get(api("/api/v1/accounts/mine"), null).statusCode()).isEqualTo(401);
        assertThat(get(api("/api/v1/accounts/mine"), "not.a.jwt").statusCode()).isEqualTo(401);

        // a token signed by Keycloak but altered afterwards (here: its payload) is refused
        String token = login(CUSTOMER, CUSTOMER_PASSWORD).get("access_token").asString();
        String[] parts = token.split("\\.");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                        .replace("\"CUSTOMER\"", "\"ADMIN\"").getBytes(StandardCharsets.UTF_8));
        assertThat(get(api("/api/v1/accounts/mine"), parts[0] + "." + forgedPayload + "." + parts[2])
                .statusCode()).isEqualTo(401);
    }

    // --- helpers -------------------------------------------------------------------------

    private static String keycloakUrl() {
        return "http://" + KEYCLOAK.getHost() + ":" + KEYCLOAK.getMappedPort(8080);
    }

    private static String realmUrl() {
        return keycloakUrl() + "/realms/banking";
    }

    private String api(String path) {
        return "http://localhost:" + port + path;
    }

    private static JsonNode login(String username, String password) throws Exception {
        HttpResponse<String> response = tokenRequest(Map.of("grant_type", "password", "client_id", "banking-app",
                "username", username, "password", password));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static String serviceToken() throws Exception {
        HttpResponse<String> response = tokenRequest(Map.of("grant_type", "client_credentials",
                "client_id", "transaction-service", "client_secret", TRANSACTION_SECRET));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body()).get("access_token").asString();
    }

    private static HttpResponse<String> tokenRequest(Map<String, String> fields) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(realmUrl() + "/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String form(Map<String, String> fields) {
        return new LinkedHashMap<>(fields).entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private static JsonNode claims(String jwt) {
        return JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    private static String roles(JsonNode claims) {
        return claims.path("realm_access").path("roles").toString();
    }

    private static HttpResponse<String> get(String url, String token) throws Exception {
        return HTTP.send(request(url, token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> put(String url, String token) throws Exception {
        return HTTP.send(request(url, token).PUT(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String url, String body, String token) throws Exception {
        HttpRequest.Builder builder = request(url, token).POST(HttpRequest.BodyPublishers.ofString(body));
        builder.header("Content-Type", body.startsWith("{") ? "application/json"
                : "application/x-www-form-urlencoded");
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder request(String url, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }
}
