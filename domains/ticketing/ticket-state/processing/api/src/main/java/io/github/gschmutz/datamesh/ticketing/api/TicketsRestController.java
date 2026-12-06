package io.github.gschmutz.datamesh.ticketing.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Output port ticket-state-rest, defined by ticket-state.openapi.yaml. */
@RestController
@RequestMapping("/api/tickets")
public class TicketsRestController {

    private final TicketReader reader;
    private final AccessPolicy policy;
    private final PiiMasking masking;

    public TicketsRestController(TicketReader reader, AccessPolicy policy, PiiMasking masking) {
        this.reader = reader;
        this.policy = policy;
        this.masking = masking;
    }

    @GetMapping
    public List<Ticket> list(@RequestParam(required = false) String status, @RequestParam(required = false) String reporter,
                             @RequestParam(required = false) String assignee, @RequestParam(required = false) String requestId,
                             @RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset) {
        if (status != null && !TicketReader.STATUSES.contains(status)) {
            throw new IllegalArgumentException("status must be one of " + TicketReader.STATUSES.stream().sorted().toList());
        }
        return masking.apply(reader.list(new TicketReader.Filter(status, reporter, assignee, requestId), policy.visibility(), limit, offset));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable long id) {
        return masking.apply(policy.readable(reader.find(id))).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Ticket " + id + " not found")));
    }

    @ExceptionHandler(AccessPolicy.SubjectRefusedException.class)
    ResponseEntity<Map<String, String>> forbidden(AccessPolicy.SubjectRefusedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(AccessPolicy.PolicyUnavailableException.class)
    ResponseEntity<Map<String, String>> policyUnavailable(AccessPolicy.PolicyUnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "The access policy cannot be evaluated, no tickets are returned"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
