package io.github.gschmutz.datamesh.ticketing.advisor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** The advisor's knowledge, kept in memory and rebuilt from the topics at every start. */
public class State implements Knowledge {

    private final Map<String, Model.Device> devices = new ConcurrentHashMap<>();
    private final Map<String, List<Model.Job>> jobs = new ConcurrentHashMap<>();
    private final Map<Long, Model.Ticket> tickets = new ConcurrentHashMap<>();

    static String key(String s) { return s.toUpperCase(Locale.ROOT); }

    public void put(Model.Device d) { devices.put(key(d.tag()), d); }

    public void put(Model.Job j) {
        jobs.compute(j.username().toLowerCase(Locale.ROOT), (u, l) -> {
            List<Model.Job> n = l == null ? new ArrayList<>() : new ArrayList<>(l);
            n.removeIf(o -> o.jobId() == j.jobId());   // delivery is at least once: a job seen again replaces itself
            n.add(j);
            n.sort(Comparator.comparingLong(Model.Job::printedAt).reversed());
            return n.size() > 200 ? new ArrayList<>(n.subList(0, 200)) : n;
        });
    }

    public void put(Model.Ticket t) { tickets.put(t.id(), t); }

    public Collection<Model.Ticket> tickets() { return tickets.values(); }

    @Override public Optional<Model.Device> device(String tag) { return Optional.ofNullable(devices.get(key(tag.trim()))); }

    @Override public List<Model.Device> devices() { return List.copyOf(devices.values()); }

    @Override public List<Model.Job> jobsOf(String username) {
        return jobs.getOrDefault(username.toLowerCase(Locale.ROOT), List.of());
    }

    @Override public long otherTicketsFor(String tag, long exceptId, long since) {
        return tickets.values().stream().filter(t -> t.id() != exceptId && t.createdAt() >= since
                && t.deviceTag() != null && t.deviceTag().trim().equalsIgnoreCase(tag)).count();
    }
}
