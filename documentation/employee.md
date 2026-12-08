# Using the employee data product

The **employee** data product (domain `employees`) is the master of the personal
data of the people of the company, and of where they work. Addresses are those
of the local demo stack (`./deploy.sh`). Background:
[ADR 0016](../docs/adr/0016-employee-master-feeds-the-legacy-usr-table.md).

| Port | Holds | Use it to | Access | Personal data (PII) |
|------|-------|-----------|--------|---------------------|
| **Kafka** `pub.employees.employee.state.v1` | latest state of every employee | Keep a copy, react to a change of a person | Open topic | **names, email, phones, addresses unmasked** |
| **GraphQL** `http://localhost:28805/graphql` | the same, as a read model | Look a person up | OAuth2 token and Access Policy | masked by policy |

Contracts and policy live in `domains/employees/employee/output-ports/`.

**Key idea:** the **username** (lower case, unique, never changes) is the
identifier every system uses for a person: the ticketing persons and the print
jobs carry it. The Kafka key is the stable employee id (a UUID).

## 1. Kafka port

| | |
|---|---|
| Topic | `pub.employees.employee.state.v1` (compacted, 1 partition) |
| Key | employee id, a **string** |
| Value | Avro `EmployeeState`, one full record per employee (schema: `employee-state.avsc`) |

Fields: `id`, `username`, `firstName`, `lastName`, `email`, `department`,
`jobTitle`, `location`, `active`, `phones[]` (`number`, `type`), `addresses[]`
(`street`, `zipCode`, `city`, `country`, `type`), `updatedAt`. Employees are
never deleted: a person who left has `active=false`.

## 2. GraphQL port

```graphql
{ employee(username: "frank") { firstName lastName email department phones { number } } }
{ employees(filter: {department: "IT Support", active: true}, limit: 20) { username jobTitle location } }
```

Get a token as in the README (`demo-client`) and send it as `Authorization: Bearer ...`.

| Caller | Sees |
|--------|------|
| any valid token | work data (username, department, job title, location, active, city and country of an address); personal data masked: `F***`, `f***@example.com`, `[REDACTED]` |
| role `employees-read-pii` (no client holds it) | personal data of everybody unmasked |
| role `ticketing-act-on-behalf` plus header `X-On-Behalf-Of: frank` | personal data of frank unmasked, of everybody else masked |
| the header without that role | FORBIDDEN |

## 3. Changing employees (the master)

The employee master has a web page on `http://localhost:28806` to list, filter,
add and edit employees (a person who left is unticked as active, never deleted),
and a REST API under `/api/employees` (no authentication, demo only):

```bash
curl http://localhost:28806/api/employees
curl -X PUT http://localhost:28806/api/employees/erika.muster -H 'Content-Type: application/json' \
  -d '{"firstName":"Erika","lastName":"Muster","email":"erika.muster@example.com","department":"Sales","active":true,
       "phones":[{"number":"+41 79 000 11 22","type":"MOBILE"}]}'
```

A few seconds later the person is in the GraphQL API and on the topic, and the
ticketing system shows the name and email for that username.
