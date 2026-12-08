package io.github.gschmutz.datamesh.ticketing.advisor;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RulesTest {

    static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    State state;
    Rules rules;

    @BeforeEach
    void setUp() {
        state = new State();
        rules = new Rules(state, "device-advisor");
        state.put(new Model.Device("PRT-2F-01", "Ricoh MP C3004", "HQ", 2, "2.05", "2.9.0", "ERROR", "PAPER_JAM", 80));
        state.put(new Model.Device("PRT-2F-02", "Ricoh MP C3004", "HQ", 2, "2.11", "3.1.0", "ONLINE", null, 90));
        state.put(new Model.Device("PRT-1F-01", "HP LaserJet", "HQ", 1, "1.04", "4.1.2", "ONLINE", null, 80));
    }

    private Model.Ticket ticket(long id, String title, String status, String reporter, String tag, List<String> authors) {
        return new Model.Ticket(id, title, null, status, reporter, tag, authors, NOW.minus(Duration.ofHours(1)).toEpochMilli());
    }

    private long nextJob = 1;

    private Model.Job job(String printer, String user, String outcome, String error, Duration ago) {
        return new Model.Job(nextJob++, printer, user, outcome, error, NOW.minus(ago).toEpochMilli());
    }

    @Test
    void aTaggedTicketGetsTheFactsAndALikelyCause() {
        state.put(job("PRT-2F-01", "frank", "FAILED", "PAPER_JAM", Duration.ofHours(2)));
        state.put(ticket(9, "other", "OPEN", "grace", "prt-2f-01", List.of()));
        String c = rules.advise(ticket(1, "Cannot print", "OPEN", "frank", "PRT-2F-01", List.of()), NOW).orElseThrow();
        assertTrue(c.contains("PRT-2F-01 (Ricoh MP C3004), HQ, floor 2, room 2.05"), c);
        assertTrue(c.contains("Status: ERROR, last error PAPER_JAM"), c);
        assertTrue(c.contains("Firmware 2.9.0 is older than 3.1.0"), c);
        assertTrue(c.contains("1 failed") && c.contains("latest error PAPER_JAM"), c);
        assertTrue(c.contains("1 other ticket in the last 7 days"), c);
        assertTrue(c.contains("paper jam") && c.contains("PRT-2F-02") && c.contains("is online"), c);
        assertFalse(c.contains("grace"), "other people are never named");
    }

    @Test
    void anUnknownTagIsReportedAsSuch() {
        String c = rules.advise(ticket(1, "x", "OPEN", "frank", "PRT-9F-99", List.of()), NOW).orElseThrow();
        assertTrue(c.contains("\"PRT-9F-99\" is not known"), c);
    }

    @Test
    void aTicketWithoutTagTakesTheFailedJobOfTheReporter() {
        state.put(job("PRT-1F-01", "frank", "PRINTED", null, Duration.ofHours(1)));
        state.put(job("PRT-2F-01", "FRANK", "FAILED", "PAPER_JAM", Duration.ofHours(5)));
        String c = rules.advise(ticket(1, "My printer does not print", "OPEN", "frank", null, List.of()), NOW).orElseThrow();
        assertTrue(c.contains("No device tag") && c.contains("failed print job of the reporter was on PRT-2F-01"), c);
    }

    @Test
    void withoutATagAndWithoutRecentJobsThereIsNothingToSay() {
        state.put(job("PRT-2F-01", "frank", "FAILED", "PAPER_JAM", Duration.ofDays(5)));
        assertTrue(rules.advise(ticket(1, "Printer broken", "OPEN", "frank", null, List.of()), NOW).isEmpty());
    }

    @Test
    void aTicketThatDoesNotMentionAPrinterIsLeftAlone() {
        state.put(job("PRT-2F-01", "frank", "FAILED", "PAPER_JAM", Duration.ofHours(1)));
        assertTrue(rules.advise(ticket(1, "VPN down", "OPEN", "frank", null, List.of()), NOW).isEmpty());
    }

    @Test
    void closedTicketsAndTicketsAlreadyAdvisedAreLeftAlone() {
        assertTrue(rules.advise(ticket(1, "x", "CLOSED", "frank", "PRT-2F-01", List.of()), NOW).isEmpty());
        assertTrue(rules.advise(ticket(1, "x", "OPEN", "frank", "PRT-2F-01", List.of("alice", "device-advisor")), NOW).isEmpty());
    }

    @Test
    void aHealthyDeviceIsReportedAsSuch() {
        String c = rules.advise(ticket(1, "x", "OPEN", "frank", "PRT-1F-01", List.of()), NOW).orElseThrow();
        assertTrue(c.contains("Status: ONLINE") && c.contains("reports no fault"), c);
        assertFalse(c.contains("Meanwhile"), c);
    }

    @Test
    void lowTonerIsFlagged() {
        state.put(new Model.Device("PRT-1F-01", "HP LaserJet", "HQ", 1, "1.04", "4.1.2", "ONLINE", "TONER_LOW", 8));
        String c = rules.advise(ticket(1, "x", "OPEN", "frank", "PRT-1F-01", List.of()), NOW).orElseThrow();
        assertTrue(c.contains("Toner: 8 percent (low)") && c.contains("nearly empty"), c);
    }

    @Test
    void aPrintJobThatArrivesTwiceIsCountedOnce() {
        var failed = new Model.Job(77, "PRT-2F-01", "frank", "FAILED", "PAPER_JAM", NOW.minus(Duration.ofHours(2)).toEpochMilli());
        state.put(failed);
        state.put(failed);
        String c = rules.advise(ticket(1, "x", "OPEN", "frank", "PRT-2F-01", List.of()), NOW).orElseThrow();
        assertTrue(c.contains("1 failed") && !c.contains("2 failed"), c);
    }

    @Test
    void versionsCompareNumerically() {
        assertTrue(Rules.compareVersions("3.10.0", "3.9.0") > 0);
        assertEquals(0, Rules.compareVersions("1.0", "1.0.0"));
    }
}
