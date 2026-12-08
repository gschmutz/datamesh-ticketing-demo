package io.github.gschmutz.datamesh.employees.master;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.confluent.kafka.schemaregistry.avro.AvroSchema;
import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/** The master against a real PostgreSQL (its own DDL and seed) and a mock Schema Registry holding the real schema. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MasterTest {

    static final String SCOPE = "employee-master-test", TOPIC = "pub.employees.employee.state.v1";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:18")
            .withDatabaseName("postgres").withUsername("postgres").withPassword("postgres")
            .withCopyFileToContainer(MountableFile.forHostPath("src/test/resources/00_test-db.sql"), "/docker-entrypoint-initdb.d/00_test-db.sql")
            .withCopyFileToContainer(MountableFile.forHostPath("60_employee-master.sql"), "/docker-entrypoint-initdb.d/60_employee-master.sql");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(5432) + "/employees?currentSchema=hr");
        r.add("spring.datasource.username", () -> "postgres");
        r.add("spring.datasource.password", () -> "postgres");
        r.add("outbox.schema-registry-url", () -> "mock://" + SCOPE);
    }

    @BeforeAll
    static void registerSchema() throws Exception {
        try (InputStream in = MasterTest.class.getResourceAsStream("/employee-state.avsc")) {
            MockSchemaRegistry.getClientForScope(SCOPE).register(TOPIC + "-value", new AvroSchema(new Schema.Parser().parse(in)));
        }
    }

    @LocalServerPort int port;
    @Autowired Outbox outbox;
    @Autowired JdbcClient jdbc;

    private String url(String path) { return "http://localhost:" + port + path; }

    @Test
    void theSeededPeopleAreThere() {
        var all = new TestRestTemplate().getForObject(url("/api/employees"), Employee[].class);
        assertThat(all).hasSize(10);
        var frank = new TestRestTemplate().getForObject(url("/api/employees/FRANK"), Employee.class);
        assertThat(frank.email()).isEqualTo("frank.meier@example.com");
        assertThat(frank.phones()).extracting(Employee.Phone::number).containsExactly("+41 79 555 01 11");
        assertThat(frank.addresses()).hasSize(1);
    }

    @Test
    void anEmployeeIsCreatedThenReplacedAndNeverDeleted() {
        var http = new TestRestTemplate();
        var body = Map.of("firstName", "Mia", "lastName", "Neu", "email", "mia.neu@example.com", "department", "Sales", "active", true,
                "phones", List.of(Map.of("number", "+41 1", "type", "WORK")));
        var created = http.exchange(url("/api/employees/Mia.Neu"), org.springframework.http.HttpMethod.PUT,
                new org.springframework.http.HttpEntity<>(body), Employee.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().username()).isEqualTo("mia.neu");
        String id = created.getBody().id();

        var left = Map.of("firstName", "Mia", "lastName", "Neu", "active", false, "phones", List.of());
        var replaced = http.exchange(url("/api/employees/mia.neu"), org.springframework.http.HttpMethod.PUT,
                new org.springframework.http.HttpEntity<>(left), Employee.class);
        assertThat(replaced.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replaced.getBody().id()).isEqualTo(id);
        assertThat(replaced.getBody().active()).isFalse();
        assertThat(replaced.getBody().email()).isNull();
        assertThat(replaced.getBody().phones()).isEmpty();
    }

    @Test
    void invalidInputIsRefused() {
        var http = new TestRestTemplate();
        var put = http.exchange(url("/api/employees/x"), org.springframework.http.HttpMethod.PUT,
                new org.springframework.http.HttpEntity<>(Map.of("firstName", "X", "lastName", "Y")), Map.class);
        assertThat(put.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);   // username too short
        var noName = http.exchange(url("/api/employees/someone"), org.springframework.http.HttpMethod.PUT,
                new org.springframework.http.HttpEntity<>(Map.of("firstName", "X")), Map.class);
        assertThat(noName.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.getForEntity(url("/api/employees/nobody"), Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void theOutboxRecordIsTheRegisteredSchema() {
        var e = new Employee("11111111-1111-4111-8111-111111111111", "zed", "Zed", "Zero", null, "IT", null, "Bern", true,
                List.of(new Employee.Phone("+41 2", null)), List.of(new Employee.Address(null, null, "Bern", "CH", "WORK")),
                Instant.parse("2026-12-08T10:00:00Z"));
        var ser = new io.confluent.kafka.serializers.KafkaAvroSerializer();
        ser.configure(Map.of("schema.registry.url", "mock://" + SCOPE, "auto.register.schemas", false, "use.latest.version", true), false);
        byte[] bytes = ser.serialize(TOPIC, outbox.record(e));
        var de = new KafkaAvroDeserializer();
        de.configure(Map.of("schema.registry.url", "mock://" + SCOPE), false);
        GenericRecord back = (GenericRecord) de.deserialize(TOPIC, bytes);
        assertThat(back.get("username").toString()).isEqualTo("zed");
        assertThat(back.get("email")).isNull();
        assertThat(back.get("updatedAt")).isEqualTo(Instant.parse("2026-12-08T10:00:00Z").toEpochMilli());
    }

    @Test
    void republishNeedsNoRowsToStay() {
        var r = new TestRestTemplate().postForObject(url("/api/employees/republish"), null, Map.class);
        assertThat((Integer) r.get("published")).isGreaterThanOrEqualTo(10);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isZero();
    }

    @Test
    void theManagementPageIsServed() {
        var page = new TestRestTemplate().getForEntity(url("/"), String.class);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).contains("Employee master").contains("/api/employees");
    }
}
