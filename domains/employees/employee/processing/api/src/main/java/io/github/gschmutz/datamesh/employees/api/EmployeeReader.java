package io.github.gschmutz.datamesh.employees.api;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reads the read model; masking is applied by the controller, not here. */
@Component
public class EmployeeReader {

    public record Filter(String department, String location, Boolean active) {
        static final Filter NONE = new Filter(null, null, null);
    }

    private static final String SELECT = """
            SELECT id, username, first_name, last_name, email, department, job_title, location, active, phones, addresses,
                   updated_at FROM employee""";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcClient jdbc;

    public EmployeeReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Model.Employee> find(String username) {
        return jdbc.sql(SELECT + " WHERE lower(username) = lower(:u)").param("u", username.trim())
                .query(EmployeeReader::row).optional();
    }

    public List<Model.Employee> employees(Filter f, Integer limit, Integer offset) {
        return jdbc.sql(SELECT + " " + """
                 WHERE (CAST(:department AS VARCHAR) IS NULL OR department = :department)
                   AND (CAST(:location AS VARCHAR) IS NULL OR location = :location)
                   AND (CAST(:active AS BOOLEAN) IS NULL OR active = :active)
                 ORDER BY username LIMIT :limit OFFSET :offset""")
                .param("department", f.department()).param("location", f.location()).param("active", f.active())
                .param("limit", limit == null ? 50 : Math.max(1, Math.min(limit, 200)))
                .param("offset", offset == null ? 0 : Math.max(0, offset))
                .query(EmployeeReader::row).list();
    }

    private static Model.Employee row(ResultSet rs, int i) throws SQLException {
        try {
            List<Model.Phone> phones = JSON.readValue(rs.getString("phones"), new TypeReference<>() {});
            List<Model.Address> addresses = JSON.readValue(rs.getString("addresses"), new TypeReference<>() {});
            return new Model.Employee(rs.getString("id"), rs.getString("username"), rs.getString("first_name"),
                    rs.getString("last_name"), rs.getString("email"), rs.getString("department"), rs.getString("job_title"),
                    rs.getString("location"), rs.getBoolean("active"), phones, addresses,
                    rs.getObject("updated_at", OffsetDateTime.class).toInstant().toString());
        } catch (java.io.IOException e) {
            throw new SQLException("unreadable phones or addresses of " + rs.getString("username"), e);
        }
    }
}
