-- CS가 기록한 회신의 단계(1차 회신·고객 재질의·2차 회신). 고객이 보낸 메시지와 예전 기록은 비워 둠
ALTER TABLE app.communication_meta ADD COLUMN stage TEXT
    CHECK (stage IN ('FIRST_REPLY', 'REQUERY', 'FOLLOW_UP'));

-- 원인 확정(승인·확인) 뒤에 기록한 CS 회신은 2차 회신으로 채움
UPDATE app.communication_meta meta SET stage = 'FOLLOW_UP'
WHERE meta.source IN ('AI_DRAFT', 'AI_DRAFT_EDITED', 'MANUAL')
  AND EXISTS (
      SELECT 1 FROM app.cause_decision d
      WHERE d.rma_id = meta.rma_id AND d.approval_status IN ('APPROVED', 'CONFIRMED')
        AND d.decided_at IS NOT NULL AND d.decided_at <= meta.created_at
  );

-- 원인 확정 전 첫 CS 회신은 1차 회신으로 채움. 그 밖의 예전 기록은 재질의인지 알 수 없어 비워 둠
UPDATE app.communication_meta meta SET stage = 'FIRST_REPLY'
FROM (
    SELECT DISTINCT ON (rma_id) message_id
    FROM app.communication_meta
    WHERE source IN ('AI_DRAFT', 'AI_DRAFT_EDITED', 'MANUAL') AND stage IS NULL
    ORDER BY rma_id, created_at, message_id
) first_reply
WHERE meta.message_id = first_reply.message_id;
