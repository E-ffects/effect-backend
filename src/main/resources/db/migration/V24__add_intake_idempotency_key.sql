-- 멱등 키를 Spring 접수 기록에 두고 유니크 인덱스로 같은 사용자의 중복 접수를 막음
ALTER TABLE app.intake ADD COLUMN idempotency_key TEXT;

DO $$
BEGIN
    -- pcb 적재 전에도 Flyway를 시작할 수 있어야 함
    IF to_regclass('pcb.rma_claim') IS NOT NULL THEN
        UPDATE app.intake i SET idempotency_key = c.idempotency_key
        FROM pcb.rma_claim c WHERE c.rma_id = i.rma_id;
    END IF;
END
$$;

CREATE UNIQUE INDEX ux_intake_idempotency ON app.intake (created_by, idempotency_key);
