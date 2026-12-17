-- Local development bootstrap for the dedicated slot_engine PostgreSQL database.
-- Creates two least-privilege roles:
--   slot_engine_flyway: owns slot_engine and runs Flyway DDL migrations.
--   slot_engine_app:    runtime role, DML only (grants are issued in Flyway V1).
-- The application role has no CONNECT grant on any other database and no DDL rights.
-- Credentials here are local-only development defaults; deployed environments inject
-- their own secrets (see backend/README.md).

CREATE ROLE slot_engine_flyway LOGIN PASSWORD 'slot_engine_flyway_dev';
CREATE ROLE slot_engine_app LOGIN PASSWORD 'slot_engine_app_dev';

CREATE DATABASE slot_engine OWNER slot_engine_flyway;

REVOKE ALL ON DATABASE slot_engine FROM PUBLIC;
GRANT CONNECT ON DATABASE slot_engine TO slot_engine_flyway;
GRANT CONNECT ON DATABASE slot_engine TO slot_engine_app;

-- The runtime role must not connect to the bootstrap/maintenance database either.
REVOKE ALL ON DATABASE postgres FROM PUBLIC;

\connect slot_engine

REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO slot_engine_flyway;
GRANT USAGE ON SCHEMA public TO slot_engine_app;
