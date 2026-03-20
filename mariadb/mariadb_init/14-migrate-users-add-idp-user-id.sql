ALTER TABLE users
  ADD COLUMN IF NOT EXISTS idp_user_id CHAR(36) NULL AFTER id;

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_idp_user_id
  ON users (idp_user_id);
