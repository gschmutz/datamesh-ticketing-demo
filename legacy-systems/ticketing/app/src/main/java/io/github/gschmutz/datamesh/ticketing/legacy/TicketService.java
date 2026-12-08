package io.github.gschmutz.datamesh.ticketing.legacy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.NoSuchElementException;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TicketService {

    public static class InvalidTransitionException extends RuntimeException {
        public InvalidTransitionException(String m) { super(m); }
    }

    public static class IdempotencyConflictException extends RuntimeException {
        public IdempotencyConflictException(String m) { super(m); }
    }

    public record CreateResult(Ticket ticket, boolean created) {}

    private final TicketRepository repo;

    public TicketService(TicketRepository repo) {
        this.repo = repo;
    }

    @Transactional
    public CreateResult create(Requests.CreateTicket in, String idempotencyKey) {
        String tag = blankToNull(in.deviceTag());   // the device tag is free text: trimmed, blank means none
        Requests.CreateTicket req = new Requests.CreateTicket(in.title(), in.description(), in.priority(), in.reporter(),
                tag == null ? null : tag.trim());
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return new CreateResult(repo.insert(req), true);
        }
        String hash = hash(req);
        var existing = repo.findKey(idempotencyKey);
        if (existing.isPresent()) return replay(existing.get(), hash);
        Ticket t = repo.insert(req);
        try {
            repo.insertKey(idempotencyKey, hash, t.id());
        } catch (DuplicateKeyException race) {
            throw race; // concurrent request with same key: caller retries and gets the replay
        }
        return new CreateResult(t, true);
    }

    private CreateResult replay(TicketRepository.KeyRecord k, String hash) {
        if (!k.requestHash().equals(hash)) {
            throw new IdempotencyConflictException("Idempotency-Key was already used with a different request body");
        }
        return new CreateResult(repo.find(k.ticketId()).orElseThrow(), false);
    }

    private static final java.util.regex.Pattern USERNAME = java.util.regex.Pattern.compile("[a-z0-9._-]{1,100}");
    public static final int MAX_SEARCH_RESULTS = 20;

    /** The username in its stored form: trimmed and lower case. Throws IllegalArgumentException if it is not a valid username. */
    public static String username(String name) {
        String n = name == null ? "" : name.trim().toLowerCase();
        if (!USERNAME.matcher(n).matches()) {
            throw new IllegalArgumentException("'" + (name == null ? "" : name.trim())
                    + "' is not a valid username: use 1-100 letters, digits, '.', '_' or '-'");
        }
        return n;
    }

    @Transactional
    public Person addPerson(Requests.CreatePerson r) {
        String n = username(r.username());
        if (blankToNull(r.firstName()) != null || blankToNull(r.lastName()) != null || blankToNull(r.email()) != null
                || blankToNull(r.phone()) != null) {
            throw new IllegalArgumentException("Names, email and phone are not entered here: they come from the employee "
                    + "data product. Add the person by username only.");
        }
        if (repo.findPerson(n).isPresent()) {
            throw new DuplicateKeyException("Person '" + n + "' already exists (usernames are not case sensitive)");
        }
        return repo.insertPerson(n, new Requests.CreatePerson(n, null, null, null, null));
    }

    @Transactional(readOnly = true)
    public List<Person> searchPersons(String q) {
        return repo.searchPersons(q == null ? "" : q.trim(), MAX_SEARCH_RESULTS);
    }

    /** True if somebody with this username exists (the user interface only accepts existing people). */
    @Transactional(readOnly = true)
    public boolean personExists(String name) {
        try {
            return repo.findPerson(username(name)).isPresent();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static void limit(String field, String value, int max) {
        if (value != null && value.length() > max) {
            throw new IllegalArgumentException(field + " must not be longer than " + max + " characters");
        }
    }

    @Transactional(readOnly = true)
    public Ticket get(long id) {
        return repo.find(id).orElseThrow(() -> new NoSuchElementException("Ticket " + id + " not found"));
    }

    @Transactional(readOnly = true)
    public List<Ticket> list(String reporter, Status status, String assignee) {
        return repo.list(blankToNull(reporter), status, blankToNull(assignee));
    }

    @Transactional
    public Ticket update(long id, Requests.UpdateTicket req) {
        Ticket t = repo.findForUpdate(id).orElseThrow(() -> new NoSuchElementException("Ticket " + id + " not found"));
        Status status = t.status();
        if (req.status() != null && req.status() != t.status()) {
            if (!t.status().allowedNext().contains(req.status())) {
                throw new InvalidTransitionException("Cannot move ticket from " + t.status() + " to " + req.status()
                        + "; allowed: " + t.status().allowedNext());
            }
            status = req.status();
        }
        String assignee = req.assignee() == null ? t.assignee() : blankToNull(req.assignee());
        Priority priority = req.priority() == null ? t.priority() : req.priority();
        repo.update(id, status, assignee, priority);
        return get(id);
    }

    @Transactional
    public Comment addComment(long ticketId, Requests.AddComment c) {
        repo.findForUpdate(ticketId).orElseThrow(() -> new NoSuchElementException("Ticket " + ticketId + " not found"));
        return repo.insertComment(ticketId, c);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String hash(Requests.CreateTicket r) {
        try {
            String canon = String.join("\u0000", r.title(), String.valueOf(r.description()),
                    r.priority().name(), r.reporter(), String.valueOf(r.deviceTag()));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canon.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
