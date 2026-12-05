package io.github.gschmutz.datamesh.ticketing.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/** Both output ports against a real PostgreSQL that is initialised with the read model's own DDL script. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TicketApiTest {

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:18")
            .withDatabaseName("ticketing").withUsername("ticketing").withPassword("ticketing")
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/postgres/30_ticket-state-readmodel.sql"),
                    "/docker-entrypoint-initdb.d/30_ticket-state-readmodel.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB.getJdbcUrl() + "&currentSchema=readmodel");
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcClient jdbc;

    /** Three tickets: 1 open (alice, no assignee), 2 resolved with two comments (bob, assigned to carol, created by a command), 3 critical. */
    @BeforeAll
    static void data(@Autowired JdbcClient jdbc) {
        jdbc.sql("INSERT INTO person(name) VALUES ('alice'),('bob'),('carol')").update();
        jdbc.sql("""
                INSERT INTO ticket(id,title,description,priority_code,status_code,reporter_id,assignee_id,request_id,created_at,updated_at) VALUES
                (1,'VPN down',NULL,'HIGH','OPEN',(SELECT id FROM person WHERE name='alice'),NULL,NULL,'2026-12-01T10:00:00Z','2026-12-01T10:00:00Z'),
                (2,'Printer offline','floor 3','LOW','RESOLVED',(SELECT id FROM person WHERE name='bob'),(SELECT id FROM person WHERE name='carol'),'req-42','2026-12-01T11:00:00Z','2026-12-01T12:00:00Z'),
                (3,'Disk full','prod','CRITICAL','OPEN',(SELECT id FROM person WHERE name='alice'),NULL,NULL,'2026-12-01T13:00:00Z','2026-12-01T13:00:00Z')""").update();
        jdbc.sql("""
                INSERT INTO comment(id,ticket_id,author_id,text,created_at) VALUES
                (1,2,(SELECT id FROM person WHERE name='carol'),'on it','2026-12-01T11:30:00Z'),
                (2,2,(SELECT id FROM person WHERE name='bob'),'thanks','2026-12-01T12:00:00Z')""").update();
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
        JsonNode r = graphql("{ ticket(id: 2) { id title status priority assignee requestId comments { author text } } }");
        assertThat(r.has("errors")).isFalse();
        JsonNode t = r.get("data").get("ticket");
        assertThat(t.get("title").asText()).isEqualTo("Printer offline");
        assertThat(t.get("status").asText()).isEqualTo("RESOLVED");
        assertThat(t.get("priority").asText()).isEqualTo("LOW");
        assertThat(t.get("requestId").asText()).isEqualTo("req-42");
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
}
