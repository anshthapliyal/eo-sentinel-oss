-- Local development only. Run as the postgres superuser:
--   psql -h localhost -U postgres -f backend/dev/create-local-databases.sql
-- The role password below is a throwaway local value; never reuse it anywhere else.

SELECT 'CREATE ROLE eo_sentinel LOGIN PASSWORD ''eo_sentinel'''
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'eo_sentinel') \gexec

SELECT 'CREATE DATABASE eo_sentinel OWNER eo_sentinel'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'eo_sentinel') \gexec

SELECT 'CREATE DATABASE eo_sentinel_test OWNER eo_sentinel'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'eo_sentinel_test') \gexec
