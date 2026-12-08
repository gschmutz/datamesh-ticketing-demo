package io.github.gschmutz.datamesh.employees.master;

import java.time.Instant;
import java.util.List;

/** An employee as the REST API shows and accepts it; id and updatedAt are set by the master. */
public record Employee(String id, String username, String firstName, String lastName, String email, String department,
                       String jobTitle, String location, boolean active, List<Phone> phones, List<Address> addresses,
                       Instant updatedAt) {

    public record Phone(String number, String type) {}

    public record Address(String street, String zipCode, String city, String country, String type) {}

    public Employee {
        phones = phones == null ? List.of() : phones;
        addresses = addresses == null ? List.of() : addresses;
    }
}
