package io.github.gschmutz.datamesh.ticketing.legacy;

import java.time.OffsetDateTime;

public record Comment(long id, long ticketId, String author, String text, OffsetDateTime createdAt) {
}
