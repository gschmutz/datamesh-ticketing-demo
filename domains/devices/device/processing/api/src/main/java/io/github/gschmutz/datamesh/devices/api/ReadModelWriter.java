package io.github.gschmutz.datamesh.devices.api;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Properties;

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
 * Fills the read model from the two Kafka output ports of the product. Every write is idempotent, so a redelivered
 * record changes nothing: a device is replaced only by a record that is not older than the stored one, a print job is
 * an immutable fact that is stored once.
 */
@Component
@ConditionalOnProperty(name = "writer.enabled", havingValue = "true", matchIfMissing = true)
public class ReadModelWriter implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ReadModelWriter.class);
    static final String DEVICES = "pub.devices.device.state.v1", JOBS = "pub.devices.print-job.event.v1";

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
                c.subscribe(List.of(DEVICES, JOBS));
                log.info("Read model writer subscribed to {} and {}", DEVICES, JOBS);
                while (running) {
                    var records = c.poll(Duration.ofSeconds(1));
                    for (ConsumerRecord<String, GenericRecord> r : records) apply(r);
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

    void apply(ConsumerRecord<String, GenericRecord> r) {
        GenericRecord v = r.value();
        if (v == null) return;   // a tombstone: devices are never deleted
        if (r.topic().equals(DEVICES)) device(v); else if (r.topic().equals(JOBS)) job(v);
    }

    void device(GenericRecord v) {
        jdbc.sql("""
                INSERT INTO device(tag, type, model, building, floor, room, firmware_version, status, last_error, toner_percent, last_seen_at, updated_at)
                VALUES (:tag, :type, :model, :building, :floor, :room, :fw, :status, :err, :toner, :seen, :updated)
                ON CONFLICT (tag) DO UPDATE SET type = EXCLUDED.type, model = EXCLUDED.model, building = EXCLUDED.building,
                    floor = EXCLUDED.floor, room = EXCLUDED.room, firmware_version = EXCLUDED.firmware_version,
                    status = EXCLUDED.status, last_error = EXCLUDED.last_error, toner_percent = EXCLUDED.toner_percent,
                    last_seen_at = EXCLUDED.last_seen_at, updated_at = EXCLUDED.updated_at
                WHERE EXCLUDED.updated_at >= device.updated_at""")
                .param("tag", s(v, "tag")).param("type", s(v, "type")).param("model", s(v, "model"))
                .param("building", s(v, "building")).param("floor", i(v, "floor")).param("room", s(v, "room"))
                .param("fw", s(v, "firmwareVersion")).param("status", s(v, "status")).param("err", s(v, "lastError"))
                .param("toner", i(v, "tonerPercent")).param("seen", t(v, "lastSeenAt")).param("updated", t(v, "updatedAt")).update();
    }

    void job(GenericRecord v) {
        jdbc.sql("""
                INSERT INTO print_job(job_id, printer, username, pages, outcome, error, printed_at)
                VALUES (:id, :printer, :username, :pages, :outcome, :error, :at) ON CONFLICT (job_id) DO NOTHING""")
                .param("id", (Long) v.get("jobId")).param("printer", s(v, "printer")).param("username", s(v, "username"))
                .param("pages", i(v, "pages")).param("outcome", s(v, "outcome")).param("error", s(v, "error"))
                .param("at", t(v, "printedAt")).update();
    }

    private static String s(GenericRecord r, String f) { Object o = r.get(f); return o == null ? null : o.toString(); }

    private static Integer i(GenericRecord r, String f) { Object o = r.get(f); return o == null ? null : ((Number) o).intValue(); }

    private static OffsetDateTime t(GenericRecord r, String f) {
        Object o = r.get(f);
        return o == null ? null : OffsetDateTime.ofInstant(Instant.ofEpochMilli(((Number) o).longValue()), ZoneOffset.UTC);
    }
}
