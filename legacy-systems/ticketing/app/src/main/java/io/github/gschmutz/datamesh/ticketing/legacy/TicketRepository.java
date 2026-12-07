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

    // The legacy tables use numeric codes; the application decodes them. Priority 1 is the most urgent.
    private static final Status[] STATUS_BY_CODE = {Status.OPEN, Status.IN_PROGRESS, Status.RESOLVED, Status.CLOSED};
    private static final Priority[] PRIORITY_BY_CODE = {Priority.CRITICAL, Priority.HIGH, Priority.MEDIUM, Priority.LOW};

    private static int statCd(Status s) {
        return s.ordinal() + 1;
    }

    private static int prioCd(Priority p) {
        return PRIORITY_BY_CODE.length - p.ordinal();
    }

    private static final String TICKET_SELECT = """
            SELECT t.tkt_id, t.tkt_ttl, t.tkt_dsc, t.prio_cd, t.stat_cd, r.usr_nm AS rptr_nm, a.usr_nm AS asgn_nm,
                   t.dvc_tg, t.crt_ts, t.upd_ts
            FROM tkt t JOIN usr r ON r.usr_id = t.rptr_usr_id LEFT JOIN usr a ON a.usr_id = t.asgn_usr_id""";

    private static final RowMapper<Ticket> TICKET = (ResultSet rs, int i) -> mapTicket(rs);
    private static final RowMapper<Comment> COMMENT = (ResultSet rs, int i) -> new Comment(
            rs.getLong("cmt_id"), rs.getLong("tkt_id"), rs.getString("usr_nm"), rs.getString("cmt_txt"),
            rs.getObject("crt_ts", OffsetDateTime.class));

    private static Ticket mapTicket(ResultSet rs) throws SQLException {
        return new Ticket(rs.getLong("tkt_id"), rs.getString("tkt_ttl"), rs.getString("tkt_dsc"),
                PRIORITY_BY_CODE[rs.getInt("prio_cd") - 1], STATUS_BY_CODE[rs.getInt("stat_cd") - 1],
                rs.getString("rptr_nm"), rs.getString("asgn_nm"), rs.getString("dvc_tg"),
                rs.getObject("crt_ts", OffsetDateTime.class), rs.getObject("upd_ts", OffsetDateTime.class),
                List.of());
    }

    private static final RowMapper<Person> PERSON = (ResultSet rs, int i) -> new Person(rs.getLong("usr_id"),
            rs.getString("usr_nm"), rs.getString("usr_fnm"), rs.getString("usr_lnm"), rs.getString("usr_eml"),
            rs.getString("usr_tel"));
    private static final String PERSON_SELECT = "SELECT usr_id, usr_nm, usr_fnm, usr_lnm, usr_eml, usr_tel FROM usr";

    /** Id of the user with this (normalized) username; the user is created on first use. */
    private long userId(String name) {
        String n = TicketService.username(name);
        return jdbc.sql("SELECT usr_id FROM usr WHERE lower(usr_nm) = :n").param("n", n).query(Long.class).optional()
                .orElseGet(() -> jdbc.sql("INSERT INTO usr(usr_nm) VALUES (:n) ON CONFLICT DO NOTHING RETURNING usr_id")
                        .param("n", n).query(Long.class).optional()
                        .orElseGet(() -> jdbc.sql("SELECT usr_id FROM usr WHERE lower(usr_nm) = :n").param("n", n)
                                .query(Long.class).single()));
    }

    public Optional<Person> findPerson(String normalizedUsername) {
        return jdbc.sql(PERSON_SELECT + " WHERE lower(usr_nm) = :n").param("n", normalizedUsername).query(PERSON).optional();
    }

    /** Case-insensitive substring match over username, first name, last name and email; an empty query matches everybody. */
    public List<Person> searchPersons(String q, int limit) {
        String like = "%" + q.toLowerCase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        return jdbc.sql(PERSON_SELECT + " " + """
                 WHERE lower(usr_nm) LIKE :p ESCAPE '!' OR lower(coalesce(usr_fnm, '')) LIKE :p ESCAPE '!'
                    OR lower(coalesce(usr_lnm, '')) LIKE :p ESCAPE '!' OR lower(coalesce(usr_eml, '')) LIKE :p ESCAPE '!'
                 ORDER BY usr_nm LIMIT :limit""").param("p", like).param("limit", limit).query(PERSON).list();
    }

    public Person insertPerson(String username, Requests.CreatePerson p) {
        return jdbc.sql("""
                INSERT INTO usr(usr_nm, usr_fnm, usr_lnm, usr_eml, usr_tel) VALUES (:n, :f, :l, :e, :t)
                RETURNING usr_id, usr_nm, usr_fnm, usr_lnm, usr_eml, usr_tel""")
                .param("n", username).param("f", p.firstName()).param("l", p.lastName())
                .param("e", p.email()).param("t", p.phone()).query(PERSON).single();
    }

    public Ticket insert(Requests.CreateTicket r) {
        OffsetDateTime now = OffsetDateTime.now();
        long id = jdbc.sql("""
                INSERT INTO tkt(tkt_ttl, tkt_dsc, prio_cd, stat_cd, rptr_usr_id, dvc_tg, crt_ts, upd_ts)
                VALUES (:title, :description, :prio, 1, :reporter, :device, :now, :now) RETURNING tkt_id""")
                .param("title", r.title()).param("description", r.description())
                .param("prio", prioCd(r.priority())).param("reporter", userId(r.reporter())).param("device", r.deviceTag()).param("now", now)
                .query(Long.class).single();
        return jdbc.sql(TICKET_SELECT + " WHERE t.tkt_id = :id").param("id", id).query(TICKET).single();
    }

    public Optional<Ticket> find(long id) {
        return jdbc.sql(TICKET_SELECT + " WHERE t.tkt_id = :id").param("id", id).query(TICKET).optional()
                .map(t -> t.withComments(comments(id)));
    }

    /** Locks the ticket row for the duration of the surrounding transaction. */
    public Optional<Ticket> findForUpdate(long id) {
        return jdbc.sql(TICKET_SELECT + " WHERE t.tkt_id = :id FOR UPDATE OF t").param("id", id).query(TICKET).optional();
    }

    public List<Ticket> list(String reporter, Status status, String assignee) {
        return jdbc.sql(TICKET_SELECT + "\n" + """
                 WHERE (CAST(:reporter AS VARCHAR) IS NULL OR r.usr_nm = :reporter)
                   AND (CAST(:status AS SMALLINT) IS NULL OR t.stat_cd = :status)
                   AND (CAST(:assignee AS VARCHAR) IS NULL OR a.usr_nm = :assignee)
                 ORDER BY t.tkt_id DESC""")
                .param("reporter", reporter).param("status", status == null ? null : statCd(status))
                .param("assignee", assignee).query(TICKET).list();
    }

    public void update(long id, Status status, String assignee, Priority priority) {
        jdbc.sql("UPDATE tkt SET stat_cd = :status, asgn_usr_id = :assignee, prio_cd = :prio, upd_ts = :now WHERE tkt_id = :id")
                .param("status", statCd(status)).param("assignee", assignee == null ? null : userId(assignee))
                .param("prio", prioCd(priority)).param("now", OffsetDateTime.now()).param("id", id).update();
    }

    public List<Comment> comments(long ticketId) {
        return jdbc.sql("""
                SELECT c.cmt_id, c.tkt_id, u.usr_nm, c.cmt_txt, c.crt_ts
                FROM tkt_cmt c JOIN usr u ON u.usr_id = c.usr_id WHERE c.tkt_id = :id ORDER BY c.cmt_id""")
                .param("id", ticketId).query(COMMENT).list();
    }

    public Comment insertComment(long ticketId, Requests.AddComment c) {
        long id = jdbc.sql("""
                INSERT INTO tkt_cmt(tkt_id, usr_id, cmt_txt, crt_ts) VALUES (:t, :u, :x, :now) RETURNING cmt_id""")
                .param("t", ticketId).param("u", userId(c.author())).param("x", c.text()).param("now", OffsetDateTime.now())
                .query(Long.class).single();
        return jdbc.sql("""
                SELECT c.cmt_id, c.tkt_id, u.usr_nm, c.cmt_txt, c.crt_ts
                FROM tkt_cmt c JOIN usr u ON u.usr_id = c.usr_id WHERE c.cmt_id = :id""")
                .param("id", id).query(COMMENT).single();
    }

    // ---- idempotency keys ----
    public record KeyRecord(String requestHash, long ticketId) {}

    public Optional<KeyRecord> findKey(String key) {
        return jdbc.sql("SELECT req_hsh, tkt_id FROM tkt_req WHERE req_key = :k").param("k", key)
                .query((rs, i) -> new KeyRecord(rs.getString("req_hsh"), rs.getLong("tkt_id"))).optional();
    }

    public void insertKey(String key, String hash, long ticketId) {
        jdbc.sql("INSERT INTO tkt_req(req_key, req_hsh, tkt_id, crt_ts) VALUES (:k, :h, :t, :now)")
                .param("k", key).param("h", hash).param("t", ticketId).param("now", OffsetDateTime.now()).update();
    }
}
