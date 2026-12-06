package io.github.gschmutz.datamesh.ticketing.commandhandler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/** Handler against a stub of the legacy REST API and a mocked Kafka template. */
class CreateTicketHandlerTest {

    HttpServer legacy;
    int status;
    String answer;
    final AtomicReference<String> idempotencyKey = new AtomicReference<>();
    KafkaTemplate<String, GenericRecord> kafka;
    CreateTicketHandler handler;
    Schema commandSchema;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void start() throws IOException {
        legacy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        legacy.createContext("/api/tickets", ex -> {
            idempotencyKey.set(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        legacy.start();
        kafka = mock(KafkaTemplate.class);
        when(kafka.send(anyString(), anyString(), any(GenericRecord.class))).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        var props = new CommandHandlerApplication.Props("http://127.0.0.1:" + legacy.getAddress().getPort(),
                "priv.ticketing.create-ticket.command.v1", "priv.ticketing.create-ticket-rejected.event.v1", 10, 100);
        handler = new CreateTicketHandler(kafka, props);
        var parser = new Schema.Parser();
        commandSchema = parser.parse(getClass().getResourceAsStream("/create-ticket-command.avsc"));
    }

    @AfterEach
    void stop() {
        legacy.stop(0);
    }

    private GenericRecord command() {
        var r = new GenericData.Record(commandSchema);
        r.put("title", "VPN down");
        r.put("description", null);
        r.put("priority", new GenericData.EnumSymbol(commandSchema.getField("priority").schema(), "HIGH"));
        r.put("reporter", "voicebot");
        return r;
    }

    @Test
    void createdTicketUsesTheRequestIdAsIdempotencyKeyAndPublishesNothing() {
        status = 201;
        answer = "{\"id\":7}";
        handler.handle("req-1", command());
        assertEquals("req-1", idempotencyKey.get());
        verify(kafka, never()).send(anyString(), anyString(), any(GenericRecord.class));
    }

    @Test
    void replayedCommandIsAccepted() {
        status = 200;
        answer = "{\"id\":7}";
        assertDoesNotThrow(() -> handler.handle("req-1", command()));
        verify(kafka, never()).send(anyString(), anyString(), any(GenericRecord.class));
    }

    @Test
    void refusedCommandIsPublishedAsRejectedWithTheReason() {
        status = 400;
        answer = "{\"error\":\"title must not be blank\"}";
        handler.handle("req-2", command());
        var captor = ArgumentCaptor.forClass(GenericRecord.class);
        verify(kafka).send(eq("priv.ticketing.create-ticket-rejected.event.v1"), eq("req-2"), captor.capture());
        assertEquals("title must not be blank", captor.getValue().get("reason"));
        assertEquals(400, captor.getValue().get("httpStatus"));
        assertEquals("req-2", captor.getValue().get("requestId"));
    }

    @Test
    void serverErrorIsRetriedNotRejected() {
        status = 503;
        answer = "{}";
        assertThrows(CreateTicketHandler.TransientFailure.class, () -> handler.handle("req-3", command()));
        verify(kafka, never()).send(anyString(), anyString(), any(GenericRecord.class));
    }

    @Test
    void unreachableLegacySystemIsRetried() {
        legacy.stop(0);
        assertThrows(CreateTicketHandler.TransientFailure.class, () -> handler.handle("req-4", command()));
    }
}
