package com.u1_2.effect.recurrence.application;

import com.u1_2.effect.config.jwt.AuthUser;
import com.u1_2.effect.global.exception.ApiException;
import com.u1_2.effect.global.exception.AuthErrorCode;
import com.u1_2.effect.global.exception.CommonErrorCode;
import com.u1_2.effect.global.time.KoreaTime;
import com.u1_2.effect.recurrence.domain.AiRecurrenceCheck;
import com.u1_2.effect.recurrence.domain.RecurrenceDecision;
import com.u1_2.effect.recurrence.domain.RecurrenceDecisionRepository;
import com.u1_2.effect.recurrence.domain.RecurrenceDecisionRepository.Decision;
import com.u1_2.effect.recurrence.domain.RecurrenceDecisionRepository.NewDecision;
import com.u1_2.effect.recurrence.domain.RecurrenceErrorCode;
import com.u1_2.effect.recurrence.presentation.dto.DecideRecurrenceRequest;
import com.u1_2.effect.recurrence.presentation.dto.RecurrenceDecisionResponse;
import com.u1_2.effect.rma.domain.RmaClaimRepository;
import com.u1_2.effect.rma.domain.analysis.AnalysisResultStates;
import com.u1_2.effect.rma.domain.analysis.RmaAnalysisRepository;
import com.u1_2.effect.rma.domain.analysis.RmaAnalysisRepository.Snapshot;
import com.u1_2.effect.user.application.RoleAccess;
import com.u1_2.effect.user.domain.Role;
import com.u1_2.effect.user.domain.UserRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * 재발 여부 확정과 변경. 흐름은 확정 가능 여부 확인 → 사유 확인 → 판정 저장 → recurrence_review 기록 순서이고
 * 한 트랜잭션으로 묶임.
 *
 * <ul>
 *   <li>같은 값을 다시 보내면 저장된 판정을 그대로 돌려줌 (화면 재시도 대비)</li>
 *   <li>다른 값을 보내면 변경으로 받음. 변경은 항상 사유가 필요하고, recurrence_review에는 덮어쓰지 않고 새 행을 추가함.
 *       AI와 대시보드는 (품목, 대책)별 가장 늦은 행만 보므로 신규로 바꾸면 NOT_RECURRENCE가 최신 판정이 됨</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RecurrenceDecisionService {

    /** 원인 판정이 이 상태일 때만 재발 여부를 확정함. 화면도 같은 조건에서만 확정 카드를 보여줌 */
    private static final Set<String> CAUSE_DECIDED = Set.of("APPROVED", "CONFIRMED");

    private final RecurrenceDecisionRepository decisions;
    private final RecurrenceReviewRecorder reviewRecorder;
    private final RmaClaimRepository claims;
    private final RmaAnalysisRepository analyses;
    private final UserRepository users;
    private final JsonMapper jsonMapper;
    private final Clock appClock;

    @Transactional
    public RecurrenceDecisionResponse decide(String rmaId, DecideRecurrenceRequest request, AuthUser user) {
        RoleAccess.require(user.role(), Role.QUALITY);
        RecurrenceDecision decision = request.decision();
        // 원인 판정과 같은 접수 잠금을 써서 확인한 원인 판정이 저장 전에 바뀌지 않게 하고, 동시 변경을 한 줄로 세움
        claims.requireForUpdate(rmaId);

        var existing = decisions.find(rmaId);
        if (existing.isPresent() && existing.get().decision() == decision) {
            return respond(rmaId, existing.get());
        }

        Snapshot analysis = analyses.findLatest(rmaId, true).orElse(null);
        AiRecurrenceCheck check = requireDecidable(analysis);
        String reason = StringUtils.hasText(request.reason()) ? request.reason().strip() : null;
        // AI 제안과 다른 결론이나 이미 확정한 값을 바꾸는 경우는 나중에 근거를 확인할 수 있게 사유를 받음
        boolean changing = existing.isPresent();
        if (reason == null && (changing || !decision.agreesWith(check.status()))) {
            throw new ApiException(RecurrenceErrorCode.RECURRENCE_REASON_REQUIRED);
        }

        var reviewer = users.findByIdOrThrow(user.id(), AuthErrorCode.INVALID_TOKEN);
        OffsetDateTime now = OffsetDateTime.now(appClock);
        var row = new NewDecision(rmaId, decision, reviewer.getId(), reviewer.getName(), now, check.status(), reason);
        boolean saved;
        if (changing) {
            decisions.change(row, existing.get().decision());
            saved = true;
        } else {
            saved = decisions.insert(row);
        }
        if (saved) {
            reviewRecorder.record(rmaId, decision, check, analysis.adoptedCauseCode(), now);
        }
        var current = decisions.find(rmaId).orElseThrow(() -> new ApiException(CommonErrorCode.INTERNAL_ERROR));
        return respond(rmaId, current);
    }

    /** 원인이 승인·확인됐고 AI 재발 검토 결과가 있어야 확정할 수 있음 */
    private AiRecurrenceCheck requireDecidable(Snapshot analysis) {
        if (analysis == null || !AnalysisResultStates.hasResult(analysis.analysisState())
                || !CAUSE_DECIDED.contains(analysis.approvalStatus()) || analysis.result() == null) {
            throw new ApiException(RecurrenceErrorCode.RECURRENCE_NOT_DECIDABLE);
        }
        AiRecurrenceCheck check = AiRecurrenceCheck.from(jsonMapper.readTree(analysis.result()));
        if (check == null) {
            throw new ApiException(RecurrenceErrorCode.RECURRENCE_NOT_DECIDABLE);
        }
        return check;
    }

    private RecurrenceDecisionResponse respond(String rmaId, Decision saved) {
        return new RecurrenceDecisionResponse(rmaId, saved.decision(), saved.decidedBy(),
                KoreaTime.inSeoul(saved.decidedAt()));
    }
}
