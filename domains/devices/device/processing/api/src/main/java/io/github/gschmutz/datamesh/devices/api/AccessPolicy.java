package io.github.gschmutz.datamesh.devices.api;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The Access Policy (ADR 0015) as seen by the API: the rules are in Rego (policy/device-access.rego) and evaluated by
 * Open Policy Agent; this class sends it the caller (client id and roles from the token) and the Subject (header
 * X-On-Behalf-Of) and applies the answer. The decision is asked once per request. If OPA cannot be reached no print
 * jobs are returned.
 */
@Component
public class AccessPolicy {

    public static final String SUBJECT_HEADER = "X-On-Behalf-Of";
    private static final String CACHED = AccessPolicy.class.getName() + ".decision";

    /** What the caller may see of the print jobs: scope "all", "subject" or "none"; username "unmasked" or "partial". */
    public record Decision(String scope, String username, String subject) {
        public boolean unmasked() { return username.equals("unmasked"); }
    }

    /** The caller named a Subject without being allowed to: answered FORBIDDEN. */
    public static class SubjectRefusedException extends RuntimeException {
        public SubjectRefusedException() { super("This caller may not act on behalf of a subject (" + SUBJECT_HEADER + ")"); }
    }

    /** A request that the policy does not allow, for example a filter that would reveal a masked username. */
    public static class ForbiddenException extends RuntimeException {
        public ForbiddenException(String message) { super(message); }
    }

    /** OPA could not be reached or answered something unexpected: no data. */
    public static class PolicyUnavailableException extends RuntimeException {
        public PolicyUnavailableException(String message, Throwable cause) { super(message, cause); }
    }

    private final RestClient opa;

    public AccessPolicy(@Value("${opa.url:http://localhost:8181}") String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.opa = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    /** The decision for the current request (asked from OPA once per request). Throws if the caller may not name a Subject. */
    public Decision decision() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null && attrs.getAttribute(CACHED, RequestAttributes.SCOPE_REQUEST) instanceof Decision d) return d;
        JsonNode r = post(Map.of("input", input())).path("result");
        if (!r.isObject()) throw new PolicyUnavailableException("No decision from OPA", null);
        if (r.path("refused").asBoolean(false)) throw new SubjectRefusedException();
        var d = new Decision(r.path("scope").asText("none"), r.path("username").asText("partial"), r.path("subject").asText(""));
        if (attrs != null) attrs.setAttribute(CACHED, d, RequestAttributes.SCOPE_REQUEST);
        return d;
    }

    private JsonNode post(Object body) {
        try {
            JsonNode response = opa.post().uri("/v1/data/devices/access/decision").body(body).retrieve().body(JsonNode.class);
            if (response == null) throw new PolicyUnavailableException("Empty answer from OPA", null);
            return response;
        } catch (RestClientException e) {
            throw new PolicyUnavailableException("OPA is not available: " + e.getMessage(), e);
        }
    }

    /** client_id, roles and Subject of the current request. */
    private static Map<String, Object> input() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String clientId = "";
        List<String> roles = List.of();
        if (auth instanceof JwtAuthenticationToken token) {
            Jwt jwt = token.getToken();
            clientId = jwt.getClaimAsString("azp") == null ? "" : jwt.getClaimAsString("azp");
            if (jwt.getClaim("realm_access") instanceof Map<?, ?> access && access.get("roles") instanceof List<?> r) {
                roles = r.stream().map(String::valueOf).toList();
            }
        }
        String subject = "";
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            String header = attrs.getRequest().getHeader(SUBJECT_HEADER);
            subject = header == null ? "" : header.trim();
        }
        return Map.of("client_id", clientId, "roles", roles, "subject", subject);
    }
}
