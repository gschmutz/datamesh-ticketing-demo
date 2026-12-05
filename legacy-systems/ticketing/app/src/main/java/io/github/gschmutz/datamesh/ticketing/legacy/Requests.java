package io.github.gschmutz.datamesh.ticketing.legacy;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class Requests {
    private Requests() {}

    public record CreateTicket(@NotBlank @Size(max = 200) String title,
                               String description,
                               @NotNull Priority priority,
                               @NotBlank @Size(max = 100) String reporter) {}

    /** Any field may be null = unchanged. An empty-string assignee clears the assignment. */
    public record UpdateTicket(Status status, String assignee, Priority priority) {}

    public record AddComment(@NotBlank @Size(max = 100) String author, @NotBlank String text) {}
}
