package io.github.gschmutz.datamesh.ticketing.mcp;

import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.WebMvcStreamableServerTransportProvider;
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

    /**
     * The MCP endpoint, as the auto-configuration would build it, plus one thing: the Subject (header X-On-Behalf-Of
     * of the incoming request, ADR 0010) is put on the transport context, where the tools can read it. A tool runs
     * on another thread than the request, so a thread-local would not reach it.
     */
    @Bean
    WebMvcStreamableServerTransportProvider webMvcStreamableServerTransportProvider(
            ObjectMapper objectMapper, @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        return WebMvcStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(objectMapper))
                .mcpEndpoint(endpoint)
                .contextExtractor(request -> {
                    String subject = request.headers().firstHeader(TicketTools.SUBJECT_HEADER);
                    return McpTransportContext.create(Map.of(TicketTools.SUBJECT_KEY, subject == null ? "" : subject.trim()));
                })
                .build();
    }

    /** Reads: the REST output port of the ticket-state data product. */
    @Bean
    RestClient productClient(@Value("${product.url}") String url, ClientCredentialsToken token) {
        return RestClient.builder().baseUrl(url).requestInterceptor(token.interceptor()).build();
    }

    /** Creating tickets: the front door of the ticketing domain (sends a create-ticket command). */
    @Bean
    RestClient frontDoorClient(@Value("${front-door.url}") String url, ClientCredentialsToken token) {
        return RestClient.builder().baseUrl(url).requestInterceptor(token.interceptor()).build();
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
