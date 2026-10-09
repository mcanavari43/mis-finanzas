-- Per-user receipt-reading provider and API key. The key is stored only as
-- ciphertext (AES-256-GCM, see SecretCipher); key_hint is the last 4
-- characters, shown masked in the settings page. One row per user.
CREATE TABLE user_ai_settings (
  user_id BIGINT NOT NULL PRIMARY KEY,
  provider VARCHAR(16) NOT NULL,
  api_key_ciphertext VARCHAR(1024) NOT NULL,
  key_hint VARCHAR(4) NOT NULL,
  updated_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
  CONSTRAINT ck_user_ai_settings_provider CHECK (provider IN ('OPENROUTER','GEMINI')),
  CONSTRAINT fk_user_ai_settings_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE);
