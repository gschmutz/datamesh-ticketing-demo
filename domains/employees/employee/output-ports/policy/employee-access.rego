# Access Policy of the GraphQL output port of the employee product (ADR 0016).
#
# Input:  {"client_id": "...", "roles": ["..."], "subject": "frank" | ""}
# Output: decision = {
#           "refused": true when the caller named a Subject without being allowed to (answered FORBIDDEN),
#           "pii":     how the personal data of an employee is shown: "unmasked" (all employees), "own" (unmasked only
#                      for the employee who is the Subject, masked for everybody else) or "masked",
#           "subject": the Subject, lower-cased
#         }
# Work data (username, department, job title, location, active) is open to every caller with a valid token. The
# Subject is stated in the header X-On-Behalf-Of and trusted only from callers with the realm role
# ticketing-act-on-behalf, exactly as in the ticket policy (ADR 0010).
package employees.access

import rego.v1

subject := lower(trim_space(input.subject))

names_subject if subject != ""

may_name_subject if "ticketing-act-on-behalf" in input.roles

refused if {
	names_subject
	not may_name_subject
}

pii := "own" if {
	names_subject
	may_name_subject
} else := "unmasked" if {
	"employees-read-pii" in input.roles
} else := "masked"

decision := {"refused": refused, "pii": pii, "subject": subject} if {
	refused
} else := {"refused": false, "pii": pii, "subject": subject}
