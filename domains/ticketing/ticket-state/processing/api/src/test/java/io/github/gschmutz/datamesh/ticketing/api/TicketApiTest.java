package io.github.gschmutz.datamesh.ticketing.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/** Both output ports against a real PostgreSQL that is initialised with the read model's own DDL script. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TicketApiTest.TestTokens.class)
class TicketApiTest {

    /**
     * Stands in for Keycloak. "valid-token" is a caller with the role ticketing-read-all, "subject-token" one with
     * ticketing-act-on-behalf, "plain-token" one without roles; everything else is rejected.
     */
    @TestConfiguration
    static class TestTokens {
        @Bean @Primary
        JwtDecoder testJwtDecoder() {
            return token -> {
                List<String> roles = switch (token) {
                    case "valid-token" -> List.of("ticketing-read-all");
                    case "subject-token" -> List.of("ticketing-act-on-behalf");
                    case "pii-token" -> List.of("ticketing-read-all", "ticketing-read-pii");
                    case "plain-token" -> List.of();
                    default -> throw new BadJwtException("invalid token");
                };
                return Jwt.withTokenValue(token).header("alg", "none").subject("test").audience(List.of("ticketing"))
                        .claim("azp", "test-client").claim("realm_access", Map.of("roles", roles)).build();
            };
        }
    }

    @LocalServerPort int port;

    @BeforeEach
    void authenticate() {
        http.getRestTemplate().getInterceptors().clear();
        http.getRestTemplate().getInterceptors().add((request, body, execution) -> {
            request.getHeaders().setBearerAuth("valid-token");
            return execution.execute(request, body);
        });
    }

    @Test
    void requestsWithoutAValidTokenAreRefused() {
        var anonymous = new TestRestTemplate();
        String base = "http://localhost:" + port;
        assertThat(anonymous.getForEntity(base + "/api/tickets", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(anonymous.postForEntity(base + "/graphql", Map.of("query", "{ tickets { id } }"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        var headers = new HttpHeaders();
        headers.setBearerAuth("forged");
        assertThat(anonymous.exchange(base + "/api/tickets", org.springframework.http.HttpMethod.GET,
                new org.springframework.http.HttpEntity<>(headers), String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void theOpenApiDocumentIsPublic() {
        var anonymous = new TestRestTemplate();
        assertThat(anonymous.getForEntity("http://localhost:" + port + "/ticket-state.openapi.yaml", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:18")
            .withDatabaseName("ticketing").withUsername("ticketing").withPassword("ticketing")
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/postgres/30_ticket-state-readmodel.sql"),
                    "/docker-entrypoint-initdb.d/30_ticket-state-readmodel.sql");

    /** The real Access Policy file, evaluated by a real OPA. */
    @Container
    static final GenericContainer<?> OPA = new GenericContainer<>("openpolicyagent/opa:1.22.2")
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/policy/ticket-access.rego"), "/policy/ticket-access.rego")
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/policy/pii-masking.rego"), "/policy/pii-masking.rego")
            .withCommand("run", "--server", "--addr=:8181", "/policy/ticket-access.rego", "/policy/pii-masking.rego")
            .withExposedPorts(8181).waitingFor(Wait.forHttp("/health").forPort(8181));

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("opa.url", () -> "http://" + OPA.getHost() + ":" + OPA.getMappedPort(8181));
        r.add("spring.datasource.url", () -> DB.getJdbcUrl() + "&currentSchema=readmodel");
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcClient jdbc;

    /** Three tickets: 1 open (alice, no assignee), 2 resolved with two comments (bob, assigned to carol, created by a command), 3 critical. */
    @BeforeAll
    static void data(@Autowired JdbcClient jdbc) {
        jdbc.sql("""
                INSERT INTO person(username, first_name, last_name, email, phone) VALUES
                ('alice','Alice','Baumann','alice.baumann@example.com','+41 58 555 10 01'),
                ('bob','Bob','Fischer','bob.fischer@example.com','+41 58 555 10 02'),
                ('carol',NULL,NULL,NULL,NULL)""").update();
        jdbc.sql("""
                INSERT INTO ticket(id,title,description,priority_code,status_code,reporter_id,assignee_id,device_tag,request_id,created_at,updated_at) VALUES
                (1,'VPN down',NULL,'HIGH','OPEN',(SELECT id FROM person WHERE username='alice'),NULL,NULL,NULL,'2026-12-01T10:00:00Z','2026-12-01T10:00:00Z'),
                (2,'Printer offline','floor 3','LOW','RESOLVED',(SELECT id FROM person WHERE username='bob'),(SELECT id FROM person WHERE username='carol'),'PRT-3F-02','req-42','2026-12-01T11:00:00Z','2026-12-01T12:00:00Z'),
                (3,'Disk full','prod','CRITICAL','OPEN',(SELECT id FROM person WHERE username='alice'),NULL,NULL,NULL,'2026-12-01T13:00:00Z','2026-12-01T13:00:00Z')""").update();
        jdbc.sql("""
                INSERT INTO comment(id,ticket_id,author_id,text,created_at) VALUES
                (1,2,(SELECT id FROM person WHERE username='carol'),'on it','2026-12-01T11:30:00Z'),
                (2,2,(SELECT id FROM person WHERE username='bob'),'thanks','2026-12-01T12:00:00Z')""").update();
    }

    private JsonNode get(String url) {
        return http.getForObject(url, JsonNode.class);
    }

    private JsonNode graphql(String query) {
        return http.postForObject("/graphql", Map.of("query", query), JsonNode.class);
    }

    // ---- REST ----

    @Test
    void restListsNewestFirstInTheProductShape() {
        JsonNode all = get("/api/tickets");
        assertThat(all).hasSize(3);
        assertThat(all.get(0).get("id").asLong()).isEqualTo(3);
        JsonNode t2 = get("/api/tickets/2");
        assertThat(t2.get("title").asText()).isEqualTo("Printer offline");
        assertThat(t2.get("status").asText()).isEqualTo("RESOLVED");
        assertThat(t2.get("priority").asText()).isEqualTo("LOW");
        assertThat(t2.get("reporter").asText()).isEqualTo("bob");
        assertThat(t2.get("assignee").asText()).isEqualTo("carol");
        assertThat(t2.get("requestId").asText()).isEqualTo("req-42");
        assertThat(t2.get("deviceTag").asText()).isEqualTo("PRT-3F-02");
        assertThat(get("/api/tickets/1").get("deviceTag").isNull()).isTrue();
        assertThat(t2.get("createdAt").asText()).isEqualTo("2026-12-01T11:00:00Z");
        assertThat(t2.get("comments")).hasSize(2);
        assertThat(t2.get("comments").get(0).get("author").asText()).isEqualTo("carol");
        assertThat(t2.get("comments").get(1).get("text").asText()).isEqualTo("thanks");
        assertThat(get("/api/tickets/1").get("assignee").isNull()).isTrue();
    }

    @Test
    void restFiltersAndPages() {
        assertThat(get("/api/tickets?status=OPEN")).hasSize(2);
        assertThat(get("/api/tickets?reporter=alice&status=OPEN")).hasSize(2);
        assertThat(get("/api/tickets?assignee=carol")).hasSize(1);
        assertThat(get("/api/tickets?requestId=req-42").get(0).get("id").asLong()).isEqualTo(2);
        assertThat(get("/api/tickets?requestId=nope")).isEmpty();
        assertThat(get("/api/tickets?limit=1&offset=1").get(0).get("id").asLong()).isEqualTo(2);
    }

    @Test
    void restRejectsBadInputAndUnknownTickets() {
        var bad = http.getForEntity("/api/tickets?status=DONE", JsonNode.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(bad.getBody().get("error").asText()).contains("OPEN");
        var missing = http.getForEntity("/api/tickets/99", JsonNode.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void restIsReadOnly() {
        var r = http.postForEntity("/api/tickets", Map.of("title", "x"), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
    }

    // ---- GraphQL ----

    @Test
    void graphqlReturnsATicketWithCommentsAndOnlyTheRequestedFields() {
        JsonNode r = graphql("{ ticket(id: 2) { id title status priority assignee deviceTag requestId comments { author text } } }");
        assertThat(r.has("errors")).isFalse();
        JsonNode t = r.get("data").get("ticket");
        assertThat(t.get("title").asText()).isEqualTo("Printer offline");
        assertThat(t.get("status").asText()).isEqualTo("RESOLVED");
        assertThat(t.get("priority").asText()).isEqualTo("LOW");
        assertThat(t.get("requestId").asText()).isEqualTo("req-42");
        assertThat(t.get("deviceTag").asText()).isEqualTo("PRT-3F-02");
        assertThat(t.get("comments")).hasSize(2);
        assertThat(t.has("reporter")).isFalse();
    }

    @Test
    void graphqlFiltersAndPages() {
        JsonNode open = graphql("{ tickets(filter: {status: OPEN}) { id } }").get("data").get("tickets");
        assertThat(List.of(open.get(0).get("id").asText(), open.get(1).get("id").asText())).containsExactly("3", "1");
        assertThat(graphql("{ tickets(filter: {requestId: \"req-42\"}) { id } }").get("data").get("tickets")).hasSize(1);
        assertThat(graphql("{ tickets(limit: 1, offset: 2) { id } }").get("data").get("tickets").get(0).get("id").asText()).isEqualTo("1");
        assertThat(graphql("{ tickets { id } }").get("data").get("tickets")).hasSize(3);
    }

    @Test
    void graphqlUnknownTicketIsNullAndThereAreNoMutations() {
        assertThat(graphql("{ ticket(id: 99) { id } }").get("data").get("ticket").isNull()).isTrue();
        assertThat(graphql("mutation { x }").has("errors")).isTrue();
    }

    // ---- Access Policy (ADR 0010) ----

    private org.springframework.http.ResponseEntity<JsonNode> restAs(String token, String subject, String url) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        if (subject != null) headers.set(AccessPolicy.SUBJECT_HEADER, subject);
        return new TestRestTemplate().exchange("http://localhost:" + port + url, org.springframework.http.HttpMethod.GET,
                new org.springframework.http.HttpEntity<>(headers), JsonNode.class);
    }

    private JsonNode graphqlAs(String token, String subject, String query) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        if (subject != null) headers.set(AccessPolicy.SUBJECT_HEADER, subject);
        return new TestRestTemplate().postForObject("http://localhost:" + port + "/graphql",
                new org.springframework.http.HttpEntity<>(Map.of("query", query), headers), JsonNode.class);
    }

    private static List<Long> ids(JsonNode tickets) {
        var ids = new java.util.ArrayList<Long>();
        tickets.forEach(t -> ids.add(t.get("id").asLong()));
        return ids;
    }

    @Test
    void aSubjectSeesTheTicketsItReportedOrIsAssignedTo() {
        assertThat(ids(restAs("subject-token", "ALICE", "/api/tickets").getBody())).containsExactly(3L, 1L);
        assertThat(ids(restAs("subject-token", "bob", "/api/tickets").getBody())).containsExactly(2L);
        assertThat(ids(restAs("subject-token", "carol", "/api/tickets").getBody())).containsExactly(2L);
        assertThat(restAs("subject-token", "nobody", "/api/tickets").getBody()).isEmpty();
    }

    @Test
    void pagingAndFiltersApplyAfterTheAccessPolicy() {
        assertThat(ids(restAs("subject-token", "alice", "/api/tickets?limit=1&offset=1").getBody())).containsExactly(1L);
        assertThat(restAs("subject-token", "alice", "/api/tickets?reporter=bob").getBody()).isEmpty();
        assertThat(ids(restAs("subject-token", "alice", "/api/tickets?status=OPEN").getBody())).containsExactly(3L, 1L);
    }

    @Test
    void aTicketOfSomeoneElseIsNotFound() {
        assertThat(restAs("subject-token", "alice", "/api/tickets/1").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(restAs("subject-token", "alice", "/api/tickets/2").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(restAs("subject-token", "carol", "/api/tickets/2").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void withoutASubjectOnlyReadAllSeesTickets() {
        assertThat(restAs("subject-token", null, "/api/tickets").getBody()).isEmpty();
        assertThat(restAs("subject-token", "  ", "/api/tickets").getBody()).isEmpty();
        assertThat(restAs("subject-token", null, "/api/tickets/1").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(restAs("plain-token", null, "/api/tickets").getBody()).isEmpty();
        assertThat(ids(restAs("valid-token", null, "/api/tickets").getBody())).containsExactly(3L, 2L, 1L);
    }

    @Test
    void aCallerWithoutTheRoleMayNotNameASubject() {
        assertThat(restAs("plain-token", "alice", "/api/tickets").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(restAs("plain-token", "alice", "/api/tickets/1").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(restAs("valid-token", "alice", "/api/tickets").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void graphqlFollowsTheSamePolicy() {
        assertThat(graphqlAs("subject-token", "alice", "{ tickets { id } }").get("data").get("tickets")).hasSize(2);
        assertThat(graphqlAs("subject-token", "alice", "{ ticket(id: 2) { id } }").get("data").get("ticket").isNull()).isTrue();
        assertThat(graphqlAs("subject-token", "carol", "{ ticket(id: 2) { id } }").get("data").get("ticket").get("id").asLong()).isEqualTo(2);
        assertThat(graphqlAs("subject-token", null, "{ tickets { id } }").get("data").get("tickets")).isEmpty();
        assertThat(graphqlAs("plain-token", "alice", "{ tickets { id } }").get("errors").get(0).get("extensions").get("classification").asText())
                .isEqualTo("FORBIDDEN");
    }

    // ---- PII masking (ADR 0012) ----

    @Test
    void readAllSeesPersonalDataMasked() {
        JsonNode t = restAs("valid-token", null, "/api/tickets/2").getBody();
        // carol has no personal data in the read model
        assertThat(t.get("assigneeDetails").isNull()).isTrue();
        JsonNode d = restAs("valid-token", null, "/api/tickets/1").getBody().get("reporterDetails");
        assertThat(d.get("firstName").asText()).isEqualTo("A***");
        assertThat(d.get("lastName").asText()).isEqualTo("B***");
        assertThat(d.get("email").asText()).isEqualTo("a***@example.com");
        assertThat(d.get("phone").asText()).isEqualTo("[REDACTED]");
    }

    @Test
    void aSubjectSeesItsOwnPersonalDataUnmaskedAndOthersMasked() {
        JsonNode own = restAs("subject-token", "alice", "/api/tickets/1").getBody().get("reporterDetails");
        assertThat(own.get("email").asText()).isEqualTo("alice.baumann@example.com");
        assertThat(own.get("phone").asText()).isEqualTo("+41 58 555 10 01");
        // bob reported ticket 2 and sees alice's data on none; carol (assignee, no PII) sees bob's masked
        JsonNode other = restAs("subject-token", "carol", "/api/tickets/2").getBody().get("reporterDetails");
        assertThat(other.get("email").asText()).isEqualTo("b***@example.com");
        assertThat(other.get("firstName").asText()).isEqualTo("B***");
    }

    @Test
    void theReadPiiRoleSeesEverythingUnmasked() {
        JsonNode d = restAs("pii-token", null, "/api/tickets/2").getBody().get("reporterDetails");
        assertThat(d.get("email").asText()).isEqualTo("bob.fischer@example.com");
        assertThat(d.get("lastName").asText()).isEqualTo("Fischer");
    }

    @Test
    void graphqlMasksTheSameWay() {
        JsonNode t = graphqlAs("valid-token", null, "{ ticket(id: 2) { reporterDetails { email phone } comments { authorDetails { email } } } }")
                .get("data").get("ticket");
        assertThat(t.get("reporterDetails").get("email").asText()).isEqualTo("b***@example.com");
        assertThat(t.get("reporterDetails").get("phone").asText()).isEqualTo("[REDACTED]");
        assertThat(t.get("comments").get(1).get("authorDetails").get("email").asText()).isEqualTo("b***@example.com");
        assertThat(t.get("comments").get(0).get("authorDetails").isNull()).isTrue();
    }
}
