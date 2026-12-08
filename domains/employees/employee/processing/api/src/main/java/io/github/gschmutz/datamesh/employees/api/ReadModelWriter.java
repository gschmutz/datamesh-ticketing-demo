package io.github.gschmutz.datamesh.employees.api;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Fills the read model from the Kafka output port of the product. Every write is idempotent: an employee is replaced
 * only by a record that is not older than the stored one, so a redelivered or reordered record changes nothing.
 */
@Component
@ConditionalOnProperty(name = "writer.enabled", havingValue = "true", matchIfMissing = true)
public class ReadModelWriter implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ReadModelWriter.class);
    static final String TOPIC = "pub.employees.employee.state.v1";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcClient jdbc;
    private final Properties config = new Properties();
    private volatile boolean running;
    private volatile KafkaConsumer<String, GenericRecord> consumer;
    private Thread thread;

    public ReadModelWriter(JdbcClient jdbc, @Value("${writer.kafka-bootstrap}") String bootstrap,
                           @Value("${writer.schema-registry-url}") String registry, @Value("${writer.group-id}") String group) {
        this.jdbc = jdbc;
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        config.put(ConsumerConfig.GROUP_ID_CONFIG, group);
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, io.confluent.kafka.serializers.KafkaAvroDeserializer.class);
        config.put("schema.registry.url", registry);
        config.put("specific.avro.reader", false);
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    }

    @Override
    public void start() {
        running = true;
        thread = new Thread(this::loop, "readmodel-writer");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        var c = consumer;
        if (c != null) c.wakeup();
    }

    @Override
    public boolean isRunning() { return running; }

    private void loop() {
        while (running) {
            try (var c = new KafkaConsumer<String, GenericRecord>(config)) {
                consumer = c;
                c.subscribe(List.of(TOPIC));
                log.info("Read model writer subscribed to {}", TOPIC);
                while (running) {
                    var records = c.poll(Duration.ofSeconds(1));
                    for (ConsumerRecord<String, GenericRecord> r : records) apply(r.value());
                    if (!records.isEmpty()) c.commitSync();
                }
            } catch (WakeupException e) {
                // stopping
            } catch (RuntimeException e) {
                log.error("The writer failed, retrying in 5 s: {}", e.toString());
                try { Thread.sleep(5000); } catch (InterruptedException i) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    void apply(GenericRecord v) {
        if (v == null) return;   // a tombstone: employees are never deleted
        try {
            jdbc.sql("""
                    INSERT INTO employee(id, username, first_name, last_name, email, department, job_title, location, active,
                                         phones, addresses, updated_at)
                    VALUES (:id, :username, :first, :last, :email, :department, :title, :location, :active,
                            CAST(:phones AS JSONB), CAST(:addresses AS JSONB), :updated)
                    ON CONFLICT (id) DO UPDATE SET first_name = EXCLUDED.first_name, last_name = EXCLUDED.last_name,
                        email = EXCLUDED.email, department = EXCLUDED.department, job_title = EXCLUDED.job_title,
                        location = EXCLUDED.location, active = EXCLUDED.active, phones = EXCLUDED.phones,
                        addresses = EXCLUDED.addresses, updated_at = EXCLUDED.updated_at
                    WHERE EXCLUDED.updated_at >= employee.updated_at""")
                    .param("id", UUID.fromString(s(v, "id"))).param("username", s(v, "username"))
                    .param("first", s(v, "firstName")).param("last", s(v, "lastName")).param("email", s(v, "email"))
                    .param("department", s(v, "department")).param("title", s(v, "jobTitle")).param("location", s(v, "location"))
                    .param("active", (Boolean) v.get("active"))
                    .param("phones", json(v.get("phones"), "number", "type"))
                    .param("addresses", json(v.get("addresses"), "street", "zipCode", "city", "country", "type"))
                    .param("updated", OffsetDateTime.ofInstant(Instant.ofEpochMilli(((Number) v.get("updatedAt")).longValue()), ZoneOffset.UTC))
                    .update();
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String s(GenericRecord r, String f) { Object o = r.get(f); return o == null ? null : o.toString(); }

    /** An Avro array of records as a JSON array of objects with these fields. */
    private static String json(Object array, String... fields) throws com.fasterxml.jackson.core.JsonProcessingException {
        var out = new ArrayList<Map<String, Object>>();
        for (Object o : (Iterable<?>) array) {
            var rec = (GenericRecord) o;
            var m = new java.util.LinkedHashMap<String, Object>();
            for (String f : fields) m.put(f, rec.get(f) == null ? null : rec.get(f).toString());
            out.add(m);
        }
        return JSON.writeValueAsString(out);
    }
}
