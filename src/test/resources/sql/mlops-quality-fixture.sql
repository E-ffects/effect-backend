-- AI 운영 품질 집계 테스트. 집계가 읽는 열만 둔 pcb 테이블
CREATE SCHEMA IF NOT EXISTS pcb;

CREATE TABLE pcb.rma_item (rma_item_id TEXT PRIMARY KEY, rma_id TEXT NOT NULL);
CREATE TABLE pcb.cause_assessment (cause_assessment_id TEXT PRIMARY KEY, cause_code TEXT NOT NULL);
CREATE TABLE pcb.claim_cause (
    claim_cause_id TEXT PRIMARY KEY, rma_item_id TEXT NOT NULL, cause_assessment_id TEXT NOT NULL, decided_at TEXT
);
CREATE TABLE pcb.recurrence_review (
    review_id TEXT PRIMARY KEY, rma_item_id TEXT, corrective_action_id TEXT, verdict TEXT, reviewed_at TEXT
);

INSERT INTO users (id, username, password, name, role, created_at, updated_at)
VALUES (1, 'mlops-qa', 'unused', '품질 검토자', 'QUALITY', LOCALTIMESTAMP, LOCALTIMESTAMP);

-- 분석 완료 2026-12-01(서울). RMA-1·2는 운영 판정, RMA-3은 pcb 과거 확정, RMA-4 유실, RMA-5 부분 실패·마스킹 경고
INSERT INTO app.ai_analysis (analysis_id, rma_id, mode, analysis_state, result_json, warnings_json, error_json,
                             model_versions_json, created_at, completed_at) VALUES
('AN-1', 'RMA-1', 'B', 'SUCCEEDED',
 '{"cause_candidates":[{"cause_code":"C1"},{"cause_code":"C2"},{"cause_code":"C3"},{"cause_code":"C9"}]}',
 '[]', NULL, '{"cause_ranker":"cause-lr-v6"}', '2026-12-01T09:00:00+09:00', '2026-12-01T10:00:00+09:00'),
('AN-2', 'RMA-2', 'B', 'SUCCEEDED',
 '{"cause_candidates":[{"cause_code":"C1"},{"cause_code":"C2"},{"cause_code":"C3"}]}',
 '[]', NULL, '{"cause_ranker":"cause-lr-v6"}', '2026-12-01T09:00:00+09:00', '2026-12-01T10:00:00+09:00'),
('AN-3', 'RMA-3', 'B', 'SUCCEEDED',
 '{"cause_candidates":[{"cause_code":"C4"},{"cause_code":"C5"},{"cause_code":"C6"}]}',
 '[]', NULL, '{"cause_ranker":"cause-lr-v6"}', '2026-12-01T09:00:00+09:00', '2026-12-01T10:00:00+09:00'),
('AN-4', 'RMA-4', 'B', 'FAILED', NULL, '[]', '{"code":"ANALYSIS_LOST"}',
 '{"cause_ranker":"cause-lr-v6"}', '2026-12-01T09:00:00+09:00', '2026-12-01T10:00:00+09:00'),
('AN-5', 'RMA-5', 'B', 'PARTIAL',
 '{"cause_candidates":[{"cause_code":"C1"}],"recurrence_check":{"status":"RECURRENCE"}}',
 '["MASKING_UNAVAILABLE"]', NULL, '{"cause_ranker":"cause-lr-v6"}',
 '2026-12-01T09:00:00+09:00', '2026-12-01T10:00:00+09:00'),
-- 아직 돌고 있는 분석은 세지 않음
('AN-6', 'RMA-6', 'B', 'RUNNING', NULL, NULL, NULL, NULL, '2026-12-01T09:00:00+09:00', NULL);

-- 판정 2026-12-02. RMA-1은 미리 골라 둔 1순위를 그대로 승인, RMA-2는 QA가 2순위로 바꿈
INSERT INTO app.cause_decision (rma_id, analysis_id, approval_status, analysis_level, candidates_json, decided_at,
                                kept_default) VALUES
('RMA-1', 'AN-1', 'APPROVED', 'L3',
 '[{"cause_code":"C1","status":"ADOPTED"},{"cause_code":"C2","status":"REJECTED"}]',
 '2026-12-02T11:00:00+09:00', true),
('RMA-2', 'AN-2', 'CONFIRMED', 'L2',
 '[{"cause_code":"C1","status":"REJECTED"},{"cause_code":"C2","status":"ADOPTED"}]',
 '2026-12-02T11:00:00+09:00', false);

-- 재발 판정 2026-12-02: 일치(신규=대상 아님), 불일치, 보류(AI 원인 재검토)
INSERT INTO app.rma_recurrence_decision (rma_id, decision, decided_by, decided_by_name, decided_at, ai_status) VALUES
('RMA-1', 'NEW', 1, '품질 검토자', '2026-12-02T12:00:00+09:00', 'NOT_APPLICABLE'),
('RMA-2', 'SPREAD_RECURRENCE', 1, '품질 검토자', '2026-12-02T12:00:00+09:00', 'PRE_ACTION_PRODUCT'),
('RMA-3', 'RECURRENCE', 1, '품질 검토자', '2026-12-02T12:00:00+09:00', 'PENDING_CAUSE_REVIEW');

-- pcb 과거 기록: RMA-3 확정 원인 C5, RMA-5 재발 판정 RECURRENCE. RMA-1의 확정 원인은 운영 판정이 있어 제외돼야 함
INSERT INTO pcb.rma_item VALUES ('IT-1', 'RMA-1'), ('IT-3', 'RMA-3'), ('IT-5', 'RMA-5');
INSERT INTO pcb.cause_assessment VALUES ('CA-1', 'C1'), ('CA-5', 'C5');
INSERT INTO pcb.claim_cause VALUES ('CC-1', 'IT-1', 'CA-1', NULL), ('CC-3', 'IT-3', 'CA-5', '2026-11-30 10:00:00');
INSERT INTO pcb.recurrence_review VALUES ('RV-5', 'IT-5', 'CA-X', 'RECURRENCE', '2026-11-30 10:00:00');
