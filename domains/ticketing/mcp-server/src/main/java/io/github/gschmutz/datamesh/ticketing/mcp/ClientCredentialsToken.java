package io.github.gschmutz.datamesh.ticketing.mcp;

import java.time.Instant;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * The MCP server's own identity: it fetches an access token with the OAuth2 client-credentials flow and keeps it
 * until shortly before it expires. Calls to the product API and the front door carry it as bearer token.
 */
@Component
class ClientCredentialsToken {

    private final RestClient keycloak = RestClient.create();
    private final String tokenUrl;
    private final String clientId;
    private final String clientSecret;
    private String token;
    private Instant expires = Instant.EPOCH;

    ClientCredentialsToken(@Value("${auth.token-url}") String tokenUrl, @Value("${auth.client-id}") String clientId,
                           @Value("${auth.client-secret}") String clientSecret) {
        this.tokenUrl = tokenUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    synchronized String get() {
        if (token == null || Instant.now().isAfter(expires.minusSeconds(30))) {
            var form = new LinkedMultiValueMap<String, String>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", clientId);
            form.add("client_secret", clientSecret);
            JsonNode response = keycloak.post().uri(tokenUrl).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(JsonNode.class);
            token = response.get("access_token").asText();
            expires = Instant.now().plusSeconds(response.path("expires_in").asLong(60));
        }
        return token;
    }

    ClientHttpRequestInterceptor interceptor() {
        return (request, body, execution) -> {
            request.getHeaders().setBearerAuth(get());
            return execution.execute(request, body);
        };
    }
}
