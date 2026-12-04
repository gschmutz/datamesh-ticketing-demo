package io.github.gschmutz.datamesh.ticketing.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/** Integration test of the legacy REST API against a real PostgreSQL that uses the project's own DDL script. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TicketApiTest {

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:18")
            .withDatabaseName("ticketing").withUsername("ticketing").withPassword("ticketing")
            .withCopyFileToContainer(MountableFile.forHostPath("../../../scripts/sql/10_ticketing.sql"),
                    "/docker-entrypoint-initdb.d/10_ticketing.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB.getJdbcUrl() + "&currentSchema=legacy");
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired
    TestRestTemplate http;

    private static final Map<String, Object> BODY = Map.of("title", "VPN down", "description", "d",
            "priority", "HIGH", "reporter", "frank");

    private HttpEntity<Object> json(Object body, String idempotencyKey) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) h.set("Idempotency-Key", idempotencyKey);
        return new HttpEntity<>(body, h);
    }

    @Test
    void createWithoutKeyAlwaysCreatesNewTicket() {
        var a = http.postForEntity("/api/tickets", json(BODY, null), Map.class);
        var b = http.postForEntity("/api/tickets", json(BODY, null), Map.class);
        assertThat(a.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(b.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(a.getBody().get("id")).isNotEqualTo(b.getBody().get("id"));
    }

    @Test
    void idempotentCreateReturnsOriginalOnRetryAndConflictsOnDifferentBody() {
        var first = http.postForEntity("/api/tickets", json(BODY, "key-1"), Map.class);
        var retry = http.postForEntity("/api/tickets", json(BODY, "key-1"), Map.class);
        var other = http.postForEntity("/api/tickets",
                json(Map.of("title", "other", "priority", "LOW", "reporter", "frank"), "key-1"), Map.class);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getBody().get("id")).isEqualTo(first.getBody().get("id"));
        assertThat(other.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void lifecycleIsEnforced() {
        var t = http.postForEntity("/api/tickets", json(BODY, null), Map.class).getBody();
        String url = "/api/tickets/" + t.get("id");

        assertThat(patch(url, Map.of("status", "CLOSED")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(patch(url, Map.of("status", "IN_PROGRESS", "assignee", "alice")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(patch(url, Map.of("status", "RESOLVED")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(patch(url, Map.of("status", "OPEN")).getStatusCode()).isEqualTo(HttpStatus.OK); // reopen
        assertThat(patch(url, Map.of("status", "RESOLVED")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT); // OPEN -> RESOLVED
    }

    @Test
    void closedTicketsCannotBeReopened() {
        var t = http.postForEntity("/api/tickets", json(BODY, null), Map.class).getBody();
        String url = "/api/tickets/" + t.get("id");
        patch(url, Map.of("status", "IN_PROGRESS"));
        patch(url, Map.of("status", "RESOLVED"));
        assertThat(patch(url, Map.of("status", "CLOSED")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(patch(url, Map.of("status", "OPEN")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void commentsAreAppendedAndTicketsFilterableByReporter() {
        var t = http.postForEntity("/api/tickets",
                json(Map.of("title", "x", "priority", "LOW", "reporter", "zed"), null), Map.class).getBody();
        http.postForEntity("/api/tickets/" + t.get("id") + "/comments", json(Map.of("author", "alice", "text", "hi"), null), Map.class);

        var got = http.getForEntity("/api/tickets/" + t.get("id"), Map.class).getBody();
        assertThat((java.util.List<?>) got.get("comments")).hasSize(1);

        var list = http.getForEntity("/api/tickets?reporter=zed", java.util.List.class).getBody();
        assertThat(list).hasSize(1);
        assertThat(http.getForEntity("/api/tickets/999999", Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private org.springframework.http.ResponseEntity<Map> patch(String url, Map<String, Object> body) {
        return http.exchange(url, HttpMethod.PATCH, json(body, null), Map.class);
    }
}
