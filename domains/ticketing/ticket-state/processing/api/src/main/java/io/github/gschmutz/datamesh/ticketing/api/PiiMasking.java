package io.github.gschmutz.datamesh.ticketing.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

/**
 * Applies the PII decisions of the Access Policy (policy/pii-masking.rego, ADR 0012) to the personal data in tickets.
 * The policy decides per person and field whether it is shown unmasked, partially masked or redacted; this class only
 * knows what a partial mask looks like. Without a decision nothing is shown (the policy fails closed, see AccessPolicy).
 */
@Component
public class PiiMasking {

    public static final String REDACTED = "[REDACTED]";

    private final AccessPolicy policy;

    public PiiMasking(AccessPolicy policy) {
        this.policy = policy;
    }

    public List<Ticket> apply(List<Ticket> tickets) {
        Map<String, Map<String, String>> decisions = new HashMap<>();   // one question to OPA per person and request
        return tickets.stream().map(t -> mask(t, decisions)).toList();
    }

    public Optional<Ticket> apply(Optional<Ticket> ticket) {
        return ticket.map(t -> mask(t, new HashMap<>()));
    }

    public Ticket apply(Ticket ticket) {
        return ticket == null ? null : mask(ticket, new HashMap<>());
    }

    private Ticket mask(Ticket t, Map<String, Map<String, String>> decisions) {
        return new Ticket(t.id(), t.title(), t.description(), t.priority(), t.status(), t.reporter(), t.assignee(),
                person(t.reporter(), t.reporterDetails(), decisions), person(t.assignee(), t.assigneeDetails(), decisions),
                t.deviceTag(), t.requestId(), t.createdAt(), t.updatedAt(),
                t.comments().stream().map(c -> new Ticket.Comment(c.id(), c.author(),
                        person(c.author(), c.authorDetails(), decisions), c.text(), c.createdAt())).toList());
    }

    private Ticket.PersonDetails person(String username, Ticket.PersonDetails d, Map<String, Map<String, String>> decisions) {
        if (d == null) return null;
        Map<String, String> decision = decisions.computeIfAbsent(username, policy::piiDecision);
        return new Ticket.PersonDetails(field(d.firstName(), decision.get("firstName"), PiiMasking::initial),
                field(d.lastName(), decision.get("lastName"), PiiMasking::initial),
                field(d.email(), decision.get("email"), PiiMasking::email),
                field(d.phone(), decision.get("phone"), PiiMasking::lastDigits));
    }

    private static String field(String value, String decision, java.util.function.UnaryOperator<String> partial) {
        if (value == null) return null;
        return switch (decision == null ? "redacted" : decision) {
            case "unmasked" -> value;
            case "partial" -> partial.apply(value);
            default -> REDACTED;
        };
    }

    /** Frank -> F*** */
    static String initial(String v) {
        return v.isEmpty() ? v : v.substring(0, 1) + "***";
    }

    /** frank.meier@example.com -> f***@example.com */
    static String email(String v) {
        int at = v.indexOf('@');
        return at < 0 ? initial(v) : initial(v.substring(0, at)) + v.substring(at);
    }

    /** +41 79 555 01 11 -> *** 11 */
    static String lastDigits(String v) {
        String digits = v.replaceAll("\\D", "");
        return digits.length() < 2 ? REDACTED : "*** " + digits.substring(digits.length() - 2);
    }
}
