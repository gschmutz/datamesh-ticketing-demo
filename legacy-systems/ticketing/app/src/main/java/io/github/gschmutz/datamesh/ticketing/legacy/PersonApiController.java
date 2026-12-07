package io.github.gschmutz.datamesh.ticketing.legacy;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** People of the ticketing system: search (also used by the person picker of the web pages) and add. */
@RestController
@RequestMapping("/api/persons")
public class PersonApiController {

    private final TicketService service;

    public PersonApiController(TicketService service) {
        this.service = service;
    }

    /** At most 20 people whose username, first name, last name or email contains q (case-insensitive). */
    @GetMapping
    public List<Person> search(@RequestParam(required = false) String q) {
        return service.searchPersons(q);
    }

    @PostMapping
    public ResponseEntity<Person> create(@RequestBody Requests.CreatePerson req) {
        Person p = service.addPerson(req);
        return ResponseEntity.created(URI.create("/api/persons?q=" + p.username())).body(p);
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<Map<String, String>> conflict(DuplicateKeyException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
