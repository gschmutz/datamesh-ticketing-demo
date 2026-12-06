package ticketing.pii_test

import rego.v1

import data.ticketing.pii

all_masked := {"firstName": "partial", "lastName": "partial", "email": "partial", "phone": "redacted"}

all_unmasked := {"firstName": "unmasked", "lastName": "unmasked", "email": "unmasked", "phone": "unmasked"}

all_redacted := {"firstName": "redacted", "lastName": "redacted", "email": "redacted", "phone": "redacted"}

test_read_all_sees_masked if pii.decision == all_masked with input as {"roles": ["ticketing-read-all"], "subject": "", "person": "frank"}

test_read_pii_sees_unmasked if pii.decision == all_unmasked with input as {"roles": ["ticketing-read-pii"], "subject": "", "person": "frank"}

test_subject_sees_own_data if pii.decision == all_unmasked with input as {"roles": ["ticketing-act-on-behalf"], "subject": "Frank", "person": "frank"}

test_subject_sees_others_masked if pii.decision == all_masked with input as {"roles": ["ticketing-act-on-behalf"], "subject": "frank", "person": "alice"}

test_subject_without_role_sees_nothing if pii.decision == all_redacted with input as {"roles": [], "subject": "frank", "person": "frank"}

test_no_roles_sees_nothing if pii.decision == all_redacted with input as {"roles": [], "subject": "", "person": "frank"}

test_read_all_does_not_unmask_own_data_by_name if pii.decision == all_masked with input as {"roles": ["ticketing-read-all"], "subject": "frank", "person": "frank"}

test_every_pii_field_has_a_decision if count(pii.decision) == count(pii.pii_fields) with input as {"roles": ["ticketing-read-all"], "subject": "", "person": "x"}
