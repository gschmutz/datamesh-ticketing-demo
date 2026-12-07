package io.github.gschmutz.datamesh.ticketing.advisor;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The advisor's fixed rules. Given an open ticket and what is known about devices and print jobs, it returns the comment to
 * add, or nothing. Every statement in the comment is a fact it used, so a reader can check it; it never names other people.
 */
public class Rules {

    static final Duration RECENT_JOBS = Duration.ofDays(3);
    static final Duration RECENT_TICKETS = Duration.ofDays(7);
    static final int LOW_TONER = 15;
    private static final Pattern PRINTER_WORDS = Pattern.compile("\\b(printer|printers|print|printing|printed|toner|paper jam)\\b", Pattern.CASE_INSENSITIVE);

    private final Knowledge k;
    private final String persona;

    public Rules(Knowledge knowledge, String persona) {
        this.k = knowledge;
        this.persona = persona;
    }

    public Optional<String> advise(Model.Ticket t, Instant now) {
        if (!t.open() || t.commentAuthors().contains(persona)) return Optional.empty();
        boolean tagged = t.deviceTag() != null && !t.deviceTag().isBlank();
        if (tagged) {
            String tag = t.deviceTag().trim();
            return Optional.of(k.device(tag)
                    .map(d -> report(t, d, "Device tag on the ticket: " + d.tag(), now))
                    .orElse("Automatic check: the device tag \"" + tag + "\" is not known in the device inventory. "
                            + "Please check the label on the device, it looks like PRT-3F-02."));
        }
        if (!mentionsPrinter(t)) return Optional.empty();
        return likelyPrinter(t, now).flatMap(p -> k.device(p.printer()).map(d ->
                report(t, d, "No device tag on the ticket. " + (p.outcome().equals("FAILED")
                        ? "The most recent failed print job of the reporter was on " : "The most recent print job of the reporter was on ") + d.tag() + ".", now)));
    }

    static boolean mentionsPrinter(Model.Ticket t) {
        return PRINTER_WORDS.matcher(t.title() + " " + (t.description() == null ? "" : t.description())).find();
    }

    private Optional<Model.Job> likelyPrinter(Model.Ticket t, Instant now) {
        long since = now.minus(RECENT_JOBS).toEpochMilli();
        List<Model.Job> jobs = k.jobsOf(t.reporter()).stream().filter(j -> j.printedAt() >= since).toList();
        return jobs.stream().filter(j -> j.outcome().equals("FAILED")).findFirst().or(() -> jobs.stream().findFirst());
    }

    private String report(Model.Ticket t, Model.Device d, String how, Instant now) {
        StringBuilder b = new StringBuilder("Automatic check of the device. ").append(how).append("\n");
        b.append("- Device: ").append(d.tag()).append(" (").append(d.model() == null ? "unknown model" : d.model()).append("), ")
                .append(place(d)).append("\n");
        b.append("- Status: ").append(d.status()).append(d.lastError() == null ? "" : ", last error " + d.lastError()).append("\n");
        if (d.tonerPercent() != null) {
            b.append("- Toner: ").append(d.tonerPercent()).append(" percent").append(d.tonerPercent() < LOW_TONER ? " (low)" : "").append("\n");
        }
        newerFirmware(d).ifPresent(v -> b.append("- Firmware ").append(d.firmwareVersion()).append(" is older than ").append(v)
                .append(", which another device of the same model runs\n"));

        long since = now.minus(RECENT_JOBS).toEpochMilli();
        List<Model.Job> own = k.jobsOf(t.reporter()).stream()
                .filter(j -> j.printer().equalsIgnoreCase(d.tag()) && j.printedAt() >= since).toList();
        long failed = own.stream().filter(j -> j.outcome().equals("FAILED")).count();
        if (!own.isEmpty()) {
            b.append("- Your print jobs on it in the last 3 days: ").append(own.size()).append(", of which ").append(failed).append(" failed");
            own.stream().filter(j -> j.outcome().equals("FAILED") && j.error() != null).findFirst()
                    .ifPresent(j -> b.append(" (latest error ").append(j.error()).append(")"));
            b.append("\n");
        }
        long others = k.otherTicketsFor(d.tag(), t.id(), now.minus(RECENT_TICKETS).toEpochMilli());
        if (others > 0) b.append("- ").append(others).append(others == 1 ? " other ticket in the last 7 days names" : " other tickets in the last 7 days name").append(" this device\n");

        b.append(verdict(d, failed));
        return b.toString().stripTrailing();
    }

    private String verdict(Model.Device d, long ownFailed) {
        String err = d.lastError() == null ? "" : d.lastError();
        String what = switch (err) {
            case "PAPER_JAM" -> "Likely cause: a paper jam. Open the covers and the paper path and remove the stuck paper.";
            case "TONER_EMPTY" -> "Likely cause: the toner is empty and has to be replaced.";
            case "TONER_LOW" -> "The toner is nearly empty; it still prints but should be replaced soon.";
            case "COVER_OPEN" -> "Likely cause: a cover is open. Close all covers of the device.";
            case "NETWORK_UNREACHABLE" -> "Likely cause: the device cannot be reached over the network. Check its cable and power.";
            default -> null;
        };
        if (what == null) {
            what = switch (d.status()) {
                case "OFFLINE" -> "The device is offline.";
                case "MAINTENANCE" -> "The device is in maintenance.";
                case "ERROR" -> "The device reports an error.";
                default -> ownFailed > 0
                        ? "The device reports no fault now, although your jobs failed earlier. Please try again."
                        : "The device reports no fault. If the problem remains, please add what you see on its display.";
            };
        }
        if (!d.status().equals("ONLINE") || (d.lastError() != null && !d.lastError().equals("TONER_LOW"))) {
            Optional<Model.Device> alt = alternative(d);
            if (alt.isPresent()) what += " Meanwhile " + alt.get().tag() + " (" + place(alt.get()) + ") is online.";
        }
        return what;
    }

    private Optional<Model.Device> alternative(Model.Device d) {
        return k.devices().stream()
                .filter(o -> !o.tag().equalsIgnoreCase(d.tag()) && o.status().equals("ONLINE") && o.lastError() == null)
                .filter(o -> java.util.Objects.equals(o.building(), d.building()))
                .min(Comparator.comparing((Model.Device o) -> !java.util.Objects.equals(o.floor(), d.floor())).thenComparing(Model.Device::tag));
    }

    private Optional<String> newerFirmware(Model.Device d) {
        if (d.model() == null || d.firmwareVersion() == null) return Optional.empty();
        return k.devices().stream().filter(o -> d.model().equals(o.model()) && o.firmwareVersion() != null)
                .map(Model.Device::firmwareVersion).max(Rules::compareVersions)
                .filter(v -> compareVersions(v, d.firmwareVersion()) > 0);
    }

    static int compareVersions(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D", "")); } catch (NumberFormatException e) { return 0; }
    }

    private static String place(Model.Device d) {
        StringBuilder b = new StringBuilder(d.building() == null ? "unknown building" : d.building());
        if (d.floor() != null) b.append(", floor ").append(d.floor());
        if (d.room() != null) b.append(", room ").append(d.room());
        return b.toString().toLowerCase(Locale.ROOT).equals("unknown building") ? "unknown location" : b.toString();
    }
}
