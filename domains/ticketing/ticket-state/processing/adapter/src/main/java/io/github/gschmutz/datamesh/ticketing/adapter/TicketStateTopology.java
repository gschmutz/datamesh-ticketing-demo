package io.github.gschmutz.datamesh.ticketing.adapter;

import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.confluent.kafka.streams.serdes.avro.GenericAvroSerde;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Grouped;
import org.apache.kafka.streams.kstream.KTable;
import org.apache.kafka.streams.kstream.Materialized;
import org.apache.kafka.streams.kstream.Produced;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The heart of the Adapter: joins the raw change records of the legacy "ticket" and "comment" tables
 * into one complete TicketState record per ticket and publishes it on the compacted state topic.
 */
@Component
public class TicketStateTopology {

    private static final Logger log = LoggerFactory.getLogger(TicketStateTopology.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AdapterApplication.Props props;
    private final Schema schema;
    private KafkaStreams streams;

    public TicketStateTopology(AdapterApplication.Props props) throws IOException {
        this.props = props;
        try (InputStream in = getClass().getResourceAsStream("/ticket-state.avsc")) {
            this.schema = new Schema.Parser().parse(in);
        }
    }

    @PostConstruct
    void start() {
        Map<String, String> serdeConfig = Map.of("schema.registry.url", props.schemaRegistryUrl(),
                "auto.register.schemas", "true");
        GenericAvroSerde avroSerde = new GenericAvroSerde();
        avroSerde.configure(serdeConfig, false);

        StreamsBuilder builder = new StreamsBuilder();

        // The legacy tables are normalized and cryptic (tkt, tkt_cmt, usr, numeric codes). The adapter denormalizes
        // them into the TicketState contract: names instead of user ids, enum symbols instead of codes.

        // people, by usr_id -> name
        KTable<Long, String> users = builder
                .stream(props.userTopic(), Consumed.with(Serdes.String(), Serdes.String()))
                .filter((k, v) -> v != null)
                .map((k, v) -> KeyValue.pair(parse(v).get("usr_id").asLong(), parse(v).get("usr_nm").asText()))
                .toTable(Materialized.with(Serdes.Long(), Serdes.String()));

        // ticket table: re-keyed by ticket id (the Debezium key is a JSON envelope)
        KTable<Long, String> tickets = builder
                .stream(props.ticketTopic(), Consumed.with(Serdes.String(), Serdes.String()))
                .filter((k, v) -> v != null)
                .map((k, v) -> KeyValue.pair(parse(v).get("tkt_id").asLong(), v))
                .toTable(Materialized.with(Serdes.Long(), Serdes.String()));

        // foreign-key joins on the user table: reporter (mandatory) and assignee (optional)
        KTable<Long, String> ticketsWithPeople = tickets
                .join(users, t -> parse(t).get("rptr_usr_id").asLong(), (t, name) -> with(t, "rptr_nm", name),
                        Materialized.with(Serdes.Long(), Serdes.String()))
                .leftJoin(users, t -> {
                    JsonNode a = parse(t).get("asgn_usr_id");
                    return a == null || a.isNull() ? null : a.asLong();
                }, (t, name) -> name == null ? t : with(t, "asgn_nm", name),
                        Materialized.with(Serdes.Long(), Serdes.String()));

        // comments by comment id, with the author's name, then aggregated per ticket into {commentId -> comment};
        // append-only, so replays are idempotent
        KTable<Long, String> commentsWithAuthor = builder
                .stream(props.commentTopic(), Consumed.with(Serdes.String(), Serdes.String()))
                .filter((k, v) -> v != null)
                .map((k, v) -> KeyValue.pair(parse(v).get("cmt_id").asLong(), v))
                .toTable(Materialized.with(Serdes.Long(), Serdes.String()))
                .join(users, c -> parse(c).get("usr_id").asLong(), (c, name) -> with(c, "author_nm", name),
                        Materialized.with(Serdes.Long(), Serdes.String()));
        KTable<Long, String> comments = commentsWithAuthor
                .toStream()
                .filter((k, v) -> v != null)
                .map((k, v) -> KeyValue.pair(parse(v).get("tkt_id").asLong(), v))
                .groupByKey(Grouped.with(Serdes.Long(), Serdes.String()))
                .aggregate(() -> "{}", (ticketId, v, agg) -> {
                    ObjectNode map = (ObjectNode) parse(agg);
                    JsonNode c = parse(v);
                    map.set(c.get("cmt_id").asText(), c);
                    return map.toString();
                }, Materialized.with(Serdes.Long(), Serdes.String()));

        // the request key a ticket was created with (legacy tkt_req), re-keyed by ticket id
        KTable<Long, String> requestIds = builder
                .stream(props.requestTopic(), Consumed.with(Serdes.String(), Serdes.String()))
                .filter((k, v) -> v != null)
                .map((k, v) -> KeyValue.pair(parse(v).get("tkt_id").asLong(), parse(v).get("req_key").asText()))
                .toTable(Materialized.with(Serdes.Long(), Serdes.String()));

        ticketsWithPeople.leftJoin(comments, this::toRecord)
                .leftJoin(requestIds, (rec, requestId) -> {
                    if (requestId == null) return rec;
                    GenericRecord copy = new GenericData.Record((GenericData.Record) rec, true);
                    copy.put("requestId", requestId);
                    return copy;
                })
                .toStream()
                .map((id, rec) -> KeyValue.pair(String.valueOf(id), rec))
                .to(props.stateTopic(), Produced.with(Serdes.String(), avroSerde));

        Properties p = new Properties();
        p.put(StreamsConfig.APPLICATION_ID_CONFIG, "ticketing-adapter");
        p.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, props.kafkaBootstrap());
        p.put(StreamsConfig.REPLICATION_FACTOR_CONFIG, 1);
        p.put(StreamsConfig.COMMIT_INTERVAL_MS_CONFIG, 500);
        p.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0); // emit every change, no de-duplication
        p.put(StreamsConfig.consumerPrefix("auto.offset.reset"), "earliest");

        streams = new KafkaStreams(builder.build(), p);
        // fail fast: let the container restart us instead of lingering without a working topology
        streams.setStateListener((now, old) -> {
            if (now == KafkaStreams.State.ERROR) {
                log.error("Kafka Streams entered ERROR state, exiting");
                System.exit(1);
            }
        });
        streams.start();
        log.info("Ticket state topology started: {} + {} + {} + {} -> {}", props.ticketTopic(), props.commentTopic(),
                props.requestTopic(), props.userTopic(), props.stateTopic());
    }

    @PreDestroy
    void stop() {
        if (streams != null) streams.close();
    }

    /** Legacy status codes: 1 open, 2 in progress, 3 resolved, 4 closed. */
    private static final String[] STATUS_BY_CODE = {"OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED"};
    /** Legacy priority codes: 1 is the MOST urgent. */
    private static final String[] PRIORITY_BY_CODE = {"CRITICAL", "HIGH", "MEDIUM", "LOW"};

    private GenericRecord toRecord(String ticketJson, String commentsJson) {
        JsonNode t = parse(ticketJson);
        long createdAt = millis(t.get("crt_ts"));
        long updatedAt = millis(t.get("upd_ts"));

        Schema commentSchema = schema.getField("comments").schema().getElementType();
        List<JsonNode> commentNodes = new ArrayList<>();
        if (commentsJson != null) parse(commentsJson).forEach(commentNodes::add);
        commentNodes.sort(Comparator.comparingLong(c -> c.get("cmt_id").asLong()));

        List<GenericRecord> comments = new ArrayList<>();
        for (JsonNode c : commentNodes) {
            GenericRecord cr = new GenericData.Record(commentSchema);
            cr.put("id", c.get("cmt_id").asLong());
            cr.put("author", c.get("author_nm").asText());
            cr.put("text", c.get("cmt_txt").asText());
            long ts = millis(c.get("crt_ts"));
            cr.put("createdAt", ts);
            updatedAt = Math.max(updatedAt, ts);
            comments.add(cr);
        }

        GenericRecord r = new GenericData.Record(schema);
        r.put("id", t.get("tkt_id").asLong());
        r.put("title", t.get("tkt_ttl").asText());
        r.put("description", nullable(t, "tkt_dsc"));
        r.put("priority", enumSymbol("priority", PRIORITY_BY_CODE[t.get("prio_cd").asInt() - 1]));
        r.put("status", enumSymbol("status", STATUS_BY_CODE[t.get("stat_cd").asInt() - 1]));
        r.put("reporter", t.get("rptr_nm").asText());
        r.put("assignee", nullable(t, "asgn_nm"));
        r.put("requestId", null);
        r.put("createdAt", createdAt);
        r.put("updatedAt", updatedAt);
        r.put("comments", comments);
        return r;
    }

    /** Returns the JSON with one more field. */
    private static String with(String json, String field, String value) {
        return ((ObjectNode) parse(json)).put(field, value).toString();
    }

    private Object enumSymbol(String field, String value) {
        return new GenericData.EnumSymbol(schema.getField(field).schema(), value);
    }

    private static String nullable(JsonNode n, String f) {
        JsonNode v = n.get(f);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static long millis(JsonNode n) {
        return OffsetDateTime.parse(n.asText()).toInstant().toEpochMilli();
    }

    private static JsonNode parse(String s) {
        try {
            return JSON.readTree(s);
        } catch (IOException e) {
            throw new IllegalStateException("Invalid JSON: " + s, e);
        }
    }
}
