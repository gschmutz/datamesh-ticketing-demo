package io.github.gschmutz.datamesh.ticketing.legacy;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import jakarta.validation.Valid;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tickets")
public class ApiController {

    private final TicketService service;

    public ApiController(TicketService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<Ticket> create(@Valid @RequestBody Requests.CreateTicket req,
                                         @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var result = service.create(req, key);
        if (result.created()) {
            return ResponseEntity.created(URI.create("/api/tickets/" + result.ticket().id())).body(result.ticket());
        }
        return ResponseEntity.ok(result.ticket());
    }

    @GetMapping
    public List<Ticket> list(@RequestParam(required = false) String reporter,
                             @RequestParam(required = false) Status status,
                             @RequestParam(required = false) String assignee) {
        return service.list(reporter, status, assignee);
    }

    @GetMapping("/{id}")
    public Ticket get(@PathVariable long id) {
        return service.get(id);
    }

    @PatchMapping("/{id}")
    public Ticket update(@PathVariable long id, @RequestBody Requests.UpdateTicket req) {
        return service.update(id, req);
    }

    @PostMapping("/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    public Comment addComment(@PathVariable long id, @Valid @RequestBody Requests.AddComment c) {
        return service.addComment(id, c);
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler({TicketService.InvalidTransitionException.class, TicketService.IdempotencyConflictException.class,
            DuplicateKeyException.class})
    ResponseEntity<Map<String, String>> conflict(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalidUsername(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> invalid(MethodArgumentNotValidException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage()).reduce((a, b) -> a + "; " + b).orElse("invalid")));
    }
}
