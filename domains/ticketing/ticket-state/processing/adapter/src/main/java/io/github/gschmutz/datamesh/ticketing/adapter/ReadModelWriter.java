package io.github.gschmutz.datamesh.ticketing.adapter;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fills the PostgreSQL read model (third normal form) from the ticket-state topic.
 * One transaction per record; every statement is idempotent so duplicates and replays are harmless.
 */
@Component
public class ReadModelWriter {

    private static final Logger log = LoggerFactory.getLogger(ReadModelWriter.class);
    private final JdbcClient jdbc;

    public ReadModelWriter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = "${adapter.state-topic}")
    @Transactional
    public void on(ConsumerRecord<String, GenericRecord> record) {
        GenericRecord s = record.value();
        if (s == null) return;
        long ticketId = (Long) s.get("id");

        long reporterId = person(str(s.get("reporter")), (GenericRecord) s.get("reporterDetails"));
        Long assigneeId = s.get("assignee") == null ? null
                : person(str(s.get("assignee")), (GenericRecord) s.get("assigneeDetails"));

        // never let an older replayed state overwrite a newer one
        jdbc.sql("""
                INSERT INTO ticket(id, title, description, priority_code, status_code, reporter_id, assignee_id, device_tag, request_id, created_at, updated_at)
                VALUES (:id, :title, :description, :priority, :status, :reporter, :assignee, :deviceTag, :requestId, :createdAt, :updatedAt)
                ON CONFLICT (id) DO UPDATE SET title = EXCLUDED.title, description = EXCLUDED.description,
                  priority_code = EXCLUDED.priority_code, status_code = EXCLUDED.status_code,
                  reporter_id = EXCLUDED.reporter_id, assignee_id = EXCLUDED.assignee_id,
                  device_tag = EXCLUDED.device_tag,
                  request_id = COALESCE(EXCLUDED.request_id, ticket.request_id),
                  updated_at = EXCLUDED.updated_at
                WHERE ticket.updated_at <= EXCLUDED.updated_at""")
                .param("id", ticketId).param("title", str(s.get("title"))).param("description", str(s.get("description")))
                .param("priority", str(s.get("priority"))).param("status", str(s.get("status")))
                .param("reporter", reporterId).param("assignee", assigneeId).param("deviceTag", str(s.get("deviceTag"))).param("requestId", str(s.get("requestId")))
                .param("createdAt", ts(s.get("createdAt"))).param("updatedAt", ts(s.get("updatedAt"))).update();

        @SuppressWarnings("unchecked")
        Collection<GenericRecord> comments = (Collection<GenericRecord>) s.get("comments");
        List<Long> commentIds = new ArrayList<>();
        for (GenericRecord c : comments) {
            long cid = (Long) c.get("id");
            commentIds.add(cid);
            jdbc.sql("""
                    INSERT INTO comment(id, ticket_id, author_id, text, created_at)
                    VALUES (:id, :ticket, :author, :text, :createdAt)
                    ON CONFLICT (id) DO NOTHING""")
                    .param("id", cid).param("ticket", ticketId).param("author", person(str(c.get("author")), (GenericRecord) c.get("authorDetails")))
                    .param("text", str(c.get("text"))).param("createdAt", ts(c.get("createdAt"))).update();
        }
        // keep the comment set identical to the state record
        jdbc.sql("DELETE FROM comment WHERE ticket_id = :t AND id <> ALL(CAST(:ids AS BIGINT[]))")
                .param("t", ticketId).param("ids", commentIds.toArray(new Long[0])).update();
        log.debug("Read model updated for ticket {}", ticketId);
    }

    /** Stores the person by user name together with its personal data (null when the record carries none). */
    private long person(String username, GenericRecord details) {
        return jdbc.sql("""
                INSERT INTO person(username, first_name, last_name, email, phone) VALUES (:u, :f, :l, :e, :p)
                ON CONFLICT (username) DO UPDATE SET first_name = EXCLUDED.first_name, last_name = EXCLUDED.last_name,
                  email = EXCLUDED.email, phone = EXCLUDED.phone RETURNING id""")
                .param("u", username)
                .param("f", details == null ? null : str(details.get("firstName")))
                .param("l", details == null ? null : str(details.get("lastName")))
                .param("e", details == null ? null : str(details.get("email")))
                .param("p", details == null ? null : str(details.get("phone"))).query(Long.class).single();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static OffsetDateTime ts(Object millis) {
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli((Long) millis), ZoneOffset.UTC);
    }
}
