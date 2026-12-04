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

    @Bean
    RestClient legacyClient(@Value("${legacy.url}") String url) {
        return RestClient.builder().baseUrl(url).build();
    }

    @Bean
    ToolCallbackProvider ticketToolCallbacks(TicketTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }
}
