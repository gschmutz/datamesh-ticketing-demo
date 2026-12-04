package io.github.gschmutz.datamesh.ticketing.legacy;

import java.util.Set;

public enum Status {
    OPEN, IN_PROGRESS, RESOLVED, CLOSED;

    /** Lifecycle: OPEN -> IN_PROGRESS -> RESOLVED -> CLOSED; RESOLVED may reopen to OPEN. */
    public Set<Status> allowedNext() {
        return switch (this) {
            case OPEN -> Set.of(IN_PROGRESS);
            case IN_PROGRESS -> Set.of(RESOLVED);
            case RESOLVED -> Set.of(CLOSED, OPEN);
            case CLOSED -> Set.of();
        };
    }
}
