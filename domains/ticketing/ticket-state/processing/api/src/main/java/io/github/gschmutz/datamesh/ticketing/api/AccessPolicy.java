package io.github.gschmutz.datamesh.ticketing.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The Access Policy (ADR 0010) as seen by the API: the rules are in Rego (policy/ticket-access.rego) and evaluated by
 * Open Policy Agent; this class sends it the caller (client id and roles from the token) and the Subject (header
 * X-On-Behalf-Of) and applies the answer. For a list OPA evaluates the policy partially, the remaining condition on
 * the ticket becomes part of the SQL query, so paging stays correct. If OPA cannot be reached nothing is returned.
 */
@Component
public class AccessPolicy {

    public static final String SUBJECT_HEADER = "X-On-Behalf-Of";

    /** The caller named a Subject without being allowed to: answered 403. */
    public static class SubjectRefusedException extends RuntimeException {
        public SubjectRefusedException() {
            super("This caller may not act on behalf of a subject (" + SUBJECT_HEADER + ")");
        }
    }

    /** OPA could not be reached or answered something unexpected: answered 503, no data. */
    public static class PolicyUnavailableException extends RuntimeException {
        public PolicyUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Ticket fields the policy may refer to, mapped to the columns of the read-model query. */
    private static final Map<String, String> COLUMNS = Map.of("reporter", "r.username", "assignee", "a.username");

    private final RestClient opa;

    public AccessPolicy(@Value("${opa.url:http://localhost:8181}") String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.opa = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    /** The condition on the ticket query for the current request. */
    public Visibility visibility() {
        Map<String, Object> input = input();
        refuseIfNotAllowedToNameSubject(input);
        JsonNode result = post("/v1/compile", Map.of("query", "data.ticketing.tickets.visible", "input", input,
                "unknowns", List.of("input.ticket"))).path("result");
        JsonNode queries = result.path("queries");
        if (queries.isMissingNode() || queries.isNull()) return Visibility.NONE;        // never true
        if (!queries.isArray() || queries.isEmpty()) return Visibility.NONE;
        List<String> alternatives = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        for (JsonNode query : queries) {
            if (query.isEmpty()) return Visibility.ALL;                                  // always true
            List<String> conjunction = new ArrayList<>();
            for (JsonNode expression : query) conjunction.add(condition(expression, params));
            alternatives.add("(" + String.join(" AND ", conjunction) + ")");
        }
        return new Visibility(String.join(" OR ", alternatives), params);
    }

    /** The ticket only if the current request may read it; otherwise empty, as if it did not exist. */
    public Optional<Ticket> readable(Optional<Ticket> ticket) {
        Map<String, Object> input = input();
        refuseIfNotAllowedToNameSubject(input);
        return ticket.filter(t -> {
            Map<String, Object> withTicket = new HashMap<>(input);
            Map<String, Object> fields = new HashMap<>();
            fields.put("reporter", t.reporter());
            fields.put("assignee", t.assignee());
            withTicket.put("ticket", fields);
            return post("/v1/data/ticketing/tickets/allow", Map.of("input", withTicket)).path("result").asBoolean(false);
        });
    }

    private void refuseIfNotAllowedToNameSubject(Map<String, Object> input) {
        if (post("/v1/data/ticketing/tickets/refused", Map.of("input", input)).path("result").asBoolean(false)) {
            throw new SubjectRefusedException();
        }
    }

    /**
     * One expression of a residual query. The policy compares lower(input.ticket.<field>) with the lower-cased Subject,
     * which OPA hands back as the call lower(input.ticket.<field>, "<subject>"); anything else is not understood and
     * fails closed.
     */
    private static String condition(JsonNode expression, Map<String, Object> params) {
        JsonNode terms = expression.path("terms");
        if (terms.isArray() && terms.size() == 3 && isRef(terms.get(0), "lower")
                && "string".equals(terms.get(2).path("type").asText())) {
            JsonNode ref = terms.get(1).path("value");
            if (ref.size() == 3 && "input".equals(ref.get(0).path("value").asText())
                    && "ticket".equals(ref.get(1).path("value").asText())
                    && COLUMNS.containsKey(ref.get(2).path("value").asText())) {
                String name = "p" + params.size();
                params.put(name, terms.get(2).path("value").asText());
                return "lower(" + COLUMNS.get(ref.get(2).path("value").asText()) + ") = :" + name;
            }
        }
        throw new PolicyUnavailableException("Unsupported condition from OPA: " + expression, null);
    }

    private static boolean isRef(JsonNode term, String function) {
        JsonNode value = term.path("value");
        return "ref".equals(term.path("type").asText()) && value.size() == 1 && function.equals(value.get(0).path("value").asText());
    }

    /** The decision of the PII policy for one person: for every PII field "unmasked", "partial" or "redacted". */
    Map<String, String> piiDecision(String username) {
        Map<String, Object> input = new HashMap<>(input());
        input.put("person", username == null ? "" : username);
        JsonNode decision = post("/v1/data/ticketing/pii/decision", Map.of("input", input)).path("result");
        if (!decision.isObject()) throw new PolicyUnavailableException("No PII decision from OPA", null);
        Map<String, String> result = new HashMap<>();
        decision.fields().forEachRemaining(e -> result.put(e.getKey(), e.getValue().asText()));
        return result;
    }

    private JsonNode post(String path, Object body) {
        try {
            JsonNode response = opa.post().uri(path).body(body).retrieve().body(JsonNode.class);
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
