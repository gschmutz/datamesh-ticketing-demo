package employees.access_test

import rego.v1

import data.employees.access

test_no_role_sees_masked if {
	r := access.decision with input as {"client_id": "c", "roles": [], "subject": ""}
	r.pii == "masked"
	r.refused == false
}

test_read_pii_sees_all_unmasked if {
	r := access.decision with input as {"client_id": "c", "roles": ["employees-read-pii"], "subject": ""}
	r.pii == "unmasked"
}

test_subject_sees_own_only if {
	r := access.decision with input as {"client_id": "c", "roles": ["ticketing-act-on-behalf"], "subject": " Frank "}
	r.pii == "own"
	r.subject == "frank"
}

test_subject_wins_over_pii_role if {
	r := access.decision with input as {"client_id": "c", "roles": ["ticketing-act-on-behalf", "employees-read-pii"], "subject": "frank"}
	r.pii == "own"
}

test_subject_without_permission_is_refused if {
	r := access.decision with input as {"client_id": "c", "roles": ["employees-read-pii"], "subject": "frank"}
	r.refused == true
}
