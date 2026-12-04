package io.github.gschmutz.datamesh.ticketing.commandhandler;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class KafkaConfig {

    /**
     * Only a legacy system that cannot be reached is retried (TransientFailure): the partition blocks, so no command
     * is lost or overtaken, and processing resumes when the system is back. Everything else (an unreadable record,
     * an unexpected error) is logged and skipped.
     */
    @Bean
    DefaultErrorHandler errorHandler(CommandHandlerApplication.Props props) {
        var backoff = new ExponentialBackOff(props.retryInitialMs(), 2.0);
        backoff.setMaxInterval(props.retryMaxMs());
        backoff.setMaxElapsedTime(Long.MAX_VALUE);
        var handler = new DefaultErrorHandler(backoff);
        // retry only an unreachable legacy system; anything else is logged and skipped, never blocks the topic
        handler.setClassifications(java.util.Map.of(CreateTicketHandler.TransientFailure.class, true), false);
        return handler;
    }
}
