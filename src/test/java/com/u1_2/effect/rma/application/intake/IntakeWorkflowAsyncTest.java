package com.u1_2.effect.rma.application.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.u1_2.effect.config.ai.AiClient;
import com.u1_2.effect.config.jwt.AuthUser;
import com.u1_2.effect.rma.application.analysis.RmaAnalysisRegistrationService;
import com.u1_2.effect.rma.application.intake.IntakeRegistrationService.RegistrationResult;
import com.u1_2.effect.rma.domain.communication.RmaCommunicationRepository;
import com.u1_2.effect.rma.domain.intake.RmaIntakeWorkflowRepository;
import com.u1_2.effect.rma.presentation.intake.dto.RmaIntakeResponse;
import com.u1_2.effect.user.domain.Role;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class IntakeWorkflowAsyncTest {

    private final IntakeRegistrationService registrationService = mock(IntakeRegistrationService.class);
    private final RmaIntakeWorkflowRepository repository = mock(RmaIntakeWorkflowRepository.class);
    private final IntakeWorkflowStateService stateService = mock(IntakeWorkflowStateService.class);
    private final IntakeResponseQuery responseQuery = mock(IntakeResponseQuery.class);
    private final AiClient aiClient = mock(AiClient.class);
    private final List<Runnable> queued = new ArrayList<>();

    private final IntakeTaskRunner capturingRunner = new IntakeTaskRunner(false) {
        @Override
        public void run(Runnable task) {
            queued.add(task);
        }
    };

    private final IntakeWorkflowService service = new IntakeWorkflowService(registrationService, repository,
            mock(RmaCommunicationRepository.class), stateService, responseQuery, aiClient,
            mock(RmaAnalysisRegistrationService.class), capturingRunner);

    @Test
    void 신규_접수는_AI_분류를_기다리지_않고_처리_중_상태로_응답한다() {
        var processing = new RmaIntakeResponse("RMA-1", "PROCESSING", "OPEN", "RECEIVED",
                null, null, List.of(), null, List.of(), null);
        when(registrationService.register(any(), any(), eq("key"))).thenReturn(new RegistrationResult("RMA-1", true));
        when(responseQuery.find("RMA-1")).thenReturn(processing);

        var response = service.create(null, new AuthUser(7L, Role.CS), "key");

        assertThat(response.intakeState()).isEqualTo("PROCESSING");
        assertThat(queued).hasSize(1);
        verify(aiClient, never()).classify(any());

        // 뒤에서 실행되는 작업이 분류를 이어감
        when(repository.findInput("RMA-1")).thenReturn(new RmaIntakeWorkflowRepository.Input(
                "RMA-1", "ITEM-1", "원문", "ICT", "P/N", "CUST"));
        queued.getFirst().run();
        verify(aiClient).classify(any());
    }

    @Test
    void 이미_있는_접수를_다시_보내면_AI_처리를_새로_시작하지_않는다() {
        when(registrationService.register(any(), any(), eq("key"))).thenReturn(new RegistrationResult("RMA-1", false));

        service.create(null, new AuthUser(7L, Role.CS), "key");

        assertThat(queued).isEmpty();
    }

    @Test
    void 뒤에서_실행하는_작업에도_요청_ID가_이어진다() throws Exception {
        var runner = new IntakeTaskRunner(true);
        var seen = new AtomicReference<String>();
        var thread = new AtomicReference<String>();
        var done = new CountDownLatch(1);
        MDC.put("request_id", "req-1");
        try {
            runner.run(() -> {
                seen.set(MDC.get("request_id"));
                thread.set(Thread.currentThread().getName());
                done.countDown();
            });
        } finally {
            MDC.remove("request_id");
            runner.shutdown();
        }

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(seen.get()).isEqualTo("req-1");
        assertThat(thread.get()).startsWith("intake-");
    }
}
