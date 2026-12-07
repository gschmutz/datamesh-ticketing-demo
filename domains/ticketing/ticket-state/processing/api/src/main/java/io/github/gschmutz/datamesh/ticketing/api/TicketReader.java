package io.github.gschmutz.datamesh.ticketing.api;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads tickets from the normalized PostgreSQL read model and assembles them into the product's denormalized shape.
 * Read-only: the database role used has no write privileges.
 */
@Component
public class TicketReader {

    public static final Set<String> STATUSES = Set.of("OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED");
    public static final int MAX_LIMIT = 200;

    public record Filter(String status, String reporter, String assignee, String requestId) {
        public static final Filter NONE = new Filter(null, null, null, null);
    }

    private static final String SELECT = """
            SELECT t.id, t.title, t.description, t.priority_code, t.status_code, r.username AS reporter, a.username AS assignee,
                   r.first_name AS r_first, r.last_name AS r_last, r.email AS r_email, r.phone AS r_phone,
                   a.first_name AS a_first, a.last_name AS a_last, a.email AS a_email, a.phone AS a_phone,
                   t.device_tag, t.request_id, t.created_at, t.updated_at
            FROM ticket t JOIN person r ON r.id = t.reporter_id LEFT JOIN person a ON a.id = t.assignee_id""";

    private final JdbcClient jdbc;

    public TicketReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Ticket> find(long id) {
        return withComments(jdbc.sql(SELECT + " WHERE t.id = :id").param("id", id).query(TicketReader::row).list())
                .stream().findFirst();
    }

    /** Newest first, only what the visibility condition (Access Policy) lets through. limit is clamped to 1..MAX_LIMIT, offset to >= 0. */
    public List<Ticket> list(Filter f, Visibility visibility, Integer limit, Integer offset) {
        int lim = limit == null ? 50 : Math.max(1, Math.min(limit, MAX_LIMIT));
        int off = offset == null ? 0 : Math.max(0, offset);
        var statement = jdbc.sql(SELECT + "\n" + """
                WHERE (CAST(:status AS VARCHAR) IS NULL OR t.status_code = :status)
                  AND (CAST(:reporter AS VARCHAR) IS NULL OR r.username = :reporter)
                  AND (CAST(:assignee AS VARCHAR) IS NULL OR a.username = :assignee)
                  AND (CAST(:requestId AS VARCHAR) IS NULL OR t.request_id = :requestId)
                  AND (""" + visibility.sql() + """
                )
                ORDER BY t.id DESC LIMIT :limit OFFSET :offset""")
                .param("status", f.status()).param("reporter", f.reporter()).param("assignee", f.assignee())
                .param("requestId", f.requestId()).param("limit", lim).param("offset", off);
        for (var p : visibility.params().entrySet()) statement = statement.param(p.getKey(), p.getValue());
        return withComments(statement.query(TicketReader::row).list());
    }

    private List<Ticket> withComments(List<Ticket> tickets) {
        if (tickets.isEmpty()) return tickets;
        Long[] ids = tickets.stream().map(Ticket::id).toArray(Long[]::new);
        Map<Long, List<Ticket.Comment>> byTicket = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT c.ticket_id, c.id, p.username, p.first_name, p.last_name, p.email, p.phone, c.text, c.created_at
                FROM comment c JOIN person p ON p.id = c.author_id
                WHERE c.ticket_id = ANY(CAST(:ids AS BIGINT[])) ORDER BY c.id""")
                .param("ids", ids)
                .query((rs, i) -> {
                    byTicket.computeIfAbsent(rs.getLong("ticket_id"), k -> new ArrayList<>())
                            .add(new Ticket.Comment(rs.getLong("id"), rs.getString("username"),
                                    details(rs.getString("first_name"), rs.getString("last_name"), rs.getString("email"), rs.getString("phone")),
                                    rs.getString("text"), utc(rs, "created_at")));
                    return null;
                }).list();
        return tickets.stream().map(t -> new Ticket(t.id(), t.title(), t.description(), t.priority(), t.status(),
                t.reporter(), t.assignee(), t.reporterDetails(), t.assigneeDetails(), t.deviceTag(), t.requestId(), t.createdAt(), t.updatedAt(),
                byTicket.getOrDefault(t.id(), List.of()))).toList();
    }

    private static Ticket row(ResultSet rs, int i) throws SQLException {
        return new Ticket(rs.getLong("id"), rs.getString("title"), rs.getString("description"),
                rs.getString("priority_code"), rs.getString("status_code"), rs.getString("reporter"),
                rs.getString("assignee"),
                details(rs.getString("r_first"), rs.getString("r_last"), rs.getString("r_email"), rs.getString("r_phone")),
                details(rs.getString("a_first"), rs.getString("a_last"), rs.getString("a_email"), rs.getString("a_phone")),
                rs.getString("device_tag"), rs.getString("request_id"), utc(rs, "created_at"), utc(rs, "updated_at"), List.of());
    }

    /** Null when the read model holds no personal data for the person. */
    private static Ticket.PersonDetails details(String first, String last, String email, String phone) {
        return first == null && last == null && email == null && phone == null ? null
                : new Ticket.PersonDetails(first, last, email, phone);
    }

    private static OffsetDateTime utc(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).withOffsetSameInstant(ZoneOffset.UTC);
    }
}
