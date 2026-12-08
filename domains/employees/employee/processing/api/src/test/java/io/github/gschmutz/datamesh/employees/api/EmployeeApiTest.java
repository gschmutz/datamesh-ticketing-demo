package io.github.gschmutz.datamesh.employees.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/** The GraphQL port against a real PostgreSQL (the read model's own DDL) and a real OPA loaded with the Access Policy. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "writer.enabled=false")
@Import(EmployeeApiTest.TestTokens.class)
class EmployeeApiTest {

    /** Stands in for Keycloak: the token names the roles; "plain-token" has none. Everything else is rejected. */
    @TestConfiguration
    static class TestTokens {
        @Bean @Primary
        JwtDecoder testJwtDecoder() {
            return token -> {
                List<String> roles = switch (token) {
                    case "pii-token" -> List.of("employees-read-pii");
                    case "subject-token" -> List.of("ticketing-act-on-behalf");
                    case "plain-token" -> List.of();
                    default -> throw new BadJwtException("invalid token");
                };
                return Jwt.withTokenValue(token).header("alg", "none").subject("test").audience(List.of("ticketing"))
                        .claim("azp", "test-client").claim("realm_access", Map.of("roles", roles)).build();
            };
        }
    }

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:18")
            .withDatabaseName("postgres").withUsername("postgres").withPassword("postgres")
            .withCopyFileToContainer(MountableFile.forHostPath("src/test/resources/00_test-db.sql"), "/docker-entrypoint-initdb.d/00_test-db.sql")
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/graphql/62_employee-readmodel.sql"),
                    "/docker-entrypoint-initdb.d/62_employee-readmodel.sql");

    @Container
    static final GenericContainer<?> OPA = new GenericContainer<>("openpolicyagent/opa:1.22.2")
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/policy/employee-access.rego"), "/policy/employee-access.rego")
            .withCommand("run", "--server", "--addr=:8181", "/policy/employee-access.rego")
            .withExposedPorts(8181).waitingFor(Wait.forHttp("/health").forPort(8181));

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("opa.url", () -> "http://" + OPA.getHost() + ":" + OPA.getMappedPort(8181));
        r.add("spring.datasource.url", () -> "jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(5432) + "/employees?currentSchema=readmodel");
        r.add("spring.datasource.username", () -> "employees_app");
        r.add("spring.datasource.password", () -> "employees_app");
    }

    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;

    @BeforeAll
    static void data() throws Exception {
        try (var c = java.sql.DriverManager.getConnection("jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(5432) + "/employees",
                "postgres", "postgres"); var st = c.createStatement()) {
            st.execute("""
                    INSERT INTO readmodel.employee(id,username,first_name,last_name,email,department,job_title,location,active,phones,addresses,updated_at) VALUES
                    ('00000000-0000-4000-8000-000000000001','frank','Frank','Meier','frank.meier@example.com','Sales','Account Manager','Zurich HQ',true,
                      '[{"number":"+41 79 555 01 11","type":"MOBILE"}]','[{"street":"Europaallee 1","zipCode":"8004","city":"Zurich","country":"CH","type":"WORK"}]','2026-12-01T10:00:00Z'),
                    ('00000000-0000-4000-8000-000000000002','grace','Grace','Keller','grace.keller@example.com','Finance','Controller','Zurich HQ',true,
                      '[]','[]','2026-12-01T10:00:00Z'),
                    ('00000000-0000-4000-8000-000000000003','heidi','Heidi','Brunner',NULL,'Sales','Campaign Lead','Bern Office',false,
                      '[]','[]','2026-12-01T10:00:00Z')""");
        }
    }

    private JsonNode graphql(String token, String subject, String query) {
        var headers = new HttpHeaders();
        if (token != null) headers.setBearerAuth(token);
        if (subject != null) headers.set(AccessPolicy.SUBJECT_HEADER, subject);
        return new TestRestTemplate().postForObject("http://localhost:" + port + "/graphql",
                new HttpEntity<>(Map.of("query", query), headers), JsonNode.class);
    }

    private static final String ALL = "{ employees { username firstName lastName email department active phones { number type } addresses { street zipCode city } } }";

    private static JsonNode byName(JsonNode response, String username) {
        for (JsonNode e : response.path("data").path("employees")) if (e.path("username").asText().equals(username)) return e;
        throw new AssertionError(username + " not in " + response);
    }

    @Test
    void aCallerWithoutTokenIsRefused() {
        var r = new TestRestTemplate().postForEntity("http://localhost:" + port + "/graphql",
                new HttpEntity<>(Map.of("query", ALL), new HttpHeaders()), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void aCallerWithoutRoleSeesWorkDataAndMaskedPersonalData() {
        var frank = byName(graphql("plain-token", null, ALL), "frank");
        assertThat(frank.path("department").asText()).isEqualTo("Sales");
        assertThat(frank.path("firstName").asText()).isEqualTo("F***");
        assertThat(frank.path("lastName").asText()).isEqualTo("M***");
        assertThat(frank.path("email").asText()).isEqualTo("f***@example.com");
        assertThat(frank.path("phones").get(0).path("number").asText()).isEqualTo("[REDACTED]");
        assertThat(frank.path("phones").get(0).path("type").asText()).isEqualTo("MOBILE");
        assertThat(frank.path("addresses").get(0).path("street").asText()).isEqualTo("[REDACTED]");
        assertThat(frank.path("addresses").get(0).path("city").asText()).isEqualTo("Zurich");
        assertThat(byName(graphql("plain-token", null, ALL), "heidi").path("email").isNull()).isTrue();
    }

    @Test
    void theRoleShowsPersonalDataOfEverybody() {
        var r = graphql("pii-token", null, ALL);
        assertThat(byName(r, "frank").path("email").asText()).isEqualTo("frank.meier@example.com");
        assertThat(byName(r, "frank").path("phones").get(0).path("number").asText()).isEqualTo("+41 79 555 01 11");
        assertThat(byName(r, "grace").path("lastName").asText()).isEqualTo("Keller");
    }

    @Test
    void aSubjectSeesOnlyTheirOwnPersonalData() {
        var r = graphql("subject-token", " Frank ", ALL);
        assertThat(byName(r, "frank").path("email").asText()).isEqualTo("frank.meier@example.com");
        assertThat(byName(r, "grace").path("email").asText()).isEqualTo("g***@example.com");
    }

    @Test
    void aCallerThatMayNotNameASubjectIsRefused() {
        var r = graphql("pii-token", "frank", ALL);
        assertThat(r.path("errors").get(0).path("extensions").path("classification").asText()).isEqualTo("FORBIDDEN");
    }

    @Test
    void oneEmployeeByUsernameAndFilters() {
        var one = graphql("pii-token", null, "{ employee(username: \"FRANK\") { username jobTitle } }");
        assertThat(one.path("data").path("employee").path("jobTitle").asText()).isEqualTo("Account Manager");
        assertThat(graphql("pii-token", null, "{ employee(username: \"nobody\") { username } }").path("data").path("employee").isNull()).isTrue();

        var sales = graphql("plain-token", null, "{ employees(filter: {department: \"Sales\", active: true}) { username } }");
        var names = new ArrayList<String>();
        sales.path("data").path("employees").forEach(e -> names.add(e.path("username").asText()));
        assertThat(names).containsExactly("frank");
    }

    @Test
    void theWriterStoresARecordAndIgnoresAnOlderOne() throws Exception {
        Schema schema = new Schema.Parser().parse(new File("../../output-ports/kafka-employee-state/employee-state.avsc"));
        var writer = new ReadModelWriter(jdbc, "unused:9092", "mock://unused", "test");
        writer.apply(state(schema, "Newcomer", 2000));
        writer.apply(state(schema, "Stale", 1000));   // older: ignored
        var row = jdbc.sql("SELECT first_name, jsonb_array_length(phones) AS n FROM employee WHERE username = 'newcomer'")
                .query((rs, i) -> rs.getString("first_name") + rs.getInt("n")).single();
        assertThat(row).isEqualTo("Newcomer1");
    }

    private static GenericRecord state(Schema schema, String firstName, long updatedAt) {
        var r = new GenericData.Record(schema);
        r.put("id", "00000000-0000-4000-8000-0000000000aa");
        r.put("username", "newcomer");
        r.put("firstName", firstName);
        r.put("lastName", "Person");
        r.put("email", null);
        r.put("department", "IT");
        r.put("jobTitle", null);
        r.put("location", null);
        r.put("active", true);
        var phone = new GenericData.Record(schema.getField("phones").schema().getElementType());
        phone.put("number", "+41 5");
        phone.put("type", null);
        r.put("phones", List.of(phone));
        r.put("addresses", List.of());
        r.put("updatedAt", updatedAt);
        return r;
    }
}
