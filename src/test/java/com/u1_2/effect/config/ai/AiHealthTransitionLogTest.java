package com.u1_2.effect.config.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.u1_2.effect.config.ai.AiClient.Health;
import org.junit.jupiter.api.Test;

class AiHealthTransitionLogTest {

    @Test
    void 처음_확인과_상태가_바뀔_때만_로그를_남긴다() {
        var transitions = new AiHealthTransitionLog();
        Health ok = new Health(true, null, "ok", "ok", "ok");
        Health dbDown = new Health(false, null, "degraded", "down", "ok");
        Health unreachable = new Health(false, null, "unavailable", "unknown", "unknown");

        assertThat(transitions.record(ok)).isTrue();
        assertThat(transitions.record(ok)).isFalse();
        assertThat(transitions.record(dbDown)).isTrue();
        assertThat(transitions.record(dbDown)).isFalse();
        assertThat(transitions.record(unreachable)).isTrue();
        assertThat(transitions.record(ok)).isTrue();
    }

    @Test
    void RAG와_마스킹_상태만_다른_응답은_같은_상태로_본다() {
        var transitions = new AiHealthTransitionLog();

        assertThat(transitions.record(new Health(true, null, "ok", "ok", "ok", "pgvector", "on/loaded"))).isTrue();
        assertThat(transitions.record(new Health(true, null, "ok", "ok", "ok", "memory", "on/loaded"))).isFalse();
    }
}
