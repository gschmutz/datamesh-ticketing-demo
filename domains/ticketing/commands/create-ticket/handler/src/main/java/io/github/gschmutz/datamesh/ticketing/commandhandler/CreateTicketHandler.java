package io.github.gschmutz.datamesh.ticketing.commandhandler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Turns create-ticket commands into calls of the legacy REST API. The request id (Kafka header) is the
 * Idempotency-Key, so a redelivered command returns the same ticket instead of creating a second one.
 * The legacy system itself is unchanged and knows nothing about Kafka.
 */
@Component
public class CreateTicketHandler {

    private static final Logger log = LoggerFactory.getLogger(CreateTicketHandler.class);
    static final String REQUEST_ID = "requestId";

    /** The legacy system cannot be reached or failed: retry later. */
    static class TransientFailure extends RuntimeException {
        TransientFailure(String message, Throwable cause) { super(message, cause); }
    }

    private final RestClient legacy;
    private final KafkaTemplate<String, GenericRecord> kafka;
    private final CommandHandlerApplication.Props props;
    private final Schema commandSchema;
    private final Schema rejectedSchema;
    private final ObjectMapper json = new ObjectMapper();

    public CreateTicketHandler(KafkaTemplate<String, GenericRecord> kafka, CommandHandlerApplication.Props props) throws IOException {
        this.kafka = kafka;
        this.props = props;
        var rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(3000);
        rf.setReadTimeout(10000);
        this.legacy = RestClient.builder().baseUrl(props.legacyUrl()).requestFactory(rf).build();
        Schema.Parser parser = new Schema.Parser();
        this.commandSchema = parser.parse(resource("/create-ticket-command.avsc"));
        this.rejectedSchema = parser.parse(resource("/create-ticket-rejected.avsc"));
    }

    @KafkaListener(topics = "${handler.command-topic}")
    public void on(ConsumerRecord<String, GenericRecord> record) {
        GenericRecord cmd = record.value();
        Header h = record.headers().lastHeader(REQUEST_ID);
        if (cmd == null || h == null) {
            // not a command we can honour: nothing to correlate, skip it
            log.warn("Skipping record at offset {}: {}", record.offset(), cmd == null ? "no value" : "no requestId header");
            return;
        }
        Header by = record.headers().lastHeader("requestedBy");   // the authenticated caller, set by the front door
        if (by != null) {
            log.info("Command {} requested by {}", new String(h.value(), StandardCharsets.UTF_8), new String(by.value(), StandardCharsets.UTF_8));
        }
        handle(new String(h.value(), StandardCharsets.UTF_8), cmd);
    }

    void handle(String requestId, GenericRecord cmd) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("title", str(cmd.get("title")));
        body.put("description", str(cmd.get("description")));
        body.put("priority", str(cmd.get("priority")));
        body.put("reporter", str(cmd.get("reporter")));
        try {
            var response = legacy.post().uri("/api/tickets").contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", requestId).body(body).retrieve().toEntity(Map.class);
            Object id = response.getBody() == null ? null : response.getBody().get("id");
            log.info("Command {} -> ticket {} ({})", requestId, id, response.getStatusCode().value() == 201 ? "created" : "already existed");
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().is5xxServerError() || e.getStatusCode().value() == 429) {
                throw new TransientFailure("Legacy system answered " + e.getStatusCode().value(), e);
            }
            reject(requestId, cmd, e.getStatusCode().value(), reason(e));
        } catch (ResourceAccessException e) {
            throw new TransientFailure("Legacy system not reachable: " + e.getMessage(), e);
        }
    }

    private void reject(String requestId, GenericRecord cmd, int status, String reason) {
        GenericRecord r = new GenericData.Record(rejectedSchema);
        r.put("requestId", requestId);
        r.put("reason", reason);
        r.put("httpStatus", status);
        r.put("rejectedAt", Instant.now().toEpochMilli());
        r.put("command", cmd);
        kafka.send(props.rejectedTopic(), requestId, r).join();
        log.warn("Command {} rejected ({}): {}", requestId, status, reason);
    }

    private String reason(HttpStatusCodeException e) {
        try {
            Object err = json.readValue(e.getResponseBodyAsString(), Map.class).get("error");
            if (err != null) return err.toString();
        } catch (Exception ignored) {
            // fall through
        }
        return e.getStatusText().isEmpty() ? "HTTP " + e.getStatusCode().value() : e.getStatusText();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private String resource(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
