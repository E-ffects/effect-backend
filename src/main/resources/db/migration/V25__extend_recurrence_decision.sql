-- 재발 여부 확정에 '조치 전 생산품'을 추가하고, AI 제안과 다르게 확정할 때의 근거를 남김
ALTER TABLE app.rma_recurrence_decision DROP CONSTRAINT rma_recurrence_decision_decision_check;
ALTER TABLE app.rma_recurrence_decision ADD CONSTRAINT rma_recurrence_decision_decision_check
    CHECK (decision IN ('RECURRENCE', 'SPREAD_RECURRENCE', 'PRE_ACTION_PRODUCT', 'NEW'));

-- ai_status: 확정할 때 화면에 보인 AI recurrence_check.status (없으면 NULL)
-- reason: AI 제안과 다르게 확정한 사유. 같은 결론이면 NULL일 수 있음
ALTER TABLE app.rma_recurrence_decision
    ADD COLUMN ai_status TEXT,
    ADD COLUMN reason TEXT;
