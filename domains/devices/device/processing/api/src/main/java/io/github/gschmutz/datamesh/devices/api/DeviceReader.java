package io.github.gschmutz.datamesh.devices.api;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reads the read model. Print jobs are always read with the scope the Access Policy allows; it is applied in the query. */
@Component
public class DeviceReader {

    public record DeviceFilter(String status, String building, Integer floor, Boolean hasError) {
        static final DeviceFilter NONE = new DeviceFilter(null, null, null, null);
    }

    /** subjectOnly: restrict to the jobs of this person (null: no restriction); none: the caller sees no jobs at all. */
    public record JobFilter(String printer, String username, String outcome, OffsetDateTime since, String subjectOnly, boolean none) {}

    private static final String DEVICE_SELECT = """
            SELECT tag, type, model, building, floor, room, firmware_version, status, last_error, toner_percent,
                   last_seen_at, updated_at FROM device""";
    private static final String JOB_SELECT = "SELECT job_id, printer, username, pages, outcome, error, printed_at FROM print_job";

    private final JdbcClient jdbc;

    public DeviceReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Model.Device> find(String tag) {
        return jdbc.sql(DEVICE_SELECT + " WHERE upper(tag) = upper(:tag)").param("tag", tag.trim()).query(DeviceReader::device).optional();
    }

    public List<Model.Device> devices(DeviceFilter f, Integer limit, Integer offset) {
        return jdbc.sql(DEVICE_SELECT + " " + """
                 WHERE (CAST(:status AS VARCHAR) IS NULL OR status = :status)
                   AND (CAST(:building AS VARCHAR) IS NULL OR building = :building)
                   AND (CAST(:floor AS SMALLINT) IS NULL OR floor = :floor)
                   AND (CAST(:hasError AS BOOLEAN) IS NULL OR (last_error IS NOT NULL) = :hasError)
                 ORDER BY tag LIMIT :limit OFFSET :offset""")
                .param("status", f.status()).param("building", f.building()).param("floor", f.floor())
                .param("hasError", f.hasError()).param("limit", limit(limit)).param("offset", offset(offset))
                .query(DeviceReader::device).list();
    }

    public List<Model.PrintJob> jobs(JobFilter f, Integer limit, Integer offset) {
        if (f.none()) return List.of();
        return jdbc.sql(JOB_SELECT + " " + """
                 WHERE (CAST(:printer AS VARCHAR) IS NULL OR upper(printer) = upper(:printer))
                   AND (CAST(:username AS VARCHAR) IS NULL OR lower(username) = lower(:username))
                   AND (CAST(:outcome AS VARCHAR) IS NULL OR outcome = :outcome)
                   AND (CAST(:since AS TIMESTAMPTZ) IS NULL OR printed_at >= :since)
                   AND (CAST(:subject AS VARCHAR) IS NULL OR lower(username) = :subject)
                 ORDER BY printed_at DESC, job_id DESC LIMIT :limit OFFSET :offset""")
                .param("printer", f.printer()).param("username", f.username()).param("outcome", f.outcome())
                .param("since", f.since()).param("subject", f.subjectOnly())
                .param("limit", limit(limit)).param("offset", offset(offset))
                .query(DeviceReader::job).list();
    }

    private static int limit(Integer l) { return l == null ? 50 : Math.max(1, Math.min(l, 200)); }

    private static int offset(Integer o) { return o == null ? 0 : Math.max(0, o); }

    private static Model.Device device(ResultSet rs, int i) throws SQLException {
        return new Model.Device(rs.getString("tag"), rs.getString("type"), rs.getString("model"), rs.getString("building"),
                (Integer) rs.getObject("floor"), rs.getString("room"), rs.getString("firmware_version"), rs.getString("status"),
                rs.getString("last_error"), (Integer) rs.getObject("toner_percent"), iso(rs, "last_seen_at"), iso(rs, "updated_at"));
    }

    private static Model.PrintJob job(ResultSet rs, int i) throws SQLException {
        return new Model.PrintJob(rs.getLong("job_id"), rs.getString("printer"), rs.getString("username"), rs.getInt("pages"),
                rs.getString("outcome"), rs.getString("error"), iso(rs, "printed_at"));
    }

    private static String iso(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant().toString();
    }
}
