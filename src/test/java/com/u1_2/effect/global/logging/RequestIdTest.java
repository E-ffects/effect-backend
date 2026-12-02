package com.u1_2.effect.global.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class RequestIdTest {

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Test
    void 형식에_맞는_값은_그대로_쓴다() {
        assertThat(RequestId.acceptOrCreate("a1b2c3d4e5f6")).isEqualTo("a1b2c3d4e5f6");
        assertThat(RequestId.acceptOrCreate("req-2026.12_02")).isEqualTo("req-2026.12_02");
    }

    @Test
    void 없거나_로그를_깨뜨릴_수_있는_값은_새로_만든다() {
        for (String bad : new String[] {null, "", "abc\nFAKE LOG LINE", "a\"b", "x".repeat(65)}) {
            assertThat(RequestId.acceptOrCreate(bad)).matches("[0-9a-f]{32}");
        }
    }

    @Test
    void 다른_스레드로_요청_ID를_넘기고_끝나면_되돌린다() throws Exception {
        MDC.put(RequestId.MDC_KEY, "req-1");
        var seen = new AtomicReference<String>();
        var task = RequestId.carry(() -> seen.set(RequestId.current()));
        MDC.clear();

        var executor = Executors.newSingleThreadExecutor();
        try {
            executor.submit(task).get(5, TimeUnit.SECONDS);
            assertThat(seen.get()).isEqualTo("req-1");
            assertThat(executor.submit(RequestId::current).get(5, TimeUnit.SECONDS)).isNull();
        } finally {
            executor.shutdownNow();
        }
    }
}
