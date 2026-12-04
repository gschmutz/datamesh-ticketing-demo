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
    public CreateResult create(Requests.CreateTicket req, String idempotencyKey) {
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
                    r.priority().name(), r.reporter());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canon.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
