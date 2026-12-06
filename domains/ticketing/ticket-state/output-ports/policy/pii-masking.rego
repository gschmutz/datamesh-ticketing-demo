# Masking of personal data (PII) in the REST and GraphQL output ports of ticket-state (ADR 0012).
#
# Input:  {"roles": ["..."], "subject": "frank" | "", "person": "<username of the person whose data is returned>"}
# Output: decision - for every PII field of the product, what the caller sees:
#           "unmasked" - the value as it is
#           "partial"  - a masked value that keeps a hint (the API decides the shape: initial, domain, ...)
#           "redacted" - no value at all
# The API applies the decision; which fields are PII is declared in the data contracts (tag pii) and listed here.
package ticketing.pii

import rego.v1

pii_fields := {"firstName", "lastName", "email", "phone"}

# what a caller who may not see a person's data unmasked gets, per field
masked := {"firstName": "partial", "lastName": "partial", "email": "partial", "phone": "redacted"}

default level := "redacted"

# unmasked for a caller with the role, or for the Subject the caller acts for when it is that person; else masked for
# anybody who sees tickets at all; a caller that sees no tickets gets nothing
level := "unmasked" if {
	"ticketing-read-pii" in input.roles
} else := "unmasked" if {
	acts_for_subject
	lower(input.person) == lower(input.subject)
} else := "masked" if {
	"ticketing-read-all" in input.roles
} else := "masked" if {
	acts_for_subject
}

acts_for_subject if {
	trim_space(input.subject) != ""
	"ticketing-act-on-behalf" in input.roles
}

decision := {f: "unmasked" | some f in pii_fields} if level == "unmasked"

decision := {f: masked[f] | some f in pii_fields} if level == "masked"

decision := {f: "redacted" | some f in pii_fields} if level == "redacted"
