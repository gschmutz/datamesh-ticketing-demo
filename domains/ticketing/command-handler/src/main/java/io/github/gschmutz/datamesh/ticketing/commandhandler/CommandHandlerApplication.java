package io.github.gschmutz.datamesh.ticketing.commandhandler;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(CommandHandlerApplication.Props.class)
public class CommandHandlerApplication {

    @ConfigurationProperties("handler")
    public record Props(String legacyUrl, String commandTopic, String rejectedTopic,
                        long retryInitialMs, long retryMaxMs) {}

    public static void main(String[] args) {
        SpringApplication.run(CommandHandlerApplication.class, args);
    }
}
