-- 새 대책 번호를 기존 데이터셋과 같은 CA-6자리 순번으로 발급함. pcb 스키마는 바꾸지 않고 app에 시퀀스를 둠
CREATE SEQUENCE app.corrective_action_number_seq;

DO $$
BEGIN
    -- pcb 적재 전에도 Flyway를 시작할 수 있어야 함. 적재 전이면 번호는 처음 발급할 때 맞춤
    -- 예전에 UUID로 만든 번호(CA-2e73ac0e-...)는 정규식에 맞지 않아 계산에서 빠짐
    IF to_regclass('pcb.corrective_action') IS NOT NULL THEN
        PERFORM setval('app.corrective_action_number_seq', GREATEST(
            COALESCE((SELECT MAX(SUBSTRING(corrective_action_id FROM 4)::BIGINT)
                      FROM pcb.corrective_action WHERE corrective_action_id ~ '^CA-[0-9]{1,18}$'), 0),
            1));
    END IF;
END
$$;
