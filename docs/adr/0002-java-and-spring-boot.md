# 2. Java 21 and Spring Boot

**Context.** We need HTTP, WebSockets, transactions and solid testing, in code a student can explain.

**Options.** Node with the existing TypeScript engine; Go; Java with Spring Boot.

**Decision.** Java 21 with Spring Boot 4.2. Plain SQL through `JdbcClient` rather than JPA, because locking and conditional updates should be visible.

**Consequences.** Rules exist twice: TypeScript for the demonstration, Java for real events. Virtual threads make one writer per connection cheap.

**Reconsider when** keeping the two rule sets apart costs more than the demonstration is worth.
