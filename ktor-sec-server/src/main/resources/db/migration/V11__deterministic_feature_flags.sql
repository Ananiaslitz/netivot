-- Deterministic Feature Flags 2.0: rollout %, salt, stickinessKey, weighted variants, and CEL targeting rules

ALTER TABLE feature_flags
    ADD COLUMN IF NOT EXISTS rollout_percentage INT NOT NULL DEFAULT 100 CHECK (rollout_percentage >= 0 AND rollout_percentage <= 100),
    ADD COLUMN IF NOT EXISTS salt VARCHAR(64) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS stickiness_key VARCHAR(64) NOT NULL DEFAULT 'correlation_id',
    ADD COLUMN IF NOT EXISTS variants_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS rules_json JSONB NOT NULL DEFAULT '[]'::jsonb;
