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
            .withCopyFileToContainer(MountableFile.forHostPath("../db/10_legacy-schema.sql"),
                    "/docker-entrypoint-initdb.d/10_legacy-schema.sql");

    /**
     * The personal data of a person is not entered in the legacy system: the employee data product feeds it (ADR 0016).
     * The test does what that feed does: it upserts the person by username.
     */
    static void employee(String username, String first, String last, String email) {
        try (var c = java.sql.DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var st = c.prepareStatement("""
                     INSERT INTO legacy.usr(usr_nm, usr_fnm, usr_lnm, usr_eml) VALUES (?, ?, ?, ?)
                     ON CONFLICT (lower(usr_nm)) DO UPDATE SET usr_fnm = EXCLUDED.usr_fnm, usr_lnm = EXCLUDED.usr_lnm,
                         usr_eml = EXCLUDED.usr_eml""")) {
            st.setString(1, username); st.setString(2, first); st.setString(3, last); st.setString(4, email);
            st.executeUpdate();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @org.junit.jupiter.api.BeforeAll
    static void people() {
        employee("frank", "Frank", "Meier", "frank.meier@example.com");
        employee("grace", "Grace", "Keller", "grace.keller@example.com");
    }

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

    // ---- people ----

    private org.springframework.http.ResponseEntity<Map> addPerson(Map<String, Object> body) {
        return http.postForEntity("/api/persons", json(body, null), Map.class);
    }

    @Test
    void aPersonIsAddedByUsernameOnlyAndStoredInLowerCase() {
        var r = addPerson(Map.of("username", "Mallory.Test"));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(r.getBody().get("username")).isEqualTo("mallory.test");
        assertThat(r.getBody().get("firstName")).isNull();
        assertThat(r.getBody().get("email")).isNull();
    }

    @Test
    void personalDataIsNotAcceptedHere() {
        for (String field : new String[] {"firstName", "lastName", "email", "phone"}) {
            var r = addPerson(Map.of("username", "mallory-" + field.toLowerCase(), field, "x"));
            assertThat(r.getStatusCode()).as(field).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat((String) r.getBody().get("error")).contains("employee");
        }
        assertThat(search("mallory-")).isEmpty();
    }

    @Test
    void aUsernameThatExistsInAnyCaseIsRefusedAndInvalidOnesToo() {
        assertThat(addPerson(Map.of("username", "olivia")).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var dup = addPerson(Map.of("username", "OLIVIA"));
        assertThat(dup.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat((String) dup.getBody().get("error")).contains("already exists");
        assertThat(addPerson(Map.of("username", "frank")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);   // an employee
        for (String bad : new String[] {"has space", "", "ümlaut", "x".repeat(101)}) {
            assertThat(addPerson(Map.of("username", bad)).getStatusCode()).as(bad).isEqualTo(HttpStatus.BAD_REQUEST);
        }
    }

    @Test
    void searchMatchesUsernameNamesAndEmailCaseInsensitivelyAndIsLimited() {
        employee("quentin", "Quentin", "Zimmermann", "qz@search.example");
        assertThat(search("QUEN")).extracting(m -> m.get("username")).containsExactly("quentin");
        assertThat(search("zimmer")).hasSize(1);
        assertThat(search("@search.example")).hasSize(1);
        assertThat(search("no-such-person-anywhere")).isEmpty();
        assertThat(search("%")).isEmpty();                       // a wildcard is a character, not a pattern
        for (int i = 0; i < 25; i++) addPerson(Map.of("username", "bulk" + String.format("%02d", i)));
        assertThat(search("bulk")).hasSize(20);
        assertThat(search("")).hasSize(20);
    }

    @SuppressWarnings("unchecked")
    private java.util.List<Map<String, Object>> search(String q) {
        return http.getForEntity("/api/persons?q={q}", java.util.List.class, q).getBody();
    }

    @Test
    void aTicketReusesAnExistingPersonInAnyCaseAndRefusesAnInvalidUsername() {
        var t = http.postForEntity("/api/tickets",
                json(Map.of("title", "x", "priority", "LOW", "reporter", "Frank"), null), Map.class);
        assertThat(t.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(t.getBody().get("reporter")).isEqualTo("frank");
        assertThat(search("frank")).hasSize(1);                   // no second person "Frank"
        var bad = http.postForEntity("/api/tickets",
                json(Map.of("title", "x", "priority", "LOW", "reporter", "not valid!"), null), Map.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ---- web pages ----

    @Test
    void thePagesOfPeopleAreServedAndTheFormAddsAPerson() {
        assertThat(http.getForEntity("/persons/new", String.class).getBody()).contains("New person");
        assertThat(http.getForEntity("/", String.class).getBody()).contains("+ New person").contains("persons.js");
        var form = new org.springframework.util.LinkedMultiValueMap<String, String>();
        form.add("username", "Ursula");
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        http.postForEntity("/persons", new HttpEntity<>(form, headers), String.class);
        assertThat(search("ursula")).hasSize(1);
        // the same again shows the form with the error and does not add a second one
        var again = http.postForEntity("/persons", new HttpEntity<>(form, headers), String.class);
        assertThat(again.getBody()).contains("already exists");
        assertThat(search("ursula")).hasSize(1);
    }

    @Test
    void theWebPagesOnlyAcceptExistingPeople() {
        var t = http.postForEntity("/api/tickets",
                json(Map.of("title", "pick", "priority", "LOW", "reporter", "frank"), null), Map.class).getBody();
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        var form = new org.springframework.util.LinkedMultiValueMap<String, String>();
        form.add("assignee", "nobody-has-this-name");
        http.postForEntity("/tickets/" + t.get("id") + "/assign", new HttpEntity<>(form, headers), String.class);
        assertThat(http.getForEntity("/api/tickets/" + t.get("id"), Map.class).getBody().get("assignee")).isNull();
        assertThat(search("nobody-has-this-name")).isEmpty();      // and no person was created on the way
        form.set("assignee", "GRACE");
        http.postForEntity("/tickets/" + t.get("id") + "/assign", new HttpEntity<>(form, headers), String.class);
        assertThat(http.getForEntity("/api/tickets/" + t.get("id"), Map.class).getBody().get("assignee")).isEqualTo("grace");
    }

    @Test
    void aTicketCarriesAnOptionalDeviceTagFromTheApiAndTheForm() {
        var plain = http.postForEntity("/api/tickets", json(BODY, null), Map.class).getBody();
        assertThat(plain.get("deviceTag")).isNull();
        var api = http.postForEntity("/api/tickets", json(Map.of("title", "jam", "priority", "LOW", "reporter", "frank",
                "deviceTag", "  PRT-2F-01 "), null), Map.class).getBody();
        assertThat(api.get("deviceTag")).isEqualTo("PRT-2F-01");
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        var form = new org.springframework.util.LinkedMultiValueMap<String, String>();
        form.add("title", "form jam");
        form.add("priority", "LOW");
        form.add("reporter", "frank");
        form.add("device", "PRT-1F-01");
        http.postForEntity("/tickets", new HttpEntity<>(form, headers), String.class);
        var all = http.getForEntity("/api/tickets?reporter=frank", java.util.List.class).getBody();
        assertThat(all).anySatisfy(t -> {
            var m = (Map<?, ?>) t;
            if ("form jam".equals(m.get("title"))) assertThat(m.get("deviceTag")).isEqualTo("PRT-1F-01");
            else throw new AssertionError("other");
        });
        assertThat(http.getForEntity("/tickets/new?device=PRT-3F-02", String.class).getBody()).contains("value=\"PRT-3F-02\"");
    }
}
