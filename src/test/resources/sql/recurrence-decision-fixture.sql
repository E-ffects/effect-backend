-- 재발 여부 확정과 pcb.recurrence_review 기록 규칙 검증용
CREATE SCHEMA IF NOT EXISTS pcb;

CREATE TABLE pcb.rma_claim (
    rma_id TEXT PRIMARY KEY, customer_id TEXT NOT NULL, cs_status TEXT NOT NULL, qa_status TEXT NOT NULL,
    -- 오늘(테스트 시계 2025-12-31) 이전 접수. 오늘 이후 접수는 조회에서 빠짐
    opened_at TEXT NOT NULL DEFAULT '2025-12-30T09:00:00+09:00'
);
CREATE TABLE pcb.rma_item (rma_item_id TEXT PRIMARY KEY, rma_id TEXT NOT NULL);
CREATE TABLE pcb.corrective_action (corrective_action_id TEXT PRIMARY KEY, cause_code TEXT);
CREATE TABLE pcb.recurrence_review (
    review_id TEXT PRIMARY KEY, rma_item_id TEXT NOT NULL, corrective_action_id TEXT NOT NULL,
    lot_produced_after_action BIGINT NOT NULL, symptom_match BIGINT NOT NULL, cause_match BIGINT NOT NULL,
    verdict TEXT NOT NULL, reviewed_at TEXT NOT NULL
);

INSERT INTO users (id, username, password, name, role, created_at, updated_at)
VALUES (1, 'recurrence-qa', 'unused', '품질 검토자', 'QUALITY', LOCALTIMESTAMP, LOCALTIMESTAMP);

-- RMA-REC: AI 재발, 대책 CA-1(원인 C1), 품목 2개
-- RMA-PRE: AI 조치 전 생산품, 대책 CA-1
-- RMA-OTHER: AI 재발이지만 QA가 다른 원인(C2)을 채택
-- RMA-NOACT: AI가 대책을 못 찾음 (해당 없음)
-- RMA-WAIT: 원인 판정 대기, RMA-NONE: 분석 없음
INSERT INTO pcb.rma_claim (rma_id, customer_id, cs_status, qa_status) VALUES
    ('RMA-REC', 'A01', 'OPEN', 'CAUSE_DECIDED'), ('RMA-PRE', 'A01', 'OPEN', 'CAUSE_DECIDED'),
    ('RMA-OTHER', 'A01', 'OPEN', 'CAUSE_DECIDED'), ('RMA-NOACT', 'A01', 'OPEN', 'CAUSE_DECIDED'),
    ('RMA-WAIT', 'A01', 'OPEN', 'ANALYZING'), ('RMA-NONE', 'A01', 'OPEN', 'RECEIVED');

INSERT INTO pcb.rma_item VALUES
    ('ITEM-REC-1', 'RMA-REC'), ('ITEM-REC-2', 'RMA-REC'), ('ITEM-PRE', 'RMA-PRE'),
    ('ITEM-OTHER', 'RMA-OTHER'), ('ITEM-NOACT', 'RMA-NOACT');

INSERT INTO pcb.corrective_action VALUES ('CA-1', 'C1');

INSERT INTO app.ai_analysis (analysis_id, rma_id, mode, analysis_state, created_at, poll_started_at, result_json) VALUES
    ('ana-rec', 'RMA-REC', 'B', 'SUCCEEDED', '2025-12-30T09:00:00+09:00', '2025-12-30T09:00:00+09:00',
     '{"recurrence_check": {"status": "RECURRENCE", "corrective_action": {"corrective_action_id": "CA-1"},
       "checks": {"produced_after_action": true, "symptom_confirmed": true}}}'),
    ('ana-pre', 'RMA-PRE', 'B', 'SUCCEEDED', '2025-12-30T09:00:00+09:00', '2025-12-30T09:00:00+09:00',
     '{"recurrence_check": {"status": "PRE_ACTION_PRODUCT", "corrective_action": {"corrective_action_id": "CA-1"},
       "checks": {"produced_after_action": false, "symptom_confirmed": true}}}'),
    ('ana-other', 'RMA-OTHER', 'B', 'SUCCEEDED', '2025-12-30T09:00:00+09:00', '2025-12-30T09:00:00+09:00',
     '{"recurrence_check": {"status": "RECURRENCE", "corrective_action": {"corrective_action_id": "CA-1"},
       "checks": {"produced_after_action": true, "symptom_confirmed": true}}}'),
    ('ana-noact', 'RMA-NOACT', 'B', 'PARTIAL', '2025-12-30T09:00:00+09:00', '2025-12-30T09:00:00+09:00',
     '{"recurrence_check": {"status": "NOT_APPLICABLE", "corrective_action": null, "checks": null}}'),
    ('ana-wait', 'RMA-WAIT', 'B', 'SUCCEEDED', '2025-12-30T09:00:00+09:00', '2025-12-30T09:00:00+09:00',
     '{"recurrence_check": {"status": "RECURRENCE", "corrective_action": {"corrective_action_id": "CA-1"},
       "checks": {"produced_after_action": true, "symptom_confirmed": true}}}');

INSERT INTO app.cause_decision (rma_id, analysis_id, approval_status, analysis_level, candidates_json) VALUES
    ('RMA-REC', 'ana-rec', 'APPROVED', 'L3', '[{"cause_code": "C1", "status": "ADOPTED"}]'),
    ('RMA-PRE', 'ana-pre', 'CONFIRMED', 'L2', '[{"cause_code": "C1", "status": "ADOPTED"}]'),
    ('RMA-OTHER', 'ana-other', 'APPROVED', 'L3',
     '[{"cause_code": "C1", "status": "REJECTED"}, {"cause_code": "C2", "status": "ADOPTED"}]'),
    ('RMA-NOACT', 'ana-noact', 'CONFIRMED', 'L1', '[{"cause_code": "C9", "status": "ADOPTED"}]'),
    ('RMA-WAIT', 'ana-wait', 'WAITING', 'L3', NULL);
