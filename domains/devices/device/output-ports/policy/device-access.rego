# Access Policy of the GraphQL output port of the device product (ADR 0015).
#
# Input:  {"client_id": "...", "roles": ["..."], "subject": "frank" | ""}
# Output: decision = {
#           "refused":  true when the caller named a Subject without being allowed to (answered FORBIDDEN),
#           "scope":    which print jobs the caller sees: "all", "subject" (only the Subject's own) or "none",
#           "username": how the username of a print job is shown: "unmasked" or "partial",
#           "subject":  the Subject, lower-cased
#         }
# Devices themselves carry no personal data: every caller with a valid token reads them, so the policy only decides
# about print jobs. The Subject is stated by the caller in the header X-On-Behalf-Of and trusted only from callers with
# the realm role ticketing-act-on-behalf, exactly as in the ticket policy (ADR 0010).
package devices.access

import rego.v1

subject := lower(trim_space(input.subject))

names_subject if subject != ""

may_name_subject if "ticketing-act-on-behalf" in input.roles

refused if {
	names_subject
	not may_name_subject
}

# a Subject sees their own jobs, whatever else the caller may read; otherwise the role decides
scope := "subject" if {
	names_subject
	may_name_subject
} else := "all" if {
	"devices-read-jobs" in input.roles
} else := "all" if {
	"devices-read-pii" in input.roles
} else := "none"

# the Subject's own username is no secret to them; everybody else's is unmasked only with the role
username := "unmasked" if {
	scope == "subject"
} else := "unmasked" if {
	"devices-read-pii" in input.roles
} else := "partial"

decision := {"refused": refused, "scope": scope, "username": username, "subject": subject} if {
	refused
} else := {"refused": false, "scope": scope, "username": username, "subject": subject}
