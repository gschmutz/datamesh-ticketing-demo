package io.github.gschmutz.datamesh.ticketing.advisor;

import java.util.List;

/** What the advisor knows, read from the three data products. */
public final class Model {
    private Model() {}

    /** A ticket as on pub.ticketing.ticket.state.v1; commentAuthors are the authors of its comments. */
    public record Ticket(long id, String title, String description, String status, String reporter, String deviceTag,
                         List<String> commentAuthors, long createdAt) {
        public boolean open() { return status.equals("OPEN") || status.equals("IN_PROGRESS"); }
    }

    /** A device as on pub.devices.device.state.v1. */
    public record Device(String tag, String model, String building, Integer floor, String room, String firmwareVersion,
                         String status, String lastError, Integer tonerPercent) {}

    /** A print job as on pub.devices.print-job.event.v1; a job may arrive more than once, jobId identifies it. */
    public record Job(long jobId, String printer, String username, String outcome, String error, long printedAt) {}
}
