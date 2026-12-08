# Employee Management

The vocabulary of the domain that knows the people of the company and is the master of their personal data. It runs its own application, the **Employee Master**, not a **Legacy System**.

## Language

**Employee**:
A person who works for the company, known across all systems by a **Username**: their name, email, phone numbers and addresses (**Personal Data**), and where they work (department, job title, location). An employee who has left stays on record as inactive; nobody is deleted.
_Avoid_: User, staff member, customer

**Username**:
The name by which every system knows an **Employee**: lower case, unique, never changed once given. It is the shared identifier between this domain and the others (the Ticketing domain's **Person**, the Device Management domain's **Print Job**); none of them owns the others' data.
_Avoid_: Login, user id

**Employee Master**:
The application in which the **Personal Data** of an **Employee** is created and changed, and the only place where it is. Every other system receives it from the **Employee** data product and does not edit it.
_Avoid_: HR system, directory

**Employee Data Product**:
The **Data Product** that publishes the latest state of every **Employee**, as a Kafka topic and as a GraphQL API that shows **Personal Data** as the **Access Policy** allows.
