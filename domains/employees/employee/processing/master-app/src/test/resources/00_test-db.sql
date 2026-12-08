-- what Platys does on the real stack before the product's script runs: the user employees and the database employees
CREATE ROLE employees WITH SUPERUSER LOGIN PASSWORD 'employees';
CREATE DATABASE employees OWNER employees;
