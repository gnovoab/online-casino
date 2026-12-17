-- Local dev bootstrap: separate databases, separate Flyway (DDL) and runtime (DML-only) roles.
-- Mirrors the production least-privilege contract: neither service can read/write the other's DB.

CREATE ROLE football_engine_flyway LOGIN PASSWORD 'football_engine_flyway';
CREATE ROLE football_engine_app LOGIN PASSWORD 'football_engine_app';
CREATE ROLE football_sportsbook_flyway LOGIN PASSWORD 'football_sportsbook_flyway';
CREATE ROLE football_sportsbook_app LOGIN PASSWORD 'football_sportsbook_app';

CREATE DATABASE football_engine OWNER football_engine_flyway;
CREATE DATABASE football_sportsbook OWNER football_sportsbook_flyway;

REVOKE ALL ON DATABASE football_engine FROM PUBLIC;
GRANT CONNECT ON DATABASE football_engine TO football_engine_flyway, football_engine_app;
REVOKE ALL ON DATABASE football_sportsbook FROM PUBLIC;
GRANT CONNECT ON DATABASE football_sportsbook
    TO football_sportsbook_flyway, football_sportsbook_app;

\connect football_engine
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT ALL ON SCHEMA public TO football_engine_flyway;
GRANT USAGE ON SCHEMA public TO football_engine_app;
ALTER DEFAULT PRIVILEGES FOR ROLE football_engine_flyway IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO football_engine_app;
ALTER DEFAULT PRIVILEGES FOR ROLE football_engine_flyway IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO football_engine_app;

\connect football_sportsbook
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT ALL ON SCHEMA public TO football_sportsbook_flyway;
GRANT USAGE ON SCHEMA public TO football_sportsbook_app;
ALTER DEFAULT PRIVILEGES FOR ROLE football_sportsbook_flyway IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO football_sportsbook_app;
ALTER DEFAULT PRIVILEGES FOR ROLE football_sportsbook_flyway IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO football_sportsbook_app;
