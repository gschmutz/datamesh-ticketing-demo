# Access Policy of the REST and GraphQL output ports of ticket-state (ADR 0010).
#
# Input:  {"client_id": "...", "roles": ["..."], "subject": "frank" | "", "ticket": {"reporter": "...", "assignee": "..." | null}}
#         "ticket" is left out when the policy is evaluated partially (list queries): the answer is then a condition on it.
# Rules:  allow    - the caller may read this ticket
#         visible  - the same decision without a default, so that partial evaluation yields conditions on "ticket"
#         refused  - the caller named a Subject without being allowed to: the request is answered 403
package ticketing.tickets

import rego.v1

default allow := false

default refused := false

allow if visible

# a caller with this role sees every ticket
visible if "ticketing-read-all" in input.roles

# a caller allowed to act on behalf of a Subject sees the tickets that Subject reported or is assigned to
visible if {
	acts_for_subject
	lower(input.ticket.reporter) == lower(input.subject)
}

visible if {
	acts_for_subject
	lower(input.ticket.assignee) == lower(input.subject)
}

acts_for_subject if {
	trim_space(input.subject) != ""
	"ticketing-act-on-behalf" in input.roles
}

refused if {
	trim_space(input.subject) != ""
	not "ticketing-act-on-behalf" in input.roles
}
