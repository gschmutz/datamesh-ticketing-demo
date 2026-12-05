package io.github.gschmutz.datamesh.ticketing.api;

import java.time.OffsetDateTime;
import java.util.List;

/** The product's own shape: one denormalized ticket with its comments, as on the Kafka topic. */
public record Ticket(long id, String title, String description, String priority, String status, String reporter,
                     String assignee, String requestId, OffsetDateTime createdAt, OffsetDateTime updatedAt,
                     List<Comment> comments) {

    public record Comment(long id, String author, String text, OffsetDateTime createdAt) {}
}
