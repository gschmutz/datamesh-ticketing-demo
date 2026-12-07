# Access Policy of the search port of knowledge-article (ADR 0014): which articles a Caller may be shown.
#
# Input:  {"client_id": "...", "roles": ["..."]}
# Output: audiences - the set of article audiences the caller may see: "public", "internal", both, or none.
#         allow     - the caller may use the search at all (sees at least one audience)
# An article states its audience in its front matter (INTERNAL when it says nothing).
package knowledge.articles

import rego.v1

# a caller with this role sees public and internal articles (people working tickets)
audiences contains "public" if "knowledge-read-internal" in input.roles

audiences contains "internal" if "knowledge-read-internal" in input.roles

# a caller with this role sees public articles only (the bot talking to customers)
audiences contains "public" if "knowledge-read" in input.roles

default allow := false

allow if count(audiences) > 0
