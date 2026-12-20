package com.blanketrun.security;

import com.blanketrun.controller.*;
import com.blanketrun.dto.DashboardResponse;
import com.blanketrun.service.*;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {
        HealthController.class,
        DashboardController.class,
        DonationController.class,
        ClaimController.class,
        ShelterController.class,
        VolunteerDonationRequestController.class
})
@Import(SecurityConfig.class)
class CognitoJwtCryptoSecurityTest {

    private static final String CLIENT_ID = "1v5fcj2r8t1k053ivf8504mtae";

    private static HttpServer jwksServer;
    private static String issuerUri;
    private static RSAKey signingKey;
    private static RSAKey wrongKey;

    @Autowired
    private MockMvc mvc;

    @MockBean
    private DashboardService dashboardService;

    @MockBean
    private StockService stockService;

    @MockBean
    private ClaimService claimService;

    @MockBean
    private ShelterService shelterService;

    @MockBean
    private VolunteerDonationRequestService volunteerDonationRequestService;

    @MockBean
    private ClusterService clusterService;

    @MockBean
    private WorkflowService workflowService;

    @MockBean
    private WorkflowExtrasService workflowExtrasService;

    @BeforeAll
    static void startMockJwksServer() throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("cognito-test-key-1").generate();
        wrongKey = new RSAKeyGenerator(2048).keyID("cognito-test-key-1").generate();

        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = jwksServer.getAddress().getPort();
        issuerUri = "http://127.0.0.1:" + port + "/pool";

        String oidcJson = """
                {
                  "issuer": "%s",
                  "jwks_uri": "%s/.well-known/jwks.json"
                }
                """.formatted(issuerUri, issuerUri);
        String jwksJson = new JWKSet(signingKey.toPublicJWK()).toString();

        jwksServer.createContext("/pool/.well-known/openid-configuration", exchange -> {
            byte[] bytes = oidcJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        jwksServer.createContext("/pool/.well-known/jwks.json", exchange -> {
            byte[] bytes = jwksJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        jwksServer.start();
    }

    @AfterAll
    static void stopMockJwksServer() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void configureIssuer(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> issuerUri);
        registry.add("cognito.client-id", () -> CLIENT_ID);
    }

    private static String signJwt(
            RSAKey key,
            String issuer,
            Instant expiresAt,
            String tokenUse,
            String clientId,
            List<String> groups
    ) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .subject("user-123")
                .issuer(issuer)
                .issueTime(Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(Date.from(expiresAt))
                .claim("token_use", tokenUse)
                .claim("client_id", clientId);

        if (groups != null) {
            claims.claim("cognito:groups", groups);
        }

        SignedJWT signedJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .keyID(key.getKeyID())
                        .type(JOSEObjectType.JWT)
                        .build(),
                claims.build()
        );
        signedJwt.sign(new RSASSASigner(key));
        return signedJwt.serialize();
    }

    @Test
    void acceptsValidSignedCognitoAccessToken() throws Exception {
        when(dashboardService.getSummary()).thenReturn(new DashboardResponse(10, 5, 2, 3, 4));
        String token = signJwt(signingKey, issuerUri, Instant.now().plusSeconds(300), "access", CLIENT_ID, List.of("INVENTORY_MANAGER"));

        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsInvalidSignature() throws Exception {
        String token = signJwt(wrongKey, issuerUri, Instant.now().plusSeconds(300), "access", CLIENT_ID, List.of("INVENTORY_MANAGER"));

        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        String token = signJwt(signingKey, issuerUri, Instant.now().minusSeconds(120), "access", CLIENT_ID, List.of("INVENTORY_MANAGER"));

        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsWrongIssuer() throws Exception {
        String token = signJwt(signingKey, "https://cognito-idp.ap-southeast-2.amazonaws.com/wrong-pool",
                Instant.now().plusSeconds(300), "access", CLIENT_ID, List.of("INVENTORY_MANAGER"));

        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsWrongClientId() throws Exception {
        String token = signJwt(signingKey, issuerUri, Instant.now().plusSeconds(300), "access", "wrong-client-id", List.of("INVENTORY_MANAGER"));

        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsIdTokenUseInsteadOfAccess() throws Exception {
        String token = signJwt(signingKey, issuerUri, Instant.now().plusSeconds(300), "id", CLIENT_ID, List.of("INVENTORY_MANAGER"));

        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsMissingGroupsAndUnknownGroups() throws Exception {
        String missingGroups = signJwt(signingKey, issuerUri, Instant.now().plusSeconds(300), "access", CLIENT_ID, null);
        String unknownGroup = signJwt(signingKey, issuerUri, Instant.now().plusSeconds(300), "access", CLIENT_ID, List.of("ADMIN_FAKE"));

        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + missingGroups))
                .andExpect(status().isForbidden());
        mvc.perform(get("/dashboard").header("Authorization", "Bearer " + unknownGroup))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsUnauthorizedRoleEvenWithForgedActorHeaders() throws Exception {
        String donorToken = signJwt(signingKey, issuerUri, Instant.now().plusSeconds(300), "access", CLIENT_ID, List.of("DONOR"));

        mvc.perform(post("/donations/don-1/confirm")
                        .header("Authorization", "Bearer " + donorToken)
                        .header("X-Actor-Role", "INVENTORY_MANAGER")
                        .header("X-Actor-Id", "mgr-spoof"))
                .andExpect(status().isForbidden());
    }
}
