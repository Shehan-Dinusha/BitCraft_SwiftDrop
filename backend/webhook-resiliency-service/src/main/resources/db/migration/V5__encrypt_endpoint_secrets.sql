-- Step 15: merchant signing secrets are stored encrypted (AES-256-GCM), never in plaintext.
--
-- Each endpoint gets the id of the keyring key that encrypted its secret, the 12-byte GCM nonce and the
-- ciphertext with its 16-byte tag. SQL cannot reach the keyring (WEBHOOK_SECRET_KEYRING), so existing plaintext
-- secrets are encrypted by the service at startup (EndpointSecretMaintenance), one row at a time, and the
-- plaintext column is cleared in the same update. New endpoints are written encrypted only.
--
-- Additive and forward-only: no row is deleted and no secret is changed. secret_key stays (nullable) for rows not
-- yet encrypted; a later migration drops it once every environment has started this version.

ALTER TABLE webhook_endpoints
    ADD COLUMN secret_key_id     VARCHAR(32),
    ADD COLUMN secret_nonce      BYTEA,
    ADD COLUMN secret_ciphertext BYTEA,
    ALTER COLUMN secret_key DROP NOT NULL;

ALTER TABLE webhook_endpoints
    -- Exactly one form: plaintext (only until the startup encryption) or encrypted.
    ADD CONSTRAINT ck_webhook_endpoints_secret_one_form
        CHECK ((secret_key IS NULL) <> (secret_ciphertext IS NULL)),
    -- An encrypted secret always has its key id and nonce.
    ADD CONSTRAINT ck_webhook_endpoints_secret_parts
        CHECK ((secret_ciphertext IS NULL) = (secret_key_id IS NULL)
           AND (secret_ciphertext IS NULL) = (secret_nonce IS NULL)),
    ADD CONSTRAINT ck_webhook_endpoints_secret_key_id
        CHECK (secret_key_id IS NULL OR secret_key_id ~ '^[a-z0-9-]{1,32}$'),
    ADD CONSTRAINT ck_webhook_endpoints_secret_nonce
        CHECK (secret_nonce IS NULL OR octet_length(secret_nonce) = 12),
    -- At least the 16-byte tag plus one byte of secret.
    ADD CONSTRAINT ck_webhook_endpoints_secret_ciphertext
        CHECK (secret_ciphertext IS NULL OR octet_length(secret_ciphertext) > 16);

COMMENT ON COLUMN webhook_endpoints.secret_key IS
    'Legacy plaintext signing secret. Encrypted and cleared at service startup; NULL for every encrypted row.';
COMMENT ON COLUMN webhook_endpoints.secret_key_id IS
    'Id of the WEBHOOK_SECRET_KEYRING key that encrypted secret_ciphertext.';
COMMENT ON COLUMN webhook_endpoints.secret_nonce IS 'AES-GCM nonce (12 bytes), random per encryption.';
COMMENT ON COLUMN webhook_endpoints.secret_ciphertext IS
    'AES-256-GCM ciphertext of the signing secret with its 16-byte tag; associated data is endpoint_id:secret_key_id.';
