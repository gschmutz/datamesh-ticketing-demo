#!/bin/bash
# Tiny consumer for the demo: prints every record of the ticket-state data product (key and full state).
# Runs inside the Schema Registry container, which ships kafka-avro-console-consumer.
exec docker exec schema-registry-1 kafka-avro-console-consumer \
  --bootstrap-server kafka-1:19092 \
  --topic pub.ticketing.ticket.state.v1 \
  --property schema.registry.url=http://schema-registry-1:8081 \
  --property print.key=true \
  --property key.separator=" => " \
  --property key.deserializer=org.apache.kafka.common.serialization.StringDeserializer \
  "${@:---from-beginning}"
