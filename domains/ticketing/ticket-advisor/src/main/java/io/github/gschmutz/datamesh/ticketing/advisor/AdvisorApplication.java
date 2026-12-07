package io.github.gschmutz.datamesh.ticketing.advisor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** The ticket advisor: comments on tickets about a device with what the device domain knows. See ADR 0013. */
@SpringBootApplication
public class AdvisorApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdvisorApplication.class, args);
    }

    @Bean
    CommandLineRunner start(@Value("${advisor.kafka-bootstrap}") String bootstrap,
                            @Value("${advisor.schema-registry-url}") String registry,
                            @Value("${advisor.front-door-url}") String frontDoor,
                            @Value("${advisor.token-url}") String tokenUrl,
                            @Value("${advisor.client-id}") String clientId,
                            @Value("${advisor.client-secret}") String clientSecret,
                            @Value("${advisor.persona}") String persona) {
        return args -> {
            var state = new State();
            var feed = new Feed(bootstrap, registry, state, new Rules(state, persona),
                    new FrontDoorClient(frontDoor, tokenUrl, clientId, clientSecret), persona);
            var thread = new Thread(feed, "advisor-feed");
            thread.setUncaughtExceptionHandler((t, e) -> System.exit(1));   // let the container restart it
            thread.start();
            Runtime.getRuntime().addShutdownHook(new Thread(feed::stop));
        };
    }
}
