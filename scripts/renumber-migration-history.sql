\set ON_ERROR_STOP on

BEGIN;
LOCK TABLE public.flyway_schema_history IN ACCESS EXCLUSIVE MODE;

DO $$
BEGIN
    IF (SELECT count(*) FROM public.flyway_schema_history) <> 36
       OR EXISTS (
           SELECT 1
           FROM public.flyway_schema_history
           WHERE success IS DISTINCT FROM TRUE
              OR type <> 'SQL'
              OR checksum IS NULL
              OR installed_rank NOT BETWEEN 1 AND 36
              OR version IS DISTINCT FROM (installed_rank + 49)::text
              OR script IS DISTINCT FROM 'V' || version || '__' || replace(description, ' ', '_') || '.sql'
       )
       OR NOT EXISTS (
           SELECT 1 FROM public.flyway_schema_history
           WHERE installed_rank = 1 AND script = 'V50__create_users.sql'
       )
       OR NOT EXISTS (
           SELECT 1 FROM public.flyway_schema_history
           WHERE installed_rank = 36 AND script = 'V85__create_rag_docx_texts.sql'
       ) THEN
        RAISE EXCEPTION 'Expected the consolidated V50–V85 Flyway history';
    END IF;
END;
$$;

UPDATE public.flyway_schema_history
SET version = installed_rank::text,
    script = 'V' || installed_rank || substring(script FROM '__.*$');

COMMIT;
