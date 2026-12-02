package com.u1_2.effect.rma.domain;

import com.u1_2.effect.global.exception.ApiException;
import com.u1_2.effect.global.time.DataCutoff;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class RmaClaimRepository {

    /** 오늘까지 접수된 RMA만 있는 것으로 봄. 데이터셋의 오늘 이후 날짜 접수는 아직 없는 접수로 취급 ({@link DataCutoff}) */
    public static final String KNOWN = "CAST(opened_at AS timestamptz) < :" + DataCutoff.PARAM;

    private final JdbcClient jdbcClient;
    private final DataCutoff dataCutoff;

    public boolean exists(String rmaId) {
        return jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM pcb.rma_claim WHERE rma_id = :rmaId AND " + KNOWN + ")")
                .param("rmaId", rmaId).param(DataCutoff.PARAM, dataCutoff.endOfToday()).query(Boolean.class).single();
    }

    public Set<String> existingIds(Collection<String> rmaIds) {
        if (rmaIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbcClient.sql("SELECT rma_id FROM pcb.rma_claim WHERE rma_id IN (:ids) AND " + KNOWN)
                .param("ids", rmaIds).param(DataCutoff.PARAM, dataCutoff.endOfToday()).query(String.class).list());
    }

    public void requireExists(String rmaId) {
        if (!exists(rmaId)) {
            throw new ApiException(RmaErrorCode.RMA_NOT_FOUND);
        }
    }

    public Optional<ClaimStatus> findForUpdate(String rmaId) {
        // QA와 CS가 같은 접수를 바꿀 때 같은 행을 잠가 판정·실행 순서를 맞춤
        return jdbcClient.sql("""
                SELECT customer_id, cs_status, qa_status FROM pcb.rma_claim WHERE rma_id = :rmaId AND %s FOR UPDATE
                """.formatted(KNOWN)).param("rmaId", rmaId).param(DataCutoff.PARAM, dataCutoff.endOfToday())
                .query(ClaimStatus.class).optional();
    }

    public ClaimStatus requireForUpdate(String rmaId) {
        return findForUpdate(rmaId).orElseThrow(() -> new ApiException(RmaErrorCode.RMA_NOT_FOUND));
    }

    public void updateQaStatus(String rmaId, String status) {
        jdbcClient.sql("UPDATE pcb.rma_claim SET qa_status = :status WHERE rma_id = :rmaId")
                .param("rmaId", rmaId).param("status", status).update();
    }

    public void updateCsStatus(String rmaId, String status) {
        jdbcClient.sql("UPDATE pcb.rma_claim SET cs_status = :status WHERE rma_id = :rmaId")
                .param("rmaId", rmaId).param("status", status).update();
    }

    public record ClaimStatus(String customerId, String csStatus, String qaStatus) {
    }
}
