package io.github.gschmutz.datamesh.employees.master;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creating and changing employees; every change goes to the outbox in the same transaction. */
@Service
public class EmployeeService {

    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._-]{1,49}");

    public static class InvalidEmployeeException extends RuntimeException {
        public InvalidEmployeeException(String message) { super(message); }
    }

    private final EmployeeRepository repo;
    private final Outbox outbox;

    public EmployeeService(EmployeeRepository repo, Outbox outbox) {
        this.repo = repo;
        this.outbox = outbox;
    }

    public static String username(String name) {
        String n = name == null ? "" : name.trim().toLowerCase();
        if (!USERNAME.matcher(n).matches()) {
            throw new InvalidEmployeeException("The username must be 2 to 50 characters: letters, digits, '.', '_' or '-'");
        }
        return n;
    }

    public Optional<Employee> find(String username) {
        return repo.find(username(username));
    }

    public List<Employee> all() {
        return repo.all();
    }

    /** Creates the employee or replaces the existing one with this username (the username itself never changes). */
    @Transactional
    public Employee put(String name, Employee e) {
        String username = username(name);
        if (blank(e.firstName()) || blank(e.lastName())) throw new InvalidEmployeeException("firstName and lastName are required");
        for (var p : e.phones()) if (blank(p.number())) throw new InvalidEmployeeException("a phone needs a number");
        for (var a : e.addresses()) if (blank(a.city())) throw new InvalidEmployeeException("an address needs a city");
        Employee saved = repo.save(username, e);
        outbox.publish(saved);
        return saved;
    }

    /** Publishes the state of every employee again (idempotent: the topic is compacted); returns how many. */
    @Transactional
    public int republish() {
        var all = repo.all();
        all.forEach(outbox::publish);
        return all.size();
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
}
