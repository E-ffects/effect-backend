ALTER TABLE app.ai_analysis
    ADD COLUMN IF NOT EXISTS model_versions_json JSONB;
