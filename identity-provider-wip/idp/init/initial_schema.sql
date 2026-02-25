CREATE DATABASE idp;
\c idp;

CREATE TABLE IF NOT EXISTS "users"
(
  "id"         UUID PRIMARY KEY,
  "username"   VARCHAR(64) NOT NULL UNIQUE,
  "password_hash" VARCHAR(255) NOT NULL,
  "rfid_uid"   VARCHAR(64),
  "created_at" TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO "users"
  ("id", "username", "password_hash", "rfid_uid")
  VALUES (
    '123e4567-e89b-12d3-a456-426614174000',
    'max.mustermann',
    '$2a$10$gwqFR7oO3s/SklW4opFUQeLXS37eq8SVE7toa3vHhtCNv2xHsi/2G',
    NULL
  );
