package io.github.gschmutz.datamesh.ticketing.legacy;

import java.time.OffsetDateTime;
import java.util.List;

public record Ticket(long id, String title, String description, Priority priority, Status status,
                     String reporter, String assignee, String deviceTag, OffsetDateTime createdAt, OffsetDateTime updatedAt,
                     List<Comment> comments) {

    public Ticket withComments(List<Comment> c) {
        return new Ticket(id, title, description, priority, status, reporter, assignee, deviceTag, createdAt, updatedAt, c);
    }
}
