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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Turns add-comment commands into calls of the legacy REST API. A command the legacy system refuses (unknown ticket,
 * blank text) is published on the rejected topic; a legacy system that cannot be reached is retried.
 * The legacy API has no idempotency key for comments, so a redelivered command (after a crash between the call and
 * the offset commit) can add the comment twice: delivery is at least once.
 */
@Component
public class AddCommentHandler {

    private static final Logger log = LoggerFactory.getLogger(AddCommentHandler.class);

    private final RestClient legacy;
    private final KafkaTemplate<String, GenericRecord> kafka;
    private final String rejectedTopic;
    private final Schema rejectedSchema;
    private final ObjectMapper json = new ObjectMapper();

    public AddCommentHandler(KafkaTemplate<String, GenericRecord> kafka, CommandHandlerApplication.Props props,
                             @Value("${handler.add-comment-rejected-topic}") String rejectedTopic) throws IOException {
        this.kafka = kafka;
        this.rejectedTopic = rejectedTopic;
        var rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(3000);
        rf.setReadTimeout(10000);
        this.legacy = RestClient.builder().baseUrl(props.legacyUrl()).requestFactory(rf).build();
        Schema.Parser parser = new Schema.Parser();
        parser.parse(resource("/add-comment-command.avsc"));
        this.rejectedSchema = parser.parse(resource("/add-comment-rejected.avsc"));
    }

    @KafkaListener(topics = "${handler.add-comment-topic}")
    public void on(ConsumerRecord<String, GenericRecord> record) {
        GenericRecord cmd = record.value();
        Header h = record.headers().lastHeader(CreateTicketHandler.REQUEST_ID);
        if (cmd == null || h == null) {
            log.warn("Skipping record at offset {}: {}", record.offset(), cmd == null ? "no value" : "no requestId header");
            return;
        }
        Header by = record.headers().lastHeader("requestedBy");
        if (by != null) {
            log.info("Command {} requested by {}", new String(h.value(), StandardCharsets.UTF_8), new String(by.value(), StandardCharsets.UTF_8));
        }
        handle(new String(h.value(), StandardCharsets.UTF_8), cmd);
    }

    void handle(String requestId, GenericRecord cmd) {
        Map<String, Object> body = Map.of("author", String.valueOf(cmd.get("author")), "text", String.valueOf(cmd.get("text")));
        try {
            legacy.post().uri("/api/tickets/{id}/comments", cmd.get("ticketId")).contentType(MediaType.APPLICATION_JSON)
                    .body(body).retrieve().toBodilessEntity();
            log.info("Command {} -> comment on ticket {}", requestId, cmd.get("ticketId"));
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().is5xxServerError() || e.getStatusCode().value() == 429) {
                throw new CreateTicketHandler.TransientFailure("Legacy system answered " + e.getStatusCode().value(), e);
            }
            reject(requestId, cmd, e.getStatusCode().value(), reason(e));
        } catch (ResourceAccessException e) {
            throw new CreateTicketHandler.TransientFailure("Legacy system not reachable: " + e.getMessage(), e);
        }
    }

    private void reject(String requestId, GenericRecord cmd, int status, String reason) {
        GenericRecord r = new GenericData.Record(rejectedSchema);
        r.put("requestId", requestId);
        r.put("reason", reason);
        r.put("httpStatus", status);
        r.put("rejectedAt", Instant.now().toEpochMilli());
        r.put("command", cmd);
        kafka.send(rejectedTopic, requestId, r).join();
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

    private String resource(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
