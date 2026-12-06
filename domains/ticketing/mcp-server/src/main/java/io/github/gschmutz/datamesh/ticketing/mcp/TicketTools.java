package io.github.gschmutz.datamesh.ticketing.mcp;

import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Tools over the ticketing system. Reads go through the ticket-state data product (its REST output port), tickets are
 * created by command through the ticketing front door, and only update and comment still call the legacy REST API,
 * because no command exists for them yet. No logic of its own, so validation lives in one place.
 */
@Component
public class TicketTools {

    private final RestClient product;
    private final RestClient frontDoor;
    private final RestClient legacy;

    /** Header that names the person a request acts for; forwarded to the product API (ADR 0010). */
    public static final String SUBJECT_HEADER = "X-On-Behalf-Of";
    public static final String SUBJECT_KEY = "subject";

    /** The person the MCP connection acts for, or an empty string. */
    private static String subject(ToolContext toolContext) {
        if (toolContext != null && toolContext.getContext().get(McpToolUtils.TOOL_CONTEXT_MCP_EXCHANGE_KEY) instanceof McpSyncServerExchange exchange
                && exchange.transportContext() != null && exchange.transportContext().get(SUBJECT_KEY) instanceof String s) {
            return s;
        }
        return "";
    }

    private static RestClient.RequestHeadersSpec<?> asSubject(RestClient.RequestHeadersSpec<?> request, String subject) {
        return subject.isEmpty() ? request : request.header(SUBJECT_HEADER, subject);
    }

    public TicketTools(@Qualifier("productClient") RestClient product, @Qualifier("frontDoorClient") RestClient frontDoor,
                       @Qualifier("legacyClient") RestClient legacy) {
        this.product = product;
        this.frontDoor = frontDoor;
        this.legacy = legacy;
    }

    @Tool(description = "Request a new ticket. The ticket is created asynchronously: this returns a requestId immediately, "
            + "and the ticket appears a few seconds later. Find it with listTickets(requestId=...). "
            + "A retry creates a second ticket, so only retry if you got no requestId back.")
    public JsonNode createTicket(
            @ToolParam(description = "Short title, max 200 characters") String title,
            @ToolParam(description = "Longer description", required = false) String description,
            @ToolParam(description = "LOW, MEDIUM, HIGH or CRITICAL") String priority,
            @ToolParam(description = "Name of the person reporting the ticket; ignored when the connection acts for a person, who then is the reporter", required = false) String reporter,
            ToolContext toolContext) {
        String subject = subject(toolContext);
        if (!subject.isEmpty()) reporter = subject;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("description", description);
        body.put("priority", priority);
        body.put("reporter", reporter);
        return frontDoor.post().uri("/create-ticket").body(body).retrieve().body(JsonNode.class);
    }

    @Tool(description = "List tickets, newest first (at most 50). All filters are optional. "
            + "Only the tickets of the person the connection acts for are returned. "
            + "Data comes from the ticket-state data product and trails the ticketing system by a few seconds.")
    public JsonNode listTickets(
            @ToolParam(description = "Only tickets reported by this person", required = false) String reporter,
            @ToolParam(description = "OPEN, IN_PROGRESS, RESOLVED or CLOSED", required = false) String status,
            @ToolParam(description = "Only tickets assigned to this person", required = false) String assignee,
            @ToolParam(description = "The requestId returned by createTicket, to find the ticket it created", required = false) String requestId,
            ToolContext toolContext) {
        return asSubject(product.get().uri(b -> {
            b.path("/api/tickets");
            if (reporter != null && !reporter.isBlank()) b.queryParam("reporter", reporter);
            if (status != null && !status.isBlank()) b.queryParam("status", status);
            if (assignee != null && !assignee.isBlank()) b.queryParam("assignee", assignee);
            if (requestId != null && !requestId.isBlank()) b.queryParam("requestId", requestId);
            return b.build();
        }), subject(toolContext)).retrieve().body(JsonNode.class);
    }

    @Tool(description = "Get one ticket with its comments, from the ticket-state data product. Only tickets of the person the connection acts for are found.")
    public JsonNode getTicket(@ToolParam(description = "Ticket id") long id, ToolContext toolContext) {
        return asSubject(product.get().uri("/api/tickets/{id}", id), subject(toolContext)).retrieve().body(JsonNode.class);
    }

    @Tool(description = "Assign a ticket, change its status or its priority (goes to the ticketing system directly; reads may take a few seconds to show it). Allowed status moves: OPEN->IN_PROGRESS, IN_PROGRESS->RESOLVED, RESOLVED->CLOSED, RESOLVED->OPEN (reopen).")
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

    @Tool(description = "Add a comment to a ticket (goes to the ticketing system directly; reads may take a few seconds to show it).")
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
