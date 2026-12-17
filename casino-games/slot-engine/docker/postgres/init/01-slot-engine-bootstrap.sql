-- Local development bootstrap for the dedicated slot_engine PostgreSQL database.
-- Creates two least-privilege roles:
--   slot_engine_flyway: owns slot_engine and runs Flyway DDL migrations.
--   slot_engine_app:    runtime role, DML only (grants are issued in Flyway V1).
-- The script is idempotent and intended for a dedicated local PostgreSQL instance; see
-- backend/README.md for the shared-server PUBLIC CONNECT precondition.
-- Credentials here are local-only development defaults; deployed environments inject
-- their own secrets.

DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'slot_engine_flyway') THEN
    CREATE ROLE slot_engine_flyway LOGIN PASSWORD 'slot_engine_flyway_dev';
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'slot_engine_app') THEN
    CREATE ROLE slot_engine_app LOGIN PASSWORD 'slot_engine_app_dev';
  END IF;
END
$$;

SELECT 'CREATE DATABASE slot_engine OWNER slot_engine_flyway'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'slot_engine')
\gexec

REVOKE ALL ON DATABASE slot_engine FROM PUBLIC;
GRANT CONNECT ON DATABASE slot_engine TO slot_engine_flyway;
GRANT CONNECT ON DATABASE slot_engine TO slot_engine_app;

-- The runtime role must not connect to the bootstrap/maintenance database either.
REVOKE ALL ON DATABASE postgres FROM PUBLIC;

\connect slot_engine

REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO slot_engine_flyway;
GRANT USAGE ON SCHEMA public TO slot_engine_app;
