# 1. Modular monolith

**Context.** One small team, one product, and rules that need a single transaction.

**Options.** Microservices; a layered monolith; a monolith split by feature.

**Decision.** One Spring Boot application with feature packages.

**Consequences.** A buzz, its event and the room version commit together. One thing to run and debug. Package boundaries are kept by review, not by the network.

**Reconsider when** one part needs to scale or be released separately and we can show it with measurements.
