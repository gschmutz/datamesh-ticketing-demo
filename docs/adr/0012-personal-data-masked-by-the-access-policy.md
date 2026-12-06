# Personal data is masked by the Access Policy in the APIs

A **Person** in `ticket-state` now has, besides the username (what was called the name), the **Personal Data** fields first name, last name, email and phone. The legacy system holds them in `legacy.usr`; they reach the product through the existing change data capture. The REST and GraphQL **Output Ports** show them masked unless the **Access Policy** says otherwise.

The Kafka record keeps `reporter`, `assignee` and `author` as plain usernames and adds optional `reporterDetails`, `assigneeDetails` and `authorDetails` records, so the schema stays BACKWARD compatible and there is no `v2` topic. In the read model the column `person.name` is renamed `username` and the personal data sits in the same table.

The masking decision is made in Rego (`policy/pii-masking.rego`), next to the ticket-visibility rules of ADR 0010: for a person and a caller it returns, per field, `unmasked`, `partial` or `redacted`. The API asks OPA once per person and request and applies the decision; only the shape of a partial mask (initial, first letter plus domain) lives in Java. Rules: the realm role `ticketing-read-pii` sees everything unmasked (no client holds it by default); a caller acting for a **Subject** sees that Subject's own data unmasked and everybody else's masked; `ticketing-read-all` alone sees everything masked (names and email partial, phone redacted); anything else gets `redacted`. If OPA cannot be reached the API fails closed with 503, as for visibility.

The data contracts tag the fields (`tags: [pii]`, `classification: restricted`, a `masking` property) and say so in the roles; the field list in the policy must stay in step with them.

* **Considered, masking in the Java code:** simpler, but the rules would again be invisible to the demo and untestable on their own (the reason for ADR 0010).
* **Considered, new `v2` topic with person records instead of strings:** cleaner schema, rejected because it breaks every consumer and the Access Policy compares usernames.
* **Considered, a separate restricted port for the personal data:** the strongest protection, but it splits one product in two for a demo.
* **Postgres read model:** the plain role `readmodel_reader` can no longer read `person`; it gets the view `person_masked` (fixed masks, no policy). The product's own API uses the new role `readmodel_api`, which reads `person` and masks by the policy.
* **Not covered, the cost of this design:** the Kafka topic `pub.ticketing.ticket.state.v1` carries the personal data unmasked, so anybody who may read the topic sees it. Free text (`description`, comment `text`) is not scanned and not masked: a customer who types a phone number into a comment exposes it. The ticket's `reporter` and `assignee` usernames are not masked either.
* **Other costs:** the legacy application has no way to maintain the new fields (people are seeded in the schema script; people it creates on the fly have none); a replay may briefly show older personal data.
