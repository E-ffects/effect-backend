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
 * 재발 여부 최초 확정. 흐름은 확정 가능 여부 확인 → 판정 저장 → recurrence_review 기록 순서이고 한 트랜잭션으로 묶임.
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
        // 원인 판정과 같은 접수 잠금을 써서 확인한 원인 판정이 저장 전에 바뀌지 않게 함
        claims.requireForUpdate(rmaId);

        // 같은 값의 재요청은 원래 판정자·시간을 돌려주고 다른 값은 거절함 (화면 재시도 대비)
        var existing = decisions.find(rmaId);
        if (existing.isPresent()) {
            return respond(rmaId, existing.get(), decision);
        }

        Snapshot analysis = analyses.findLatest(rmaId, true).orElse(null);
        AiRecurrenceCheck check = requireDecidable(analysis);
        String reason = StringUtils.hasText(request.reason()) ? request.reason().strip() : null;
        // AI 제안과 다른 결론은 나중에 근거를 확인할 수 있게 사유를 받음
        if (!decision.agreesWith(check.status()) && reason == null) {
            throw new ApiException(RecurrenceErrorCode.RECURRENCE_REASON_REQUIRED);
        }

        var reviewer = users.findByIdOrThrow(user.id(), AuthErrorCode.INVALID_TOKEN);
        OffsetDateTime now = OffsetDateTime.now(appClock);
        boolean inserted = decisions.insert(new NewDecision(rmaId, decision, reviewer.getId(), reviewer.getName(), now,
                check.status(), reason));
        if (inserted) {
            reviewRecorder.record(rmaId, decision, check, analysis.adoptedCauseCode(), now);
        }
        var saved = decisions.find(rmaId).orElseThrow(() -> new ApiException(CommonErrorCode.INTERNAL_ERROR));
        return respond(rmaId, saved, decision);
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

    private RecurrenceDecisionResponse respond(String rmaId, Decision saved, RecurrenceDecision requested) {
        if (saved.decision() != requested) {
            throw new ApiException(RecurrenceErrorCode.RECURRENCE_ALREADY_DECIDED);
        }
        return new RecurrenceDecisionResponse(rmaId, saved.decision(), saved.decidedBy(),
                KoreaTime.inSeoul(saved.decidedAt()));
    }
}
