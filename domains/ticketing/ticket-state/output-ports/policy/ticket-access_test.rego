package ticketing.tickets_test

import rego.v1

import data.ticketing.tickets

ticket := {"reporter": "Frank", "assignee": "anna"}

unassigned := {"reporter": "voicebot", "assignee": null}

on_behalf(subject, t) := {"client_id": "mcp-server", "roles": ["ticketing-act-on-behalf"], "subject": subject, "ticket": t}

test_subject_sees_ticket_it_reported if tickets.allow with input as on_behalf("frank", ticket)

test_subject_sees_ticket_assigned_to_it if tickets.allow with input as on_behalf("ANNA", ticket)

test_subject_does_not_see_foreign_ticket if not tickets.allow with input as on_behalf("bob", ticket)

test_subject_does_not_see_unassigned_ticket_of_others if not tickets.allow with input as on_behalf("bob", unassigned)

test_read_all_sees_every_ticket if tickets.allow with input as {"client_id": "demo-client", "roles": ["ticketing-read-all"], "subject": "", "ticket": unassigned}

test_no_subject_sees_nothing if not tickets.allow with input as {"client_id": "mcp-server", "roles": ["ticketing-act-on-behalf"], "subject": "", "ticket": ticket}

test_blank_subject_counts_as_none if not tickets.allow with input as on_behalf("  ", ticket)

test_no_roles_sees_nothing if not tickets.allow with input as {"client_id": "voicebot", "roles": [], "subject": "", "ticket": ticket}

test_subject_from_caller_without_role_is_refused if tickets.refused with input as {"client_id": "voicebot", "roles": [], "subject": "frank", "ticket": ticket}

test_subject_from_caller_without_role_sees_nothing if not tickets.allow with input as {"client_id": "voicebot", "roles": [], "subject": "frank", "ticket": ticket}

test_subject_from_allowed_caller_is_not_refused if not tickets.refused with input as on_behalf("frank", ticket)

test_no_subject_is_not_refused if not tickets.refused with input as {"client_id": "voicebot", "roles": [], "subject": "", "ticket": ticket}
