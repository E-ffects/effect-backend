package com.u1_2.effect.recurrence.domain;

/**
 * 기준 시각까지 알려진 대책 효과 상태를 만드는 SQL 식.
 *
 * <p>데이터셋의 {@code corrective_action.verification_status}에는 기간 끝(12-31) 최종 판정이 미리 들어 있음.
 * 화면에는 기준 시각 전에 기록된 최신 효과 검증 결과를 보여 줌. 대시보드 시정조치 효과율과 같은 기준.
 * 시행 전이면 IMPLEMENTING, 시행 후 검증 기록이 없으면 MONITORING.
 */
public final class ActionStatusSql {

    private ActionStatusSql() {
    }

    /**
     * @param alias      pcb.corrective_action 별칭
     * @param cutoffParam 기준 시각 파라미터 이름 (콜론 없이)
     */
    public static String asOf(String alias, String cutoffParam) {
        return """
                CASE WHEN %1$s.implemented_at IS NULL OR %1$s.implemented_at::timestamptz >= :%2$s THEN 'IMPLEMENTING'
                     ELSE coalesce((
                         SELECT e.result FROM pcb.effectiveness_check e
                         WHERE e.corrective_action_id = %1$s.corrective_action_id
                           AND e.checked_at::timestamptz < :%2$s
                         ORDER BY e.checked_at::timestamptz DESC, e.check_id DESC
                         LIMIT 1
                     ), 'MONITORING')
                END""".formatted(alias, cutoffParam);
    }
}
