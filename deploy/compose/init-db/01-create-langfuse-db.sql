-- Create dedicated database for Langfuse v2 LLM observability
-- (Main business database 'resolveflow' is created automatically by POSTGRES_DB)
SELECT 'CREATE DATABASE langfuse'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'langfuse')\gexec
