-- application-client authentication algorithm (v1.9.0): each client row selects one algorithm.
-- The built-in 'token' (the bearer token exchanged at /token/generate) is the default and is
-- reserved for the host implementation; other values are registered by extensions through
-- com.cs.common.auth.ClientAuthenticator (SPI or Spring), and the client-management page reads
-- the list from that registry. Existing rows are backfilled by the default and keep their
-- current behavior.
ALTER TABLE datapoly_app_client
    ADD COLUMN auth_type varchar(64) NOT NULL DEFAULT 'token';