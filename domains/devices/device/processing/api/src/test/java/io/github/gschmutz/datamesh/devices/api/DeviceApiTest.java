package io.github.gschmutz.datamesh.devices.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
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
@Import(DeviceApiTest.TestTokens.class)
class DeviceApiTest {

    /** Stands in for Keycloak: the token names the roles; "plain-token" has none. Everything else is rejected. */
    @TestConfiguration
    static class TestTokens {
        @Bean @Primary
        JwtDecoder testJwtDecoder() {
            return token -> {
                List<String> roles = switch (token) {
                    case "jobs-token" -> List.of("devices-read-jobs");
                    case "pii-token" -> List.of("devices-read-pii");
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
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/graphql/50_device-readmodel.sql"),
                    "/docker-entrypoint-initdb.d/50_device-readmodel.sql");

    @Container
    static final GenericContainer<?> OPA = new GenericContainer<>("openpolicyagent/opa:1.22.2")
            .withCopyFileToContainer(MountableFile.forHostPath("../../output-ports/policy/device-access.rego"), "/policy/device-access.rego")
            .withCommand("run", "--server", "--addr=:8181", "/policy/device-access.rego")
            .withExposedPorts(8181).waitingFor(Wait.forHttp("/health").forPort(8181));

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("opa.url", () -> "http://" + OPA.getHost() + ":" + OPA.getMappedPort(8181));
        r.add("spring.datasource.url", () -> "jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(5432) + "/devices?currentSchema=readmodel");
        r.add("spring.datasource.username", () -> "devices_app");
        r.add("spring.datasource.password", () -> "devices_app");
    }

    @LocalServerPort int port;

    /** Two printers (PRT-1 jammed, PRT-2 fine) and four jobs: frank twice and grace twice, one of frank's failed. */
    @BeforeAll
    static void data() throws Exception {
        try (var c = java.sql.DriverManager.getConnection("jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(5432) + "/devices",
                "postgres", "postgres"); var st = c.createStatement()) {
            st.execute("""
                    INSERT INTO readmodel.device(tag,type,model,building,floor,room,firmware_version,status,last_error,toner_percent,last_seen_at,updated_at) VALUES
                    ('PRT-1','PRINTER','Ricoh','HQ',2,'2.05','2.9.0','ERROR','PAPER_JAM',80,'2026-12-01T10:00:00Z','2026-12-01T10:00:00Z'),
                    ('PRT-2','PRINTER','HP','HQ',1,'1.04','4.1.2','ONLINE',NULL,60,'2026-12-01T10:00:00Z','2026-12-01T09:00:00Z')""");
            st.execute("""
                    INSERT INTO readmodel.print_job(job_id,printer,username,pages,outcome,error,printed_at) VALUES
                    (1,'PRT-1','frank',3,'PRINTED',NULL,'2026-12-01T08:00:00Z'),
                    (2,'PRT-1','grace',5,'PRINTED',NULL,'2026-12-01T08:30:00Z'),
                    (3,'PRT-1','frank',2,'FAILED','PAPER_JAM','2026-12-01T09:00:00Z'),
                    (4,'PRT-2','grace',9,'PRINTED',NULL,'2026-12-01T09:30:00Z')""");
        }
    }

    private JsonNode graphql(String token, String subject, String query) {
        var headers = new HttpHeaders();
        if (token != null) headers.setBearerAuth(token);
        if (subject != null) headers.set(AccessPolicy.SUBJECT_HEADER, subject);
        return new TestRestTemplate().postForObject("http://localhost:" + port + "/graphql",
                new HttpEntity<>(Map.of("query", query), headers), JsonNode.class);
    }

    private static List<String> texts(JsonNode array, String field) {
        var out = new ArrayList<String>();
        array.forEach(n -> out.add(n.get(field).asText()));
        return out;
    }

    @Test
    void requestsWithoutAValidTokenAreRefused() {
        var anonymous = new TestRestTemplate();
        assertThat(anonymous.postForEntity("http://localhost:" + port + "/graphql", Map.of("query", "{ devices { tag } }"), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var headers = new HttpHeaders();
        headers.setBearerAuth("forged");
        assertThat(anonymous.postForEntity("http://localhost:" + port + "/graphql", new HttpEntity<>(Map.of("query", "{ devices { tag } }"), headers),
                String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void devicesAreReadByAnyAuthenticatedCaller() {
        JsonNode r = graphql("plain-token", null, "{ devices { tag status lastError tonerPercent updatedAt } }");
        assertThat(texts(r.get("data").get("devices"), "tag")).containsExactly("PRT-1", "PRT-2");
        assertThat(r.get("data").get("devices").get(0).get("lastError").asText()).isEqualTo("PAPER_JAM");
        assertThat(r.get("data").get("devices").get(0).get("updatedAt").asText()).isEqualTo("2026-12-01T10:00:00Z");
        assertThat(graphql("plain-token", null, "{ devices(filter: {hasError: true}) { tag } }").get("data").get("devices")).hasSize(1);
        assertThat(graphql("plain-token", null, "{ devices(filter: {floor: 1}) { tag } }").get("data").get("devices").get(0).get("tag").asText()).isEqualTo("PRT-2");
        assertThat(graphql("plain-token", null, "{ devices(limit: 1, offset: 1) { tag } }").get("data").get("devices").get(0).get("tag").asText()).isEqualTo("PRT-2");
    }

    @Test
    void aDeviceIsFoundByItsTagInAnyCaseAndAnUnknownOneIsNull() {
        assertThat(graphql("plain-token", null, "{ device(tag: \"prt-1\") { tag } }").get("data").get("device").get("tag").asText()).isEqualTo("PRT-1");
        assertThat(graphql("plain-token", null, "{ device(tag: \"nope\") { tag } }").get("data").get("device").isNull()).isTrue();
        assertThat(graphql("plain-token", null, "mutation { x }").has("errors")).isTrue();
    }

    @Test
    void aCallerWithoutARoleSeesNoPrintJobs() {
        assertThat(graphql("plain-token", null, "{ printJobs { jobId } }").get("data").get("printJobs")).isEmpty();
        assertThat(graphql("plain-token", null, "{ device(tag:\"PRT-1\") { printJobs { jobId } } }").get("data").get("device").get("printJobs")).isEmpty();
    }

    @Test
    void readJobsSeesAllJobsNewestFirstWithMaskedUsernames() {
        JsonNode jobs = graphql("jobs-token", null, "{ printJobs { jobId username outcome } }").get("data").get("printJobs");
        assertThat(texts(jobs, "jobId")).containsExactly("4", "3", "2", "1");
        assertThat(texts(jobs, "username")).containsExactly("g***e", "f***k", "g***e", "f***k");
    }

    @Test
    void readPiiSeesTheUsernames() {
        JsonNode jobs = graphql("pii-token", null, "{ printJobs(filter: {outcome: FAILED}) { username error } }").get("data").get("printJobs");
        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).get("username").asText()).isEqualTo("frank");
        assertThat(jobs.get(0).get("error").asText()).isEqualTo("PAPER_JAM");
    }

    @Test
    void printJobsAreNestedOnTheDeviceAndTheDeviceOnTheJob() {
        JsonNode d = graphql("pii-token", null,
                "{ device(tag:\"PRT-1\") { status printJobs(outcome: FAILED) { jobId username device { tag } } } }").get("data").get("device");
        assertThat(d.get("status").asText()).isEqualTo("ERROR");
        assertThat(texts(d.get("printJobs"), "jobId")).containsExactly("3");
        assertThat(d.get("printJobs").get(0).get("device").get("tag").asText()).isEqualTo("PRT-1");
        JsonNode all = graphql("jobs-token", null, "{ devices { tag printJobs(limit: 1) { jobId username } } }").get("data").get("devices");
        assertThat(all.get(0).get("printJobs").get(0).get("jobId").asText()).isEqualTo("3");
        assertThat(all.get(0).get("printJobs").get(0).get("username").asText()).isEqualTo("f***k");
    }

    @Test
    void aSubjectSeesOnlyItsOwnJobsUnmasked() {
        JsonNode jobs = graphql("subject-token", "FRANK", "{ printJobs { jobId username } }").get("data").get("printJobs");
        assertThat(texts(jobs, "jobId")).containsExactly("3", "1");
        assertThat(texts(jobs, "username")).containsExactly("frank", "frank");
        JsonNode nested = graphql("subject-token", "grace", "{ device(tag:\"PRT-1\") { printJobs { jobId } } }").get("data").get("device").get("printJobs");
        assertThat(texts(nested, "jobId")).containsExactly("2");
        assertThat(graphql("subject-token", "nobody", "{ printJobs { jobId } }").get("data").get("printJobs")).isEmpty();
        assertThat(graphql("subject-token", null, "{ printJobs { jobId } }").get("data").get("printJobs")).isEmpty();
    }

    @Test
    void namingASubjectWithoutTheRoleIsForbidden() {
        JsonNode r = graphql("jobs-token", "frank", "{ printJobs { jobId } }");
        assertThat(r.get("errors").get(0).get("extensions").get("classification").asText()).isEqualTo("FORBIDDEN");
    }

    @Test
    void filteringByAMaskedUsernameIsRefusedButAllowedWithTheRoleOrASubject() {
        JsonNode refused = graphql("jobs-token", null, "{ printJobs(filter: {username: \"frank\"}) { jobId } }");
        assertThat(refused.get("errors").get(0).get("extensions").get("classification").asText()).isEqualTo("FORBIDDEN");
        assertThat(graphql("pii-token", null, "{ printJobs(filter: {username: \"FRANK\"}) { jobId } }").get("data").get("printJobs")).hasSize(2);
        assertThat(graphql("subject-token", "frank", "{ printJobs(filter: {username: \"grace\"}) { jobId } }").get("data").get("printJobs")).isEmpty();
    }

    @Test
    void jobsCanBeFilteredByPrinterAndTimeAndPaged() {
        assertThat(texts(graphql("pii-token", null, "{ printJobs(filter: {printer: \"prt-2\"}) { jobId } }").get("data").get("printJobs"), "jobId")).containsExactly("4");
        assertThat(texts(graphql("pii-token", null, "{ printJobs(filter: {since: \"2026-12-01T09:00:00Z\"}) { jobId } }").get("data").get("printJobs"), "jobId")).containsExactly("4", "3");
        assertThat(texts(graphql("pii-token", null, "{ printJobs(limit: 1, offset: 1) { jobId } }").get("data").get("printJobs"), "jobId")).containsExactly("3");
        assertThat(graphql("pii-token", null, "{ printJobs(filter: {since: \"yesterday\"}) { jobId } }").has("errors")).isTrue();
    }
}
