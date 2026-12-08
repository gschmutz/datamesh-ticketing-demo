package io.github.gschmutz.datamesh.ticketing.advisor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the three data products from the beginning at every start (no committed offsets: the state is rebuilt).
 * While it catches up it only learns; when it has read to the end it checks every open ticket once, and from then on
 * each ticket record as it arrives. A ticket is commented on at most once per run, and never when its comments already
 * contain one by the persona.
 */
public class Feed implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(Feed.class);
    static final String TICKETS = "pub.ticketing.ticket.state.v1", DEVICES = "pub.devices.device.state.v1", JOBS = "pub.devices.print-job.event.v1";

    private final Properties config = new Properties();
    private final State state;
    private final Rules rules;
    private final FrontDoorClient frontDoor;
    private final String persona;
    private final Set<Long> commented = ConcurrentHashMap.newKeySet();
    private volatile boolean running = true;

    public Feed(String bootstrap, String schemaRegistry, State state, Rules rules, FrontDoorClient frontDoor, String persona) {
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, io.confluent.kafka.serializers.KafkaAvroDeserializer.class);
        config.put("schema.registry.url", schemaRegistry);
        config.put("specific.avro.reader", false);
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        this.state = state;
        this.rules = rules;
        this.frontDoor = frontDoor;
        this.persona = persona;
    }

    public void stop() { running = false; }

    @Override
    public void run() {
        try (var consumer = new KafkaConsumer<String, GenericRecord>(config)) {
            List<TopicPartition> parts = new ArrayList<>();
            for (String t : List.of(TICKETS, DEVICES, JOBS)) consumer.partitionsFor(t).forEach(p -> parts.add(new TopicPartition(t, p.partition())));
            consumer.assign(parts);
            consumer.seekToBeginning(parts);
            Map<TopicPartition, Long> end = consumer.endOffsets(parts);
            boolean caughtUp = false;
            log.info("Catching up on {} partitions", parts.size());
            while (running) {
                for (ConsumerRecord<String, GenericRecord> r : consumer.poll(Duration.ofSeconds(1))) handle(r, caughtUp);
                if (!caughtUp && parts.stream().allMatch(p -> consumer.position(p) >= end.get(p))) {
                    caughtUp = true;
                    log.info("Caught up: {} tickets, {} devices known; checking the open tickets", state.tickets().size(), state.devices().size());
                    new ArrayList<>(state.tickets()).forEach(this::check);
                }
            }
        } catch (RuntimeException e) {
            log.error("The feed stopped: {}", e.toString(), e);
            throw e;
        }
    }

    private void handle(ConsumerRecord<String, GenericRecord> r, boolean live) {
        GenericRecord v = r.value();
        if (v == null) return;
        switch (r.topic()) {
            case DEVICES -> state.put(new Model.Device(s(v, "tag"), s(v, "model"), s(v, "building"), i(v, "floor"), s(v, "room"),
                    s(v, "firmwareVersion"), s(v, "status"), s(v, "lastError"), i(v, "tonerPercent")));
            case JOBS -> state.put(new Model.Job((Long) v.get("jobId"), s(v, "printer"), s(v, "username"), s(v, "outcome"), s(v, "error"), (Long) v.get("printedAt")));
            case TICKETS -> {
                Set<String> authors = new HashSet<>();
                for (Object c : (Iterable<?>) v.get("comments")) authors.add(((GenericRecord) c).get("author").toString());
                var t = new Model.Ticket((Long) v.get("id"), s(v, "title"), s(v, "description"), s(v, "status"), s(v, "reporter"),
                        s(v, "deviceTag"), List.copyOf(authors), (Long) v.get("createdAt"));
                state.put(t);
                if (authors.contains(persona)) commented.add(t.id());
                if (live) check(t);
            }
            default -> { }
        }
    }

    private void check(Model.Ticket t) {
        if (commented.contains(t.id())) return;
        try {
            var advice = rules.advise(t, Instant.now());
            if (advice.isEmpty()) return;
            commented.add(t.id());
            try {
                String rid = frontDoor.addComment(t.id(), persona, advice.get());
                log.info("Ticket {}: comment sent (request {})", t.id(), rid);
            } catch (Exception e) {
                commented.remove(t.id());   // tried again with the next record of the ticket
                log.warn("Ticket {}: the comment could not be sent: {}", t.id(), e.toString());
            }
        } catch (RuntimeException e) {
            log.warn("Ticket {}: the rules failed: {}", t.id(), e.toString());
        }
    }

    /** A record written before a field was added has no such field: it reads as null. */
    private static Object get(GenericRecord r, String f) { return r.getSchema().getField(f) == null ? null : r.get(f); }

    private static String s(GenericRecord r, String f) { Object o = get(r, f); return o == null ? null : o.toString(); }

    private static Integer i(GenericRecord r, String f) { Object o = get(r, f); return o == null ? null : ((Number) o).intValue(); }
}
