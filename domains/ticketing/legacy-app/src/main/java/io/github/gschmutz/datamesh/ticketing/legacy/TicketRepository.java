package io.github.gschmutz.datamesh.ticketing.legacy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class TicketRepository {

    private final JdbcClient jdbc;

    public TicketRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static final RowMapper<Ticket> TICKET = (ResultSet rs, int i) -> mapTicket(rs);
    private static final RowMapper<Comment> COMMENT = (ResultSet rs, int i) -> new Comment(
            rs.getLong("id"), rs.getLong("ticket_id"), rs.getString("author"), rs.getString("text"),
            rs.getObject("created_at", OffsetDateTime.class));

    private static Ticket mapTicket(ResultSet rs) throws SQLException {
        return new Ticket(rs.getLong("id"), rs.getString("title"), rs.getString("description"),
                Priority.valueOf(rs.getString("priority")), Status.valueOf(rs.getString("status")),
                rs.getString("reporter"), rs.getString("assignee"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class),
                List.of());
    }

    public Ticket insert(Requests.CreateTicket r) {
        OffsetDateTime now = OffsetDateTime.now();
        return jdbc.sql("""
                INSERT INTO ticket(title, description, priority, status, reporter, created_at, updated_at)
                VALUES (:title, :description, :priority, 'OPEN', :reporter, :now, :now) RETURNING *""")
                .param("title", r.title()).param("description", r.description())
                .param("priority", r.priority().name()).param("reporter", r.reporter()).param("now", now)
                .query(TICKET).single();
    }

    public Optional<Ticket> find(long id) {
        return jdbc.sql("SELECT * FROM ticket WHERE id = :id").param("id", id).query(TICKET).optional()
                .map(t -> t.withComments(comments(id)));
    }

    /** Locks the ticket row for the duration of the surrounding transaction. */
    public Optional<Ticket> findForUpdate(long id) {
        return jdbc.sql("SELECT * FROM ticket WHERE id = :id FOR UPDATE").param("id", id).query(TICKET).optional();
    }

    public List<Ticket> list(String reporter, Status status, String assignee) {
        return jdbc.sql("""
                SELECT * FROM ticket
                WHERE (CAST(:reporter AS VARCHAR) IS NULL OR reporter = :reporter)
                  AND (CAST(:status AS VARCHAR) IS NULL OR status = :status)
                  AND (CAST(:assignee AS VARCHAR) IS NULL OR assignee = :assignee)
                ORDER BY id DESC""")
                .param("reporter", reporter).param("status", status == null ? null : status.name())
                .param("assignee", assignee).query(TICKET).list();
    }

    public void update(long id, Status status, String assignee, Priority priority) {
        jdbc.sql("UPDATE ticket SET status = :status, assignee = :assignee, priority = :priority, updated_at = :now WHERE id = :id")
                .param("status", status.name()).param("assignee", assignee).param("priority", priority.name())
                .param("now", OffsetDateTime.now()).param("id", id).update();
    }

    public List<Comment> comments(long ticketId) {
        return jdbc.sql("SELECT * FROM comment WHERE ticket_id = :id ORDER BY id").param("id", ticketId)
                .query(COMMENT).list();
    }

    public Comment insertComment(long ticketId, Requests.AddComment c) {
        return jdbc.sql("""
                INSERT INTO comment(ticket_id, author, text, created_at) VALUES (:t, :a, :x, :now) RETURNING *""")
                .param("t", ticketId).param("a", c.author()).param("x", c.text()).param("now", OffsetDateTime.now())
                .query(COMMENT).single();
    }

    // ---- idempotency keys ----
    public record KeyRecord(String requestHash, long ticketId) {}

    public Optional<KeyRecord> findKey(String key) {
        return jdbc.sql("SELECT request_hash, ticket_id FROM idempotency_key WHERE key = :k").param("k", key)
                .query((rs, i) -> new KeyRecord(rs.getString("request_hash"), rs.getLong("ticket_id"))).optional();
    }

    public void insertKey(String key, String hash, long ticketId) {
        jdbc.sql("INSERT INTO idempotency_key(key, request_hash, ticket_id, created_at) VALUES (:k, :h, :t, :now)")
                .param("k", key).param("h", hash).param("t", ticketId).param("now", OffsetDateTime.now()).update();
    }
}
