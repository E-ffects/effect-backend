-- 접수 번호를 MAX()+1 대신 시퀀스로 발급해 전역 잠금 없이 동시에 접수함. RMA와 품목 번호가 같은 값을 씀
CREATE SEQUENCE app.rma_number_seq;

DO $$
BEGIN
    -- pcb 적재 전에도 Flyway를 시작할 수 있어야 함. 적재 전이면 번호는 처음 발급할 때 맞춤
    IF to_regclass('pcb.rma_claim') IS NOT NULL AND to_regclass('pcb.rma_item') IS NOT NULL THEN
        PERFORM setval('app.rma_number_seq', GREATEST(
            COALESCE((SELECT MAX(SUBSTRING(rma_id FROM 5)::BIGINT)
                      FROM pcb.rma_claim WHERE rma_id ~ '^RMA-[0-9]+$'), 0),
            COALESCE((SELECT MAX(SUBSTRING(rma_item_id FROM 6)::BIGINT)
                      FROM pcb.rma_item WHERE rma_item_id ~ '^ITEM-[0-9]+$'), 0),
            1));
    END IF;
END
$$;
