package io.github.gschmutz.datamesh.employees.api;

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
 * The Access Policy (ADR 0016) as seen by the API: the rules are in Rego (policy/employee-access.rego) and evaluated by
 * Open Policy Agent; this class sends it the caller (client id and roles from the token) and the Subject (header
 * X-On-Behalf-Of) and applies the answer. The decision is asked once per request. If OPA cannot be reached the personal
 * data is masked.
 */
@Component
public class AccessPolicy {

    public static final String SUBJECT_HEADER = "X-On-Behalf-Of";
    private static final String CACHED = AccessPolicy.class.getName() + ".decision";

    /** How personal data is shown: pii "unmasked" (everybody's), "own" (only the Subject's) or "masked". */
    public record Decision(String pii, String subject) {
        /** Whether the personal data of the employee with this username is shown as it is. */
        public boolean unmaskedFor(String username) {
            return pii.equals("unmasked") || (pii.equals("own") && subject.equalsIgnoreCase(username));
        }
    }

    /** The caller named a Subject without being allowed to: answered FORBIDDEN. */
    public static class SubjectRefusedException extends RuntimeException {
        public SubjectRefusedException() { super("This caller may not act on behalf of a subject (" + SUBJECT_HEADER + ")"); }
    }

    private final RestClient opa;

    public AccessPolicy(@Value("${opa.url:http://localhost:8181}") String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.opa = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    /** The decision for the current request (asked from OPA once per request); masks everything if OPA cannot answer. */
    public Decision decision() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null && attrs.getAttribute(CACHED, RequestAttributes.SCOPE_REQUEST) instanceof Decision d) return d;
        Decision d;
        try {
            JsonNode response = opa.post().uri("/v1/data/employees/access/decision").body(Map.of("input", input()))
                    .retrieve().body(JsonNode.class);
            JsonNode r = response == null ? null : response.path("result");
            if (r == null || !r.isObject()) {
                d = new Decision("masked", "");
            } else if (r.path("refused").asBoolean(false)) {
                throw new SubjectRefusedException();
            } else {
                d = new Decision(r.path("pii").asText("masked"), r.path("subject").asText(""));
            }
        } catch (RestClientException e) {
            d = new Decision("masked", "");
        }
        if (attrs != null) attrs.setAttribute(CACHED, d, RequestAttributes.SCOPE_REQUEST);
        return d;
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
