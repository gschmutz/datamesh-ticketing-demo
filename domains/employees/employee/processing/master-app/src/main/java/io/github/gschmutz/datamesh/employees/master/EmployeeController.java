package io.github.gschmutz.datamesh.employees.master;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** REST API of the employee master. Employees are never deleted: a person who left is set to active=false. */
@RestController
@RequestMapping("/api/employees")
public class EmployeeController {

    private final EmployeeService service;

    public EmployeeController(EmployeeService service) {
        this.service = service;
    }

    @GetMapping
    public List<Employee> list() {
        return service.all();
    }

    @GetMapping("/{username}")
    public ResponseEntity<Employee> get(@PathVariable String username) {
        return ResponseEntity.of(service.find(username));
    }

    /** Creates the employee (201) or replaces the existing one (200). */
    @PutMapping("/{username}")
    public ResponseEntity<Employee> put(@PathVariable String username, @RequestBody Employee body) {
        boolean exists = service.find(username).isPresent();
        return ResponseEntity.status(exists ? HttpStatus.OK : HttpStatus.CREATED).body(service.put(username, body));
    }

    /** Publishes every employee to Kafka again, for example after the topic was reset. */
    @PostMapping("/republish")
    public Map<String, Integer> republish() {
        return Map.of("published", service.republish());
    }

    @ExceptionHandler(EmployeeService.InvalidEmployeeException.class)
    ResponseEntity<Map<String, String>> invalid(EmployeeService.InvalidEmployeeException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
