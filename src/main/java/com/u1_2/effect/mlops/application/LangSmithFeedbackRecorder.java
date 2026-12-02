package com.u1_2.effect.mlops.application;

import com.u1_2.effect.mlops.domain.LangSmithOutboxRepository;
import com.u1_2.effect.mlops.domain.LangSmithOutboxRepository.AnalysisRun;
import com.u1_2.effect.mlops.domain.LangSmithOutboxRepository.Kind;
import com.u1_2.effect.recurrence.domain.RecurrenceDecision;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * QA 판정을 LangSmith로 보낼 피드백·예제로 만들어 대기 기록에 넣음 (effect-ai docs/mlops.md 6장).
 *
 * <p>판정 저장과 같은 트랜잭션에서 호출됨. 분석에 LangSmith 실행 ID가 없으면(추적 꺼짐) 아무것도 하지 않음.
 * comment에는 코드만 쓰고 고객 원문·고객사명은 넣지 않음.
 */
@Component
@RequiredArgsConstructor
public class LangSmithFeedbackRecorder {

    static final String MISSES_DATASET = "effect-rma-cause-misses";

    private final LangSmithOutboxRepository repository;
    private final JsonMapper jsonMapper;

    /** 원인 승인·확인 때. keptDefault가 null이면(화면이 보내지 않음) qa_kept_default는 보내지 않음 */
    public void recordCause(String analysisId, String adoptedCause, Boolean keptDefault, OffsetDateTime decidedAt) {
        var run = repository.findRun(analysisId).orElse(null);
        if (run == null || run.runId() == null || adoptedCause == null) {
            return;
        }
        List<String> top3 = top3(run);
        boolean top1 = !top3.isEmpty() && top3.getFirst().equals(adoptedCause);
        String comment = "adopted=" + adoptedCause + " ai_top3=" + String.join(",", top3);

        feedback(run, "cause_top1_match", top1, comment, decidedAt);
        feedback(run, "cause_top3_match", top3.contains(adoptedCause), comment, decidedAt);
        if (keptDefault != null) {
            feedback(run, "qa_kept_default", keptDefault, comment, decidedAt);
        }
        if (!top1) {
            missExample(run, adoptedCause, top3, decidedAt);
        }
    }

    /** 재발 판정 확정·변경 때. 판정의 기준이 된 분석의 실행에 붙임 */
    public void recordRecurrence(String analysisId, RecurrenceDecision decision, String aiStatus,
                                 OffsetDateTime decidedAt) {
        var run = repository.findRun(analysisId).orElse(null);
        if (run == null || run.runId() == null || aiStatus == null) {
            return;
        }
        feedback(run, "recurrence_match", decision.agreesWith(aiStatus),
                "qa=" + decision.reviewVerdict() + " ai=" + aiStatus, decidedAt);
    }

    private void feedback(AnalysisRun run, String key, boolean match, String comment, OffsetDateTime now) {
        ObjectNode payload = jsonMapper.createObjectNode().put("score", match ? 1 : 0).put("comment", comment);
        repository.enqueue(run.runId(), Kind.FEEDBACK, key, jsonMapper.writeValueAsString(payload), now);
    }

    /** 원문 없이 RMA ID와 분석 시점만 넣음. AI가 DB에서 같은 시점으로 다시 분석할 수 있음 */
    private void missExample(AnalysisRun run, String adoptedCause, List<String> top3, OffsetDateTime decidedAt) {
        ObjectNode payload = jsonMapper.createObjectNode();
        payload.putObject("inputs").put("rma_id", run.rmaId())
                .put("as_of", run.asOf() == null ? null : run.asOf().toString())
                .put("mode", run.mode() == null ? "B" : run.mode());
        payload.putObject("outputs").put("cause_code", adoptedCause).putNull("recurrence");
        ObjectNode metadata = payload.putObject("metadata");
        metadata.set("model_versions", run.modelVersions() == null ? null : jsonMapper.readTree(run.modelVersions()));
        top3.forEach(metadata.putArray("ai_top3")::add);
        metadata.put("decided_at", decidedAt.toString()).put("analysis_id", run.analysisId());
        repository.enqueue(run.runId(), Kind.EXAMPLE, MISSES_DATASET, jsonMapper.writeValueAsString(payload), decidedAt);
    }

    private List<String> top3(AnalysisRun run) {
        List<String> codes = new ArrayList<>();
        if (run.result() == null) {
            return codes;
        }
        for (JsonNode candidate : jsonMapper.readTree(run.result()).path("cause_candidates")) {
            if (codes.size() == 3) {
                break;
            }
            codes.add(candidate.path("cause_code").asString(""));
        }
        return codes;
    }
}
