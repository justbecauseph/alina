-- Tavern Rumour Mill: durable rumour ledger, one-time listening unlocks, player memory, mutes,
-- and settlement support for rumour Aur fees.

ALTER TABLE operation DROP CONSTRAINT operation_kind_check;
ALTER TABLE operation ADD CONSTRAINT operation_kind_check
    CHECK (kind IN ('turn_in', 'achievement_reward', 'trade', 'rumour'));

CREATE TABLE rumour (
    id                   uuid        PRIMARY KEY,
    circuit_id           text        NOT NULL,
    anchor_key           text        NOT NULL,
    origin_label         text        NOT NULL,
    author_uuid          uuid        NOT NULL,
    author_name_snapshot text        NOT NULL,
    anonymous            boolean     NOT NULL,
    body                 text        NOT NULL,
    origin_rumour_id     uuid        REFERENCES rumour (id) ON DELETE SET NULL,
    hop_count            integer     NOT NULL DEFAULT 0 CHECK (hop_count >= 0),
    status               text        NOT NULL CHECK (status IN ('ACTIVE', 'EXPIRED', 'ROTATED', 'SILENCED', 'MODERATED')),
    silenced_by_uuid     uuid,
    silenced_at          timestamptz,
    moderated_by         text,
    moderation_reason    text,
    moderated_at         timestamptz,
    created_at           timestamptz NOT NULL,
    expires_at           timestamptz NOT NULL
);

CREATE INDEX rumour_board_active ON rumour (circuit_id, anchor_key, status, expires_at DESC);
CREATE INDEX rumour_author_circuit ON rumour (author_uuid, circuit_id, created_at DESC);
CREATE INDEX rumour_origin ON rumour (origin_rumour_id) WHERE origin_rumour_id IS NOT NULL;

CREATE TABLE rumour_heard (
    player_uuid uuid        NOT NULL,
    rumour_id   uuid        NOT NULL REFERENCES rumour (id) ON DELETE CASCADE,
    heard_at    timestamptz NOT NULL,
    PRIMARY KEY (player_uuid, rumour_id)
);

CREATE TABLE rumour_memory (
    player_uuid   uuid        NOT NULL,
    rumour_id     uuid        NOT NULL REFERENCES rumour (id) ON DELETE CASCADE,
    remembered_at timestamptz NOT NULL,
    PRIMARY KEY (player_uuid, rumour_id)
);

CREATE INDEX rumour_memory_player ON rumour_memory (player_uuid, remembered_at DESC);

CREATE TABLE rumour_mute (
    player_uuid uuid        PRIMARY KEY,
    muted_by    text        NOT NULL,
    reason      text,
    muted_at    timestamptz NOT NULL,
    expires_at  timestamptz
);
