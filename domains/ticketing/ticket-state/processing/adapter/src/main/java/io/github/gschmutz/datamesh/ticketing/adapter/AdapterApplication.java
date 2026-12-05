package io.github.gschmutz.datamesh.ticketing.adapter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(AdapterApplication.Props.class)
public class AdapterApplication {

    @ConfigurationProperties("adapter")
    public record Props(String kafkaBootstrap, String schemaRegistryUrl, String ticketTopic,
                        String commentTopic, String requestTopic, String userTopic, String stateTopic) {}

    public static void main(String[] args) {
        SpringApplication.run(AdapterApplication.class, args);
    }
}
