package io.github.gschmutz.datamesh.ticketing.advisor;

import java.util.List;
import java.util.Optional;

/** The lookups the rules need; implemented on the state read from Kafka, and by a stub in the tests. */
public interface Knowledge {
    Optional<Model.Device> device(String tag);

    /** Printers and other devices that are not the given one, for suggesting an alternative. */
    List<Model.Device> devices();

    /** Print jobs of a person, newest first. */
    List<Model.Job> jobsOf(String username);

    /** Tickets other than the given one that name the device and were created at or after the given time. */
    long otherTicketsFor(String tag, long exceptId, long since);
}
