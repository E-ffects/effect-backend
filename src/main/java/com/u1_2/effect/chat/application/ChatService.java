package com.u1_2.effect.chat.application;

import com.u1_2.effect.alert.application.AlertService;
import com.u1_2.effect.alert.presentation.dto.GetAlertsRequest;
import com.u1_2.effect.chat.application.ChatThreadService.Answer;
import com.u1_2.effect.dashboard.application.DashboardService;
import com.u1_2.effect.dashboard.application.QualityDashboardService;
import com.u1_2.effect.dashboard.presentation.dto.GetDashboardRequest;
import com.u1_2.effect.pattern.application.PatternService;
import com.u1_2.effect.pattern.presentation.dto.GetPatternListRequest;
import com.u1_2.effect.chat.application.context.ChatContextProvider;
import com.u1_2.effect.chat.domain.ChatErrorCode;
import com.u1_2.effect.chat.domain.ChatScope;
import com.u1_2.effect.chat.domain.ChatScopeType;
import com.u1_2.effect.chat.presentation.dto.ChatRequest;
import com.u1_2.effect.chat.presentation.dto.ChatResponse;
import com.u1_2.effect.chat.presentation.dto.ChatResponse.Evidence;
import com.u1_2.effect.chat.presentation.dto.ChatResponse.Suggestion;
import com.u1_2.effect.chat.presentation.dto.ChatThreadResponse;
import com.u1_2.effect.config.ai.AiClient;
import com.u1_2.effect.config.ai.AiClient.ChatReply;
import com.u1_2.effect.config.ai.AiClient.ChatScopeRef;
import com.u1_2.effect.config.ai.AiClient.ChatTurn;
import com.u1_2.effect.config.ai.AiUnavailableException;
import com.u1_2.effect.config.jwt.AuthUser;
import com.u1_2.effect.global.exception.ApiException;
import com.u1_2.effect.global.exception.CommonErrorCode;
import com.u1_2.effect.global.time.KoreaTime;
import com.u1_2.effect.user.application.RoleAccess;
import com.u1_2.effect.user.domain.Role;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 에이전트 패널 채팅. 문맥 준비 → AI 호출 → 저장 순서이고 AI를 기다리는 동안 DB 연결을 잡지 않음.
 * 상태는 모두 DB·Redis에 있어 Spring 인스턴스를 여러 개로 늘려도 같은 대화를 이어 감.
 */
@Slf4j
@Service
public class ChatService {

    // CS 화면에는 원인·설비 근거를 보이지 않음. AI도 거르지만 Spring에서 한 번 더 막음
    private static final Set<String> CS_EVIDENCE = Set.of("SIMILAR_CASE", "RMA");

    private final Map<ChatScopeType, ChatContextProvider> providers = new EnumMap<>(ChatScopeType.class);
    private final ChatThreadService threads;
    private final ChatRateLimiter rateLimiter;
    private final ObjectProvider<AiClient> aiClients;
    private final AlertService alertService;
    private final PatternService patternService;
    private final QualityDashboardService qualityDashboardService;
    private final DashboardService dashboardService;
    private final JsonMapper jsonMapper;
    private final Clock appClock;
    private final int historySize;

    public ChatService(List<ChatContextProvider> providers, ChatThreadService threads, ChatRateLimiter rateLimiter,
                       ObjectProvider<AiClient> aiClients, AlertService alertService, PatternService patternService,
                       QualityDashboardService qualityDashboardService, DashboardService dashboardService,
                       JsonMapper jsonMapper, Clock appClock,
                       @Value("${app.chat.history-size:10}") int historySize) {
        providers.forEach(provider -> this.providers.put(provider.type(), provider));
        this.threads = threads;
        this.rateLimiter = rateLimiter;
        this.aiClients = aiClients;
        this.alertService = alertService;
        this.patternService = patternService;
        this.qualityDashboardService = qualityDashboardService;
        this.dashboardService = dashboardService;
        this.jsonMapper = jsonMapper;
        this.appClock = appClock;
        this.historySize = historySize;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ChatResponse chat(ChatRequest request, AuthUser user) {
        RoleAccess.requireMember(user.role());
        if (!rateLimiter.tryAcquire(user.id())) {
            throw new ApiException(ChatErrorCode.CHAT_RATE_LIMITED);
        }
        var scope = request.scope().toScope();
        var askedAt = OffsetDateTime.now(appClock);
        // 권한·존재 확인이 먼저라 없는 RMA나 권한 없는 패턴으로는 대화가 만들어지지 않음
        var context = enrichContext(providers.get(scope.type()).load(scope, user.role()), scope.type(), request.message(), user);

        boolean newThread = request.threadId() == null;
        UUID threadId = newThread ? UUID.randomUUID() : request.threadId();
        List<ChatTurn> history = newThread ? List.of() : threads.history(threadId, user.id(), scope, historySize);

        AiClient aiClient = aiClients.getIfAvailable();
        if (aiClient == null) {
            throw new AiUnavailableException();
        }
        ChatReply reply = aiClient.chat(new AiClient.ChatRequest(threadId.toString(), user.role().name(),
                new ChatScopeRef(scope.type().name(), scope.externalId()), request.message(), history, context,
                // 화면이 기준일을 보내지 않아도 AI가 데이터셋 기본 날짜 대신 서버 기준 서울 날짜를 쓰게 함
                request.page(), request.today() != null ? request.today() : KoreaTime.today(appClock)));

        var answer = answer(reply, user.role());
        var answeredAt = OffsetDateTime.now(appClock);
        threads.saveExchange(user.id(), scope, threadId, newThread, request.message(), answer, askedAt, answeredAt);
        logReply(user, scope, threadId, reply);
        return new ChatResponse(threadId, answer.status(), answer.text(), answer.evidence(), answer.suggestions(),
                KoreaTime.inSeoul(answeredAt), answer.actions());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<ChatThreadResponse> openThread(ChatScopeType type, String scopeId, AuthUser user) {
        RoleAccess.requireMember(user.role());
        if (type.requiresId() && (scopeId == null || scopeId.isBlank())) {
            throw new ApiException(CommonErrorCode.INVALID_INPUT);
        }
        return threads.findOpen(user.id(), type, ChatScope.of(type, scopeId, null, null).id());
    }

    /**
     * GENERAL 범위에서는 어떤 자연어 표현("뭐 떴어?", "오늘 할 일 뭐야?", "알림 보자" 등)에도 답할 수 있도록
     * 역할별 실시간 워크스페이스 요약(알림·불량 패턴·대시보드 KPI)을 항상 문맥에 첨부한다.
     * RMA·PATTERN 범위에서는 관련 키워드가 있을 때만 추가로 첨부해 기존 상세 문맥을 방해하지 않는다.
     */
    private JsonNode enrichContext(JsonNode context, ChatScopeType scopeType, String message, AuthUser user) {
        boolean isGeneral = scopeType == ChatScopeType.GENERAL;
        String m = message == null ? "" : message.toLowerCase();
        boolean wantAlerts = user.role() == Role.QUALITY && (isGeneral || isAlertQuery(m));
        boolean wantPatterns = user.role() == Role.QUALITY && (isGeneral || isPatternQuery(m));
        boolean wantDashboard = isGeneral || isDashboardQuery(m);
        if (!wantAlerts && !wantPatterns && !wantDashboard) {
            return context;
        }
        var root = context instanceof ObjectNode obj ? obj.deepCopy() : jsonMapper.createObjectNode();
        if (wantAlerts) {
            attachAlerts(root, user);
        }
        if (wantPatterns) {
            attachPatterns(root, user);
        }
        if (wantDashboard) {
            attachDashboard(root, user);
        }
        return root;
    }

    private void attachAlerts(ObjectNode root, AuthUser user) {
        try {
            var res = alertService.list(new GetAlertsRequest(null, 20, null, false), user);
            var alertNode = jsonMapper.createObjectNode();
            alertNode.put("unread", res.unread());
            alertNode.put("starred_count", res.starredCount());
            var byType = jsonMapper.createObjectNode();
            res.unreadByType().forEach((k, v) -> {
                if (v != null && v > 0) {
                    byType.put(k, v);
                }
            });
            alertNode.set("unread_by_type", byType);
            var recent = jsonMapper.createArrayNode();
            res.items().stream().filter(i -> !i.read()).limit(5).forEach(i -> {
                var item = jsonMapper.createObjectNode();
                item.put("type", i.type());
                if (i.rmaId() != null) item.put("rma_id", i.rmaId());
                if (i.targetLabel() != null) item.put("target_label", i.targetLabel());
                if (i.reason() != null) item.put("reason", i.reason());
                if (i.checkItems() != null) item.put("check_items", i.checkItems());
                if (i.createdAt() != null) item.put("created_at", i.createdAt().toString());
                recent.add(item);
            });
            alertNode.set("recent_unread", recent);
            root.set("alerts", alertNode);
        } catch (Exception e) {
            log.warn("failed to attach alerts to chat context for user={}", user.id(), e);
        }
    }

    private void attachPatterns(ObjectNode root, AuthUser user) {
        try {
            var res = patternService.list(new GetPatternListRequest(null, null, null, 0, 20), user.role());
            var node = jsonMapper.createObjectNode();
            node.put("period", res.period().from() + "~" + res.period().to());
            node.put("total", res.total());
            var topPatterns = jsonMapper.createArrayNode();
            res.patterns().stream()
                    .sorted(java.util.Comparator.comparingLong(com.u1_2.effect.pattern.presentation.dto.PatternListResponse.Pattern::count).reversed())
                    .limit(5)
                    .forEach(p -> {
                        var item = jsonMapper.createObjectNode();
                        item.put("pattern_id", p.patternId());
                        if (p.title() != null) item.put("title", p.title());
                        if (p.product() != null) item.put("product", p.product());
                        if (p.defectType() != null) item.put("defect_type", p.defectType());
                        item.put("count", p.count());
                        if (p.primaryCause() != null) item.put("primary_cause", p.primaryCause());
                        if (p.status() != null) item.put("status", p.status());
                        topPatterns.add(item);
                    });
            node.set("top_patterns", topPatterns);
            var topCauses = jsonMapper.createArrayNode();
            res.causes().stream().limit(5).forEach(c -> {
                var item = jsonMapper.createObjectNode();
                item.put("cause", c.cause());
                item.put("count", c.count());
                topCauses.add(item);
            });
            node.set("top_causes", topCauses);
            root.set("patterns", node);
        } catch (Exception e) {
            log.warn("failed to attach patterns to chat context for user={}", user.id(), e);
        }
    }

    private void attachDashboard(ObjectNode root, AuthUser user) {
        try {
            var node = jsonMapper.createObjectNode();
            if (user.role() == Role.QUALITY) {
                var res = qualityDashboardService.get(new GetDashboardRequest(null, null), user.role());
                node.put("period", res.period().from() + "~" + res.period().to());
                node.put("received", res.kpis().totalRma().value());
                node.put("repeats_count", res.kpis().repeatPatterns().value());
                node.put("recurrence_suspected", res.kpis().recurrenceSuspected().value());
                if (res.kpis().causeConfirmRate().value() != null) {
                    node.put("confirmed_rate_pct", res.kpis().causeConfirmRate().value());
                }
                var defects = jsonMapper.createArrayNode();
                res.defectTop5().stream().limit(5).forEach(d -> {
                    var item = jsonMapper.createObjectNode();
                    item.put("defect_type", d.defectType());
                    item.put("count", d.count());
                    defects.add(item);
                });
                node.set("defects", defects);
            } else {
                var res = dashboardService.getCs(new GetDashboardRequest(null, null), user.role());
                node.put("period", res.period().from() + "~" + res.period().to());
                node.put("received", res.kpis().receivedCount());
                node.put("pending", res.kpis().pendingCount());
                node.put("closed", res.kpis().closedCount());
                node.put("estimated_loss_krw", res.kpis().estimatedLossKrw());
            }
            root.set("dashboard", node);
        } catch (Exception e) {
            log.warn("failed to attach dashboard to chat context for user={}", user.id(), e);
        }
    }

    private static boolean isAlertQuery(String m) {
        return m.contains("알림") || m.contains("미확인") || m.contains("급증") || m.contains("알람");
    }

    private static boolean isPatternQuery(String m) {
        return m.contains("패턴") || m.contains("가장 많") || m.contains("제일 많") || m.contains("최다")
                || m.contains("많이 발생") || m.contains("반복 불량") || m.contains("상위 불량");
    }

    private static boolean isDashboardQuery(String m) {
        return m.contains("대시보드") || m.contains("현황") || m.contains("kpi") || m.contains("통계")
                || m.contains("몇 건") || m.contains("접수 건수") || m.contains("전체 요약");
    }

    /** warnings(LLM 실패, 근거 없는 수치 차단, RAG 미준비)는 화면에 안 보이고 로그로만 확인함 */
    private void logReply(AuthUser user, ChatScope scope, UUID threadId, ChatReply reply) {
        var warnings = Optional.ofNullable(reply.warnings()).orElse(List.of());
        Object[] args = {user.id(), scope.type(), scope.id(), threadId, reply.status(), reply.intent(),
                reply.modelVersion(), reply.elapsedMs(), warnings};
        String format = "chat answered. user={}, scope={}:{}, thread={}, status={}, intent={}, model={}, "
                + "elapsed_ms={}, warnings={}";
        if (warnings.isEmpty()) {
            log.info(format, args);
        } else {
            log.warn(format, args);
        }
    }

    private Answer answer(ChatReply reply, Role role) {
        var evidence = Optional.ofNullable(reply.evidence()).orElse(List.of()).stream().filter(Objects::nonNull)
                .filter(e -> role == Role.QUALITY || CS_EVIDENCE.contains(e.type()))
                .limit(5).map(e -> new Evidence(e.type(), e.rmaId(), e.label())).toList();
        var suggestions = Optional.ofNullable(reply.suggestions()).orElse(List.of()).stream().filter(Objects::nonNull)
                .map(s -> new Suggestion(s.task(), s.label())).toList();
        var actions = ChatActionPolicy.allowed(reply.actions(), role);
        return new Answer(reply.answer(), reply.status(), evidence, suggestions, reply.modelVersion(), actions);
    }
}
