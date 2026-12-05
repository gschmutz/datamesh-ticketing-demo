package io.github.gschmutz.datamesh.ticketing.mcp;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

@SpringBootApplication
public class McpServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(McpServerApplication.class, args);
    }

    /** Reads: the REST output port of the ticket-state data product. */
    @Bean
    RestClient productClient(@Value("${product.url}") String url) {
        return RestClient.builder().baseUrl(url).build();
    }

    /** Creating tickets: the front door of the ticketing domain (sends a create-ticket command). */
    @Bean
    RestClient frontDoorClient(@Value("${front-door.url}") String url) {
        return RestClient.builder().baseUrl(url).build();
    }

    /** The remaining writes (update, comment), for which no command exists yet: the legacy REST API. */
    @Bean
    RestClient legacyClient(@Value("${legacy.url}") String url) {
        return RestClient.builder().baseUrl(url).build();
    }

    @Bean
    ToolCallbackProvider ticketToolCallbacks(TicketTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }
}
