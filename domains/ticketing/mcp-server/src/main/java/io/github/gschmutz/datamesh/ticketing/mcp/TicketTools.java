package io.github.gschmutz.datamesh.ticketing.mcp;

import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Thin wrapper over the legacy ticketing REST API: no logic of its own, so validation lives in one place. */
@Component
public class TicketTools {

    private final RestClient legacy;

    public TicketTools(RestClient legacy) {
        this.legacy = legacy;
    }

    @Tool(description = "Create a new ticket. If you retry a failed call, pass the same idempotencyKey so no duplicate is created.")
    public JsonNode createTicket(
            @ToolParam(description = "Short title, max 200 characters") String title,
            @ToolParam(description = "Longer description", required = false) String description,
            @ToolParam(description = "LOW, MEDIUM, HIGH or CRITICAL") String priority,
            @ToolParam(description = "Name of the person reporting the ticket") String reporter,
            @ToolParam(description = "Optional key that makes retries safe; set it whenever you may retry", required = false) String idempotencyKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("description", description);
        body.put("priority", priority);
        body.put("reporter", reporter);
        var spec = legacy.post().uri("/api/tickets");
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            spec = spec.header("Idempotency-Key", idempotencyKey);
        }
        var req = spec.body(body);
        return req.retrieve().body(JsonNode.class);
    }

    @Tool(description = "List tickets, newest first. All filters are optional.")
    public JsonNode listTickets(
            @ToolParam(description = "Only tickets reported by this person", required = false) String reporter,
            @ToolParam(description = "OPEN, IN_PROGRESS, RESOLVED or CLOSED", required = false) String status,
            @ToolParam(description = "Only tickets assigned to this person", required = false) String assignee) {
        return legacy.get().uri(b -> {
            b.path("/api/tickets");
            if (reporter != null && !reporter.isBlank()) b.queryParam("reporter", reporter);
            if (status != null && !status.isBlank()) b.queryParam("status", status);
            if (assignee != null && !assignee.isBlank()) b.queryParam("assignee", assignee);
            return b.build();
        }).retrieve().body(JsonNode.class);
    }

    @Tool(description = "Get one ticket with its comments.")
    public JsonNode getTicket(@ToolParam(description = "Ticket id") long id) {
        return legacy.get().uri("/api/tickets/{id}", id).retrieve().body(JsonNode.class);
    }

    @Tool(description = "Assign a ticket, change its status or its priority. Allowed status moves: OPEN->IN_PROGRESS, IN_PROGRESS->RESOLVED, RESOLVED->CLOSED, RESOLVED->OPEN (reopen).")
    public JsonNode updateTicket(
            @ToolParam(description = "Ticket id") long id,
            @ToolParam(description = "New status", required = false) String status,
            @ToolParam(description = "New assignee; empty string clears it", required = false) String assignee,
            @ToolParam(description = "New priority", required = false) String priority) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", blankToNull(status));
        body.put("assignee", assignee);
        body.put("priority", blankToNull(priority));
        return legacy.patch().uri("/api/tickets/{id}", id).body(body).retrieve().body(JsonNode.class);
    }

    @Tool(description = "Add a comment to a ticket.")
    public JsonNode addComment(
            @ToolParam(description = "Ticket id") long id,
            @ToolParam(description = "Name of the comment author") String author,
            @ToolParam(description = "Comment text") String text) {
        return legacy.post().uri("/api/tickets/{id}/comments", id).body(Map.of("author", author, "text", text))
                .retrieve().body(JsonNode.class);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
