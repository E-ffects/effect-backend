package com.u1_2.effect.config.ai;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.u1_2.effect.config.ai.AiClient.CaseRefreshRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class CaseSourceRefreshListenerTest {

    @Test
    @SuppressWarnings("unchecked")
    void 변경_이벤트를_받으면_변경_이름을_담아_사례_갱신을_호출하고_실패해도_다음_변경을_받는다() {
        AiClient aiClient = mock(AiClient.class);
        ObjectProvider<AiClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(aiClient);
        when(aiClient.refreshCase(any())).thenThrow(new AiUnavailableException()).thenReturn(true);
        var listener = new CaseSourceRefreshListener(provider);

        listener.onChanged(new CaseSourceChanged(CaseSourceChanged.CORRECTIVE_ACTION_CREATED));
        verify(aiClient, timeout(2000)).refreshCase(
                new CaseRefreshRequest(null, null, CaseSourceChanged.CORRECTIVE_ACTION_CREATED, null));

        listener.onChanged(new CaseSourceChanged(CaseSourceChanged.CORRECTIVE_ACTION_IMPLEMENTED));
        verify(aiClient, timeout(2000)).refreshCase(
                new CaseRefreshRequest(null, null, CaseSourceChanged.CORRECTIVE_ACTION_IMPLEMENTED, null));
        listener.shutdown();
    }
}
