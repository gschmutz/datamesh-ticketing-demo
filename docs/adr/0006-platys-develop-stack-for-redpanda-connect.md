# The Platys stack follows `develop` to get Redpanda Connect

The Platys stack was pinned to release 1.20.0, but the bot's webhook is received by the Redpanda Connect service, which only exists in the unreleased `develop` stack (as in the sister project `datamesh-demo`). We switched `config.yml` to `develop`, accepting that the images behind the demo can change between regenerations, over the alternatives of running Redpanda Connect as an application container, using Benthos, or receiving the webhook in the Python adapter. Revisit this once a Platys release contains `REDPANDA_CONNECT`.
