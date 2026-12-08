package io.github.gschmutz.datamesh.employees.api;

import java.util.List;

/** The shapes of the GraphQL schema; timestamps are ISO-8601 strings. */
public final class Model {
    private Model() {}

    public record Phone(String number, String type) {}

    public record Address(String street, String zipCode, String city, String country, String type) {}

    public record Employee(String id, String username, String firstName, String lastName, String email, String department,
                           String jobTitle, String location, boolean active, List<Phone> phones, List<Address> addresses,
                           String updatedAt) {}
}
