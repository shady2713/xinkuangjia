-- Minimal H2 smoke migration used by FlywayAndObservabilityTest to verify Flyway execution & idempotency.
CREATE TABLE flyway_smoke_probe (
    id BIGINT PRIMARY KEY,
    code VARCHAR(64) NOT NULL
);
