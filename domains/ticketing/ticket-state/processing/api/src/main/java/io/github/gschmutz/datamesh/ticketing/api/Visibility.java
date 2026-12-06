package io.github.gschmutz.datamesh.ticketing.api;

import java.util.Map;

/** The part of the Access Policy that applies to a list: a SQL condition on the ticket query, with its parameters. */
public record Visibility(String sql, Map<String, Object> params) {
    public static final Visibility ALL = new Visibility("TRUE", Map.of());
    public static final Visibility NONE = new Visibility("FALSE", Map.of());
}
