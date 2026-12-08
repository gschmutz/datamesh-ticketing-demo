package io.github.gschmutz.datamesh.employees.master;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import io.confluent.kafka.serializers.KafkaAvroSerializer;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Transactional outbox: writes the full state of an employee, as an Avro record of the schema registered for the topic,
 * into the table hr.outbox, in the transaction of the change. The row is deleted at once; Debezium reads the insert from
 * the write-ahead log and publishes the payload to the topic, keyed by the employee id.
 */
@Component
public class Outbox {

    private final JdbcClient jdbc;
    private final String topic;
    private final KafkaAvroSerializer serializer = new KafkaAvroSerializer();
    private final Schema schema;
    private final Schema phoneSchema, addressSchema;

    public Outbox(JdbcClient jdbc, @Value("${outbox.topic}") String topic,
                  @Value("${outbox.schema-registry-url}") String registry) throws IOException {
        this.jdbc = jdbc;
        this.topic = topic;
        try (InputStream in = getClass().getResourceAsStream("/employee-state.avsc")) {
            this.schema = new Schema.Parser().parse(in);
        }
        this.phoneSchema = schema.getField("phones").schema().getElementType();
        this.addressSchema = schema.getField("addresses").schema().getElementType();
        // the schema is registered by the platform (control-ports/schema-registry.json): the latest version is used
        Map<String, Object> config = new HashMap<>();
        config.put("schema.registry.url", registry);
        config.put("auto.register.schemas", false);
        config.put("use.latest.version", true);
        serializer.configure(config, false);
    }

    /** Appends the state of the employee to the outbox; call inside the transaction that changed the employee. */
    public void publish(Employee e) {
        byte[] payload = serializer.serialize(topic, record(e));
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO outbox(id, event_type, event_key, payload) VALUES (:id, 'employee', :key, :payload)")
                .param("id", id).param("key", e.id()).param("payload", payload).update();
        jdbc.sql("DELETE FROM outbox WHERE id = :id").param("id", id).update();
    }

    GenericRecord record(Employee e) {
        var r = new GenericData.Record(schema);
        r.put("id", e.id());
        r.put("username", e.username());
        r.put("firstName", e.firstName());
        r.put("lastName", e.lastName());
        r.put("email", e.email());
        r.put("department", e.department());
        r.put("jobTitle", e.jobTitle());
        r.put("location", e.location());
        r.put("active", e.active());
        var phones = new ArrayList<GenericRecord>();
        for (var p : e.phones()) {
            var pr = new GenericData.Record(phoneSchema);
            pr.put("number", p.number());
            pr.put("type", p.type());
            phones.add(pr);
        }
        r.put("phones", phones);
        var addresses = new ArrayList<GenericRecord>();
        for (var a : e.addresses()) {
            var ar = new GenericData.Record(addressSchema);
            ar.put("street", a.street());
            ar.put("zipCode", a.zipCode());
            ar.put("city", a.city());
            ar.put("country", a.country());
            ar.put("type", a.type());
            addresses.add(ar);
        }
        r.put("addresses", addresses);
        r.put("updatedAt", e.updatedAt().toEpochMilli());
        return r;
    }
}
