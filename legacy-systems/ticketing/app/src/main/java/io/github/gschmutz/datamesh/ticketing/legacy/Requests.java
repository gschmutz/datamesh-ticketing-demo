package io.github.gschmutz.datamesh.ticketing.legacy;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class Requests {
    private Requests() {}

    public record CreateTicket(@NotBlank @Size(max = 200) String title,
                               String description,
                               @NotNull Priority priority,
                               @NotBlank @Size(max = 100) String reporter,
                               /** Optional: the tag of the device the ticket is about, for example PRT-3F-02. */
                               @Size(max = 40) String deviceTag) {}

    /** Username: lower-case letters, digits, . _ - (upper case is accepted and stored in lower case); the rest is optional. */
    public record CreatePerson(String username, String firstName, String lastName, String email, String phone) {}

    /** Any field may be null = unchanged. An empty-string assignee clears the assignment. */
    public record UpdateTicket(Status status, String assignee, Priority priority) {}

    public record AddComment(@NotBlank @Size(max = 100) String author, @NotBlank String text) {}
}
