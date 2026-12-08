package devices.access_test

import rego.v1

import data.devices.access

test_no_role_no_jobs if {
	r := access.decision with input as {"client_id": "c", "roles": [], "subject": ""}
	r.scope == "none"
	r.refused == false
}

test_read_jobs_sees_all_masked if {
	r := access.decision with input as {"client_id": "c", "roles": ["devices-read-jobs"], "subject": ""}
	r.scope == "all"
	r.username == "partial"
}

test_read_pii_sees_all_unmasked if {
	r := access.decision with input as {"client_id": "c", "roles": ["devices-read-pii"], "subject": ""}
	r.scope == "all"
	r.username == "unmasked"
}

test_subject_sees_own_unmasked if {
	r := access.decision with input as {"client_id": "c", "roles": ["ticketing-act-on-behalf"], "subject": " Frank "}
	r.scope == "subject"
	r.username == "unmasked"
	r.subject == "frank"
}

test_subject_narrows_even_a_reader_of_all_jobs if {
	r := access.decision with input as {"client_id": "c", "roles": ["ticketing-act-on-behalf", "devices-read-jobs"], "subject": "frank"}
	r.scope == "subject"
}

test_naming_a_subject_without_the_role_is_refused if {
	r := access.decision with input as {"client_id": "c", "roles": ["devices-read-jobs"], "subject": "frank"}
	r.refused == true
}

test_blank_subject_is_no_subject if {
	r := access.decision with input as {"client_id": "c", "roles": ["devices-read-jobs"], "subject": "   "}
	r.refused == false
	r.scope == "all"
}
