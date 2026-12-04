package com.u1_2.effect.rma.application.review;

import com.u1_2.effect.config.jwt.AuthUser;
import com.u1_2.effect.global.exception.ApiException;
import com.u1_2.effect.global.exception.CommonErrorCode;
import com.u1_2.effect.global.time.KoreaTime;
import com.u1_2.effect.rma.application.analysis.RmaAnalysisRegistrationService;
import com.u1_2.effect.rma.domain.RmaClaimRepository;
import com.u1_2.effect.rma.domain.RmaErrorCode;
import com.u1_2.effect.rma.domain.analysis.RmaAnalysisRepository;
import com.u1_2.effect.rma.domain.review.SymptomReclassificationRepository;
import com.u1_2.effect.rma.presentation.analysis.dto.RmaAnalysisRegistrationResponse;
import com.u1_2.effect.rma.presentation.review.dto.RmaClassificationResponse;
import com.u1_2.effect.rma.presentation.review.dto.UpdateRmaClassificationRequest;
import com.u1_2.effect.user.application.AuthService;
import com.u1_2.effect.user.application.RoleAccess;
import com.u1_2.effect.user.domain.Role;
import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 품질관리자가 상세 불량 유형을 재분류하면 이력을 남기고 그 유형으로 재분석을 등록함. 원인 판정 뒤에는 바꿀 수 없음.
 */
@Slf4j
@Service
@Profile({"local", "test", "prod"})
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RmaClassificationService {

    private final RmaClaimRepository claimRepository;
    private final RmaAnalysisRepository analysisRepository;
    private final SymptomReclassificationRepository repository;
    private final RmaAnalysisRegistrationService analysisRegistrationService;
    private final AuthService authService;
    private final TransactionTemplate transactionTemplate;
    private final Clock appClock;

    public RmaClassificationResponse find(String rmaId, Role role) {
        RoleAccess.requireMember(role);
        claimRepository.requireExists(rmaId);
        return response(rmaId, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RmaClassificationResponse update(String rmaId, UpdateRmaClassificationRequest request, AuthUser user) {
        RoleAccess.require(user.role(), Role.QUALITY);
        String minorCode = request.minorCode().strip();
        String reason = request.reason().strip();
        var editor = authService.getCurrentUser(user.id());

        // 재분류를 먼저 커밋해야 AI가 재분석에서 새 소분류를 읽음
        transactionTemplate.executeWithoutResult(status -> save(rmaId, minorCode, reason, editor.getId(), editor.getName()));

        RmaAnalysisRegistrationResponse analysis = null;
        try {
            // 재분석은 재분류 시각을 기준 시각으로 보내 AI가 바뀐 소분류로 분석함
            analysis = analysisRegistrationService.register(rmaId, Role.QUALITY, null);
        } catch (RuntimeException e) {
            // 재분류는 저장됐으므로 응답하고, 재분석은 화면의 재분석 버튼으로 다시 등록하게 함
            log.error("재분류 후 재분석 등록 실패 rmaId={}", rmaId, e);
        }
        return response(rmaId, analysis);
    }

    private void save(String rmaId, String minorCode, String reason, long userId, String userName) {
        claimRepository.requireForUpdate(rmaId);
        var input = analysisRepository.findReanalysisInput(rmaId)
                .orElseThrow(() -> new ApiException(RmaErrorCode.RMA_NOT_FOUND));
        if (input.decisionFinalized()) {
            throw new ApiException(RmaErrorCode.CAUSE_ALREADY_DECIDED);
        }
        // 재분석을 등록할 수 있는 접수만 바꿈. 분석 중에 바꾸면 진행 중인 분석이 예전 분류로 끝남
        if (!input.triaged() || (input.intakeState() != null && !"ACCEPTED".equals(input.intakeState()))) {
            throw new ApiException(RmaErrorCode.CLASSIFICATION_NOT_ALLOWED);
        }
        if (analysisRepository.findActiveAnalysis(rmaId).isPresent()) {
            throw new ApiException(RmaErrorCode.ANALYSIS_IN_PROGRESS);
        }
        if (!repository.isSelectable(minorCode)) {
            throw new ApiException(CommonErrorCode.INVALID_INPUT);
        }
        var current = repository.findCurrent(rmaId).filter(row -> row.primaryLabel() != null)
                .orElseThrow(() -> new ApiException(RmaErrorCode.CLASSIFICATION_NOT_ALLOWED));
        if (minorCode.equals(current.primaryLabel())) {
            throw new ApiException(RmaErrorCode.CLASSIFICATION_UNCHANGED);
        }

        OffsetDateTime now = OffsetDateTime.now(appClock);
        repository.reclassify(rmaId, minorCode, userName, KoreaTime.formatPcbTime(now));
        repository.insertHistory(rmaId, current.assessmentId(), current.primaryLabel(), minorCode, reason, userId, now);
    }

    private RmaClassificationResponse response(String rmaId, RmaAnalysisRegistrationResponse analysis) {
        var current = repository.findCurrent(rmaId).orElse(null);
        String primary = current == null ? null : current.primaryLabel();
        String intake = current == null ? null : current.intakeLabel() != null ? current.intakeLabel() : primary;
        var history = repository.findHistory(rmaId).stream()
                .map(h -> new RmaClassificationResponse.History(h.previousCode(), h.previousName(), h.newCode(),
                        h.newName(), h.newMajorName(), h.reason(), h.decidedBy(), KoreaTime.inSeoul(h.decidedAt())))
                .toList();
        return new RmaClassificationResponse(rmaId, primary, intake, history, analysis);
    }
}
