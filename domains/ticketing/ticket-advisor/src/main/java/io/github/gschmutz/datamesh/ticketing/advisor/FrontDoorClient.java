package io.github.gschmutz.datamesh.ticketing.advisor;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Sends add-comment commands through the front door, authenticating as its own client (OAuth2 client credentials). */
public class FrontDoorClient {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String frontDoor, tokenUrl, clientId, clientSecret;
    private String token;
    private Instant tokenExpires = Instant.EPOCH;

    public FrontDoorClient(String frontDoor, String tokenUrl, String clientId, String clientSecret) {
        this.frontDoor = frontDoor;
        this.tokenUrl = tokenUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    /** Returns the request id the front door assigned. */
    public String addComment(long ticketId, String author, String text) throws IOException, InterruptedException {
        var body = json.writeValueAsString(java.util.Map.of("ticketId", ticketId, "author", author, "text", text));
        var res = http.send(HttpRequest.newBuilder(URI.create(frontDoor)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token())
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 202) throw new IOException("front door answered " + res.statusCode() + ": " + res.body());
        return json.readTree(res.body()).path("requestId").asText();
    }

    private synchronized String token() throws IOException, InterruptedException {
        if (token != null && Instant.now().isBefore(tokenExpires.minusSeconds(30))) return token;
        String form = "grant_type=client_credentials&client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                + "&client_secret=" + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8);
        var res = http.send(HttpRequest.newBuilder(URI.create(tokenUrl)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) throw new IOException("token endpoint answered " + res.statusCode());
        var n = json.readTree(res.body());
        token = n.path("access_token").asText();
        tokenExpires = Instant.now().plusSeconds(n.path("expires_in").asLong(60));
        return token;
    }
}
