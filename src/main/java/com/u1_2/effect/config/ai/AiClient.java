package com.u1_2.effect.config.ai;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Spring에서 분류·QA·분석·유사 사례를 호출할 때 목업과 실제 FastAPI가 공유하는 계약임.
 */
public interface AiClient {

    Health health();

    Classification classify(ClassifyRequest request);

    Triage triage(String rmaId, String rawText);

    AnalysisRegistration registerAnalysis(AnalysisRequest request);

    Optional<JsonNode> getAnalysis(String analysisId);

    SimilarCases findSimilarCases(String rmaId, int limit);

    boolean refreshCase(CaseRefreshRequest request);

    /** QA가 승인·확인한 원인으로 2차 회신 초안을 만듦. 원인명 없이 범주만 쓴 고객용 문안을 돌려줌. */
    FollowUp followUp(String rmaId, String causeCode);

    /** 에이전트 패널 자유 질의. AI는 대화를 저장하지 않으므로 Spring이 최근 대화와 문맥을 함께 보냄. */
    ChatReply chat(ChatRequest request);

    // ---- 챗봇 계약 (docs/CHAT_AI_API.md). context는 범위별 모양이 달라 JSON으로 둠
    record ChatRequest(String threadId, String audience, ChatScopeRef scope, String message,
                       List<ChatTurn> history, JsonNode context, String page, LocalDate today) {
        /** 화면 조작 정보(page, today)가 없는 질문 */
        public ChatRequest(String threadId, String audience, ChatScopeRef scope, String message,
                           List<ChatTurn> history, JsonNode context) {
            this(threadId, audience, scope, message, history, context, null, null);
        }
    }

    record ChatScopeRef(String type, String id) {
    }

    record ChatTurn(String role, String text) {
    }

    record ChatReply(String status, String intent, String answer, List<ChatEvidence> evidence,
                     List<ChatSuggestion> suggestions, List<String> warnings, String modelVersion,
                     Integer elapsedMs, List<ChatAction> actions) {
        /** 화면 조작이 없는 응답 */
        public ChatReply(String status, String intent, String answer, List<ChatEvidence> evidence,
                         List<ChatSuggestion> suggestions, List<String> warnings, String modelVersion,
                         Integer elapsedMs) {
            this(status, intent, answer, evidence, suggestions, warnings, modelVersion, elapsedMs, List.of());
        }
    }

    /** 화면을 움직이는 지시. type은 navigate(경로 + 쿼리)뿐이고 summary는 화면에 보일 한 줄, auto=false면 버튼 제안 */
    record ChatAction(String type, String path, Map<String, String> query, String summary, Boolean auto) {
        public ChatAction(String type, String path, Map<String, String> query, String summary) {
            this(type, path, query, summary, null);
        }
    }

    record ChatEvidence(String type, String rmaId, String label) {
    }

    record ChatSuggestion(String task, String label) {
    }

    record FollowUp(String customerReply) {
    }

    /**
     * AI 상태. ragStore는 RAG 벡터 저장소(pgvector, memory, unavailable: 사유, not_built),
     * masking은 개인정보 마스킹 "모드/모델 상태"(예: on/loaded, on/missing)이며 확인하지 못하면 unknown.
     */
    record Health(boolean available, String provider, String status, String db, String llm,
                  String ragStore, String masking) {
        /** RAG·마스킹 상태를 확인하지 않는 응답 (목업, AI 미연결) */
        public Health(boolean available, String provider, String status, String db, String llm) {
            this(available, provider, status, db, llm, "unknown", "unknown");
        }
    }

    record CaseRefreshRequest(String rmaId, String analysisId, String decision, OffsetDateTime decidedAt) {
    }

    record SimilarCases(String rmaId, OffsetDateTime asOf, List<SimilarCase> items) {
    }

    record SimilarCase(String rmaId, OffsetDateTime openedAt, LocalDate claimDate, String minorCode, String minorName,
                       String causeCode, String causeName, String processId, String equipmentId, String certainty,
                       Double similarity, String basis, String pastAction, Boolean recurrence, Integer daysToResolve,
                       String snippet, List<CorrectiveAction> correctiveActions) {
    }

    record CorrectiveAction(String category, String description, OffsetDateTime implementedAt) {
    }

    record ClassifyRequest(String rmaId, String rawText, String detectionStage, String reportedPartNo, String customerId) {
    }

    record Classification(String status, String majorName, String minorCode, String minorName,
                          List<String> evidenceSpans, List<String> followUpQuestions) {
    }

    record Triage(int severity, String characteristicId, String characteristicSymbol, String customerIndustry,
                  int repeatSignal, String analysisLevel, boolean needsApproval, List<String> approvalReasons,
                  boolean provisional, String rationale, OffsetDateTime asOf) {
    }

    record AnalysisRegistration(String analysisId, OffsetDateTime createdAt, Integer pollAfterMs, String status) {
        public int pollIntervalMs() {
            return pollAfterMs != null && pollAfterMs > 0 ? pollAfterMs : 1000;
        }

        public String pendingState() {
            return "RUNNING".equals(status) ? "RUNNING" : "QUEUED";
        }
    }

    /**
     * asOf는 분석 기준 시각(PCB 시각 문자열). null이면 AI가 분류·QA 판정을 마친 시각으로 분석함.
     * 품질관리자가 재분류한 건은 재분류 시각을 넣어야 AI가 바뀐 소분류로 분석함.
     */
    record AnalysisRequest(String rmaId, String mode, int topK, boolean includeDrafts,
                           String rawText, long claimedDefectQty, String asOf) {

        public AnalysisRequest(String rmaId, String mode, int topK, boolean includeDrafts,
                               String rawText, long claimedDefectQty) {
            this(rmaId, mode, topK, includeDrafts, rawText, claimedDefectQty, null);
        }
    }
}
