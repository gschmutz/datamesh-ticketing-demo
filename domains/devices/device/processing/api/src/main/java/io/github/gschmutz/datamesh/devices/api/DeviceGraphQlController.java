package io.github.gschmutz.datamesh.devices.api;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.stereotype.Controller;

/** Output port device-graphql, defined by device.graphqls. */
@Controller
public class DeviceGraphQlController {

    /** The GraphQL input types. */
    public record DeviceFilter(String status, String building, Integer floor, Boolean hasError) {}
    public record PrintJobFilter(String printer, String username, String outcome, String since) {}

    private final DeviceReader reader;
    private final AccessPolicy policy;

    public DeviceGraphQlController(DeviceReader reader, AccessPolicy policy) {
        this.reader = reader;
        this.policy = policy;
    }

    @QueryMapping
    public Model.Device device(@Argument String tag) {
        return reader.find(tag).orElse(null);
    }

    @QueryMapping
    public List<Model.Device> devices(@Argument DeviceFilter filter, @Argument Integer limit, @Argument Integer offset) {
        var f = filter == null ? DeviceReader.DeviceFilter.NONE
                : new DeviceReader.DeviceFilter(filter.status(), filter.building(), filter.floor(), filter.hasError());
        return reader.devices(f, limit, offset);
    }

    @QueryMapping
    public List<Model.PrintJob> printJobs(@Argument PrintJobFilter filter, @Argument Integer limit, @Argument Integer offset) {
        var f = filter == null ? new PrintJobFilter(null, null, null, null) : filter;
        return jobs(f.printer(), f.username(), f.outcome(), f.since(), limit, offset);
    }

    @SchemaMapping(typeName = "Device", field = "printJobs")
    public List<Model.PrintJob> deviceJobs(Model.Device device, @Argument String outcome, @Argument Integer limit) {
        return jobs(device.tag(), null, outcome, null, limit, 0);
    }

    @SchemaMapping(typeName = "PrintJob", field = "device")
    public Model.Device jobDevice(Model.PrintJob job) {
        return reader.find(job.printer()).orElse(null);
    }

    /** Print jobs as far as the Access Policy allows, with the username shown as it decides. */
    private List<Model.PrintJob> jobs(String printer, String username, String outcome, String since, Integer limit, Integer offset) {
        var decision = policy.decision();
        if (username != null && decision.scope().equals("all") && !decision.unmasked()) {
            throw new AccessPolicy.ForbiddenException("Filtering print jobs by username needs the role devices-read-pii: the usernames are masked for this caller");
        }
        var filter = new DeviceReader.JobFilter(printer, username, outcome, time(since),
                decision.scope().equals("subject") ? decision.subject() : null, decision.scope().equals("none"));
        return reader.jobs(filter, limit, offset).stream().map(j -> mask(j, decision)).toList();
    }

    private static Model.PrintJob mask(Model.PrintJob j, AccessPolicy.Decision d) {
        if (d.unmasked()) return j;
        String u = j.username();
        String masked = u.length() <= 2 ? u.substring(0, 1) + "***" : u.charAt(0) + "***" + u.charAt(u.length() - 1);
        return new Model.PrintJob(j.jobId(), j.printer(), masked, j.pages(), j.outcome(), j.error(), j.printedAt());
    }

    private static OffsetDateTime time(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return OffsetDateTime.parse(s);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("since must be an ISO-8601 time, for example 2026-12-01T10:00:00Z");
        }
    }
}
