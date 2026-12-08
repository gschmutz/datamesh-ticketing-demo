package io.github.gschmutz.datamesh.employees.api;

import java.util.List;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

/** Output port employee-graphql, defined by employee.graphqls. */
@Controller
public class EmployeeGraphQlController {

    /** The GraphQL input type. */
    public record EmployeeFilter(String department, String location, Boolean active) {}

    private final EmployeeReader reader;
    private final AccessPolicy policy;

    public EmployeeGraphQlController(EmployeeReader reader, AccessPolicy policy) {
        this.reader = reader;
        this.policy = policy;
    }

    @QueryMapping
    public Model.Employee employee(@Argument String username) {
        var d = policy.decision();
        return reader.find(username).map(e -> mask(e, d)).orElse(null);
    }

    @QueryMapping
    public List<Model.Employee> employees(@Argument EmployeeFilter filter, @Argument Integer limit, @Argument Integer offset) {
        var d = policy.decision();
        var f = filter == null ? EmployeeReader.Filter.NONE
                : new EmployeeReader.Filter(filter.department(), filter.location(), filter.active());
        return reader.employees(f, limit, offset).stream().map(e -> mask(e, d)).toList();
    }

    /** Personal data as far as the Access Policy allows; work data is never masked. */
    static Model.Employee mask(Model.Employee e, AccessPolicy.Decision d) {
        if (d.unmaskedFor(e.username())) return e;
        return new Model.Employee(e.id(), e.username(), hint(e.firstName()), hint(e.lastName()), email(e.email()), e.department(),
                e.jobTitle(), e.location(), e.active(),
                e.phones().stream().map(p -> new Model.Phone("[REDACTED]", p.type())).toList(),
                e.addresses().stream().map(a -> new Model.Address("[REDACTED]", "[REDACTED]", a.city(), a.country(), a.type())).toList(),
                e.updatedAt());
    }

    /** Frank -> F*** */
    static String hint(String s) { return s == null || s.isEmpty() ? s : s.charAt(0) + "***"; }

    /** frank.meier@example.com -> f***@example.com */
    static String email(String s) {
        if (s == null || s.isEmpty()) return s;
        int at = s.indexOf('@');
        return at <= 0 ? hint(s) : s.charAt(0) + "***" + s.substring(at);
    }
}
