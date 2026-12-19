package dev.vetogate.demoidp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * End-to-end MockMvc tests for {@link DemoIdpApplication}: OIDC discovery, client credentials,
 * Authorization Code + PKCE scope intersection, PKCE enforcement, and CORS preflight.
 */
@SpringBootTest
@AutoConfigureMockMvc
class DemoIdpApplicationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String REDIRECT_URI = "http://localhost:8080/approvals/callback";

    private static final String CODE_VERIFIER = "dBjftJeZ4CVP-mJ0kCcl1J2ZMtrzWd6v8tkZkoLnhh8";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    RegisteredClientRepository clients;

    @Test
    void loginPageIsTheCompanyStyleDemoPageWithCsrfField() throws Exception {
        MvcResult result = mockMvc.perform(get("/login").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andReturn();
        String html = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html)
                .contains("Use your company account")
                .contains("name=\"username\"")
                .contains("name=\"password\"")
                .contains("name=\"_csrf\"")
                .contains("Demo accounts");

        MvcResult failed = mockMvc.perform(get("/login").param("error", "").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(failed.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("Wrong username or password.");
    }

    @Test
    void oidcDiscoveryDocumentExposesIssuerEndpointsAndPkceS256() throws Exception {
        MvcResult result = mockMvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode body = JSON.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("issuer").asString()).isEqualTo("http://localhost:9000");
        assertThat(body.get("authorization_endpoint").asString()).isNotBlank();
        assertThat(body.get("token_endpoint").asString()).isNotBlank();
        assertThat(stringList(body.get("code_challenge_methods_supported"))).contains("S256");
    }

    @Test
    void discoveryAdvertisesLogoutAndUiClientAllowsPostLogoutRedirect() throws Exception {
        MvcResult result = mockMvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = JSON.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("end_session_endpoint").asString()).isEqualTo("http://localhost:9000/connect/logout");

        assertThat(clients.findByClientId("vetogate-ui").getPostLogoutRedirectUris())
                .containsExactly("http://localhost:8080/approvals/login");
    }

    @Test
    void silentAuthorizationWithoutSessionReturnsLoginRequiredToTheClient() throws Exception {
        String challenge = s256Challenge(CODE_VERIFIER);
        MvcResult result = mockMvc.perform(get("/oauth2/authorize")
                        .queryParam("response_type", "code")
                        .queryParam("client_id", "vetogate-ui")
                        .queryParam("redirect_uri", REDIRECT_URI)
                        .queryParam("scope", "openid vetogate:approve")
                        .queryParam("state", "silent-state")
                        .queryParam("code_challenge", challenge)
                        .queryParam("code_challenge_method", "S256")
                        .queryParam("prompt", "none")
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        String location = result.getResponse().getRedirectedUrl();
        assertThat(location).startsWith(REDIRECT_URI);
        var query = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        assertThat(query.getFirst("error")).isEqualTo("login_required");
        assertThat(query.getFirst("state")).isEqualTo("silent-state");
    }

    @Test
    void clientCredentialsIssuesAgentTokenWithAudienceAndOnBehalfOf() throws Exception {
        MvcResult result = mockMvc.perform(post("/oauth2/token")
                        .with(httpBasic("demo-agent", "demo-agent-secret"))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials")
                        .param("scope", "vetogate:agent"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode tokenResponse = JSON.readTree(result.getResponse().getContentAsString());
        String accessToken = tokenResponse.get("access_token").asString();
        assertThat(accessToken).isNotBlank();

        JsonNode payload = decodeJwtPayload(accessToken);
        assertThat(payload.get("sub").asString()).isEqualTo("demo-agent");
        assertThat(stringList(payload.get("aud"))).contains("vetogate");
        assertThat(payload.get("on_behalf_of").asString()).isEqualTo("ayse");
    }

    @Test
    void authorizationCodeWithPkceIntersectsScopesWithUserAuthorities() throws Exception {
        String code = authorizeAsAyse(s256Challenge(CODE_VERIFIER));

        MvcResult tokenResult = mockMvc.perform(post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "authorization_code")
                        .param("client_id", "vetogate-ui")
                        .param("code", code)
                        .param("redirect_uri", REDIRECT_URI)
                        .param("code_verifier", CODE_VERIFIER))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode tokenResponse = JSON.readTree(tokenResult.getResponse().getContentAsString());
        String accessToken = tokenResponse.get("access_token").asString();
        assertThat(accessToken).isNotBlank();

        JsonNode payload = decodeJwtPayload(accessToken);
        assertThat(payload.get("sub").asString()).isEqualTo("ayse");
        assertThat(stringList(payload.get("aud"))).contains("vetogate");
        List<String> scopes = extractScopes(payload);
        assertThat(scopes)
                .contains("vetogate:approve")
                .doesNotContain("vetogate:audit")
                .doesNotContain("openid");
    }

    @Test
    void authorizationCodeTokenExchangeWithoutCodeVerifierIsRejected() throws Exception {
        String code = authorizeAsAyse(s256Challenge(CODE_VERIFIER));

        MvcResult result = mockMvc.perform(post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "authorization_code")
                        .param("client_id", "vetogate-ui")
                        .param("code", code)
                        .param("redirect_uri", REDIRECT_URI))
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).doesNotContain("access_token");
    }

    @Test
    void corsPreflightAllowsConfiguredOriginOnTokenEndpoint() throws Exception {
        MvcResult result = mockMvc.perform(options("/oauth2/token")
                        .header("Origin", "http://localhost:8080")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(result.getResponse().getHeader("Access-Control-Allow-Origin"))
                .isEqualTo("http://localhost:8080");
        assertThat(result.getResponse().getHeader("Access-Control-Allow-Methods"))
                .contains("POST");
    }

    private String authorizeAsAyse(String codeChallenge) throws Exception {
        MvcResult loginResult = mockMvc.perform(formLogin("/login").user("ayse").password("ayse"))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        MockHttpSession session = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertThat(session).isNotNull();

        MvcResult authorizeResult = mockMvc.perform(get("/oauth2/authorize")
                        .session(session)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", "vetogate-ui")
                        .queryParam("redirect_uri", REDIRECT_URI)
                        .queryParam("scope", "openid vetogate:approve vetogate:audit")
                        .queryParam("code_challenge", codeChallenge)
                        .queryParam("code_challenge_method", "S256"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        String location = authorizeResult.getResponse().getHeader("Location");
        assertThat(location).startsWith(REDIRECT_URI + "?");
        String code = UriComponentsBuilder.fromUriString(location)
                .build()
                .getQueryParams()
                .getFirst("code");
        assertThat(code).isNotBlank();
        return code;
    }

    private static String s256Challenge(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static JsonNode decodeJwtPayload(String jwt) {
        String[] parts = jwt.split("\\.");
        assertThat(parts).hasSize(3);
        byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
        return JSON.readTree(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    private static List<String> stringList(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (node.isArray()) {
            List<String> values = new ArrayList<>();
            for (JsonNode item : node) {
                values.add(item.asString());
            }
            return values;
        }
        return List.of(node.asString());
    }

    private static List<String> extractScopes(JsonNode payload) {
        JsonNode scopeNode = payload.get("scope");
        if (scopeNode == null || scopeNode.isNull()) {
            return List.of();
        }
        if (scopeNode.isArray()) {
            return stringList(scopeNode);
        }
        String raw = scopeNode.asString("");
        return raw.isBlank() ? List.of() : List.of(raw.split("\\s+"));
    }
}
