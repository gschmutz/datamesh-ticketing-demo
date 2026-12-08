package io.github.gschmutz.datamesh.employees.master;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The employee master: the one place where the personal data of the people of the company is created and changed.
 * Every change is also written, as the full new state, to a transactional outbox that Debezium publishes to Kafka.
 * The REST API of this demo application has no authentication.
 */
@SpringBootApplication
public class MasterApplication {
    public static void main(String[] args) {
        SpringApplication.run(MasterApplication.class, args);
    }
}
