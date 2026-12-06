package io.github.gschmutz.datamesh.ticketing.api;

import java.util.List;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

/** Output port ticket-state-graphql, defined by ticket-state.graphqls. */
@Controller
public class TicketsGraphQlController {

    /** The GraphQL input type TicketFilter. */
    public record TicketFilter(String status, String reporter, String assignee, String requestId) {}

    private final TicketReader reader;
    private final AccessPolicy policy;
    private final PiiMasking masking;

    public TicketsGraphQlController(TicketReader reader, AccessPolicy policy, PiiMasking masking) {
        this.reader = reader;
        this.policy = policy;
        this.masking = masking;
    }

    @QueryMapping
    public Ticket ticket(@Argument long id) {
        return masking.apply(policy.readable(reader.find(id))).orElse(null);
    }

    @QueryMapping
    public List<Ticket> tickets(@Argument TicketFilter filter, @Argument Integer limit, @Argument Integer offset) {
        var f = filter == null ? TicketReader.Filter.NONE
                : new TicketReader.Filter(filter.status(), filter.reporter(), filter.assignee(), filter.requestId());
        return masking.apply(reader.list(f, policy.visibility(), limit, offset));
    }
}
