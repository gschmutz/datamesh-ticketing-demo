package io.github.gschmutz.datamesh.ticketing.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** REST and GraphQL output ports of the ticket-state data product, both reading the PostgreSQL read model. */
@SpringBootApplication
public class ApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }
}
