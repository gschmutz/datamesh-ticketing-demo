package io.github.gschmutz.datamesh.ticketing.legacy;

/** Someone who reports, is assigned to or comments on tickets. The username is unique regardless of case; the rest is optional. */
public record Person(long id, String username, String firstName, String lastName, String email, String phone) {}
