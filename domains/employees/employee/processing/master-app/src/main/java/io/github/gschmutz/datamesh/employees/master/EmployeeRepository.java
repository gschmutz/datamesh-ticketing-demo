package io.github.gschmutz.datamesh.employees.master;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The tables of the schema hr. */
@Repository
public class EmployeeRepository {

    private static final String SELECT = """
            SELECT id, username, first_name, last_name, email, department, job_title, location, active, updated_at
            FROM employee""";

    private final JdbcClient jdbc;

    public EmployeeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Employee> find(String username) {
        return jdbc.sql(SELECT + " WHERE lower(username) = :u").param("u", username).query(this::row).optional();
    }

    public List<Employee> all() {
        return jdbc.sql(SELECT + " ORDER BY username").query(this::row).list();
    }

    /** Creates the employee, or replaces everything of the existing one except id and username. Returns the stored employee. */
    public Employee save(String username, Employee e) {
        Instant now = Instant.now();
        UUID id = jdbc.sql("""
                INSERT INTO employee(id, username, first_name, last_name, email, department, job_title, location, active, updated_at)
                VALUES (:id, :u, :f, :l, :e, :d, :j, :loc, :a, :now)
                ON CONFLICT (lower(username)) DO UPDATE SET first_name = EXCLUDED.first_name, last_name = EXCLUDED.last_name,
                    email = EXCLUDED.email, department = EXCLUDED.department, job_title = EXCLUDED.job_title,
                    location = EXCLUDED.location, active = EXCLUDED.active, updated_at = EXCLUDED.updated_at
                RETURNING id""")
                .param("id", UUID.randomUUID()).param("u", username).param("f", e.firstName()).param("l", e.lastName())
                .param("e", e.email()).param("d", e.department()).param("j", e.jobTitle()).param("loc", e.location())
                .param("a", e.active()).param("now", OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC))
                .query(UUID.class).single();
        jdbc.sql("DELETE FROM employee_phone WHERE employee_id = :id").param("id", id).update();
        jdbc.sql("DELETE FROM employee_address WHERE employee_id = :id").param("id", id).update();
        for (int i = 0; i < e.phones().size(); i++) {
            var p = e.phones().get(i);
            jdbc.sql("INSERT INTO employee_phone(employee_id, pos, number, type) VALUES (:id, :pos, :n, :t)")
                    .param("id", id).param("pos", i).param("n", p.number()).param("t", p.type()).update();
        }
        for (int i = 0; i < e.addresses().size(); i++) {
            var a = e.addresses().get(i);
            jdbc.sql("""
                    INSERT INTO employee_address(employee_id, pos, street, zip_code, city, country, type)
                    VALUES (:id, :pos, :s, :z, :c, :co, :t)""")
                    .param("id", id).param("pos", i).param("s", a.street()).param("z", a.zipCode()).param("c", a.city())
                    .param("co", a.country()).param("t", a.type()).update();
        }
        return find(username).orElseThrow();
    }

    private Employee row(ResultSet rs, int i) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        var phones = jdbc.sql("SELECT number, type FROM employee_phone WHERE employee_id = :id ORDER BY pos").param("id", id)
                .query((r, n) -> new Employee.Phone(r.getString("number"), r.getString("type"))).list();
        var addresses = jdbc.sql("SELECT street, zip_code, city, country, type FROM employee_address WHERE employee_id = :id ORDER BY pos")
                .param("id", id).query((r, n) -> new Employee.Address(r.getString("street"), r.getString("zip_code"),
                        r.getString("city"), r.getString("country"), r.getString("type"))).list();
        return new Employee(id.toString(), rs.getString("username"), rs.getString("first_name"), rs.getString("last_name"),
                rs.getString("email"), rs.getString("department"), rs.getString("job_title"), rs.getString("location"),
                rs.getBoolean("active"), phones, addresses, rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }
}
