# Wrap legacy systems with log-based CDC

The ticketing legacy system is built as a plain CRUD app on PostgreSQL and publishes no events; the adapter captures its changes with log-based CDC (Debezium) into Kafka. We rejected an outbox table, polling and an API proxy because each requires changing or sitting in the path of the legacy app, which would undermine the demo's point that legacy systems can offer data products unmodified.
