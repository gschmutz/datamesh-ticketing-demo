package io.github.gschmutz.datamesh.devices.api;

/** The shapes of the GraphQL schema; timestamps are ISO-8601 strings. */
public final class Model {
    private Model() {}

    public record Device(String tag, String type, String model, String building, Integer floor, String room,
                         String firmwareVersion, String status, String lastError, Integer tonerPercent,
                         String lastSeenAt, String updatedAt) {}

    public record PrintJob(long jobId, String printer, String username, int pages, String outcome, String error, String printedAt) {}
}
