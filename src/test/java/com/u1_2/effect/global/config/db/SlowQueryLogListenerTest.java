package com.u1_2.effect.global.config.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class SlowQueryLogListenerTest {

    private final SlowQueryLogListener listener = new SlowQueryLogListener(500);

    @Test
    void 기준보다_빠른_SQL은_남기지_않는다(CapturedOutput output) {
        listener.afterQuery(exec(499), List.of(new QueryInfo("SELECT 1")));

        assertThat(output).doesNotContain("Slow SQL");
    }

    @Test
    void 느린_SQL은_문장만_공백을_줄여_남긴다(CapturedOutput output) {
        listener.afterQuery(exec(1200), List.of(new QueryInfo("SELECT *\n    FROM app.rma\n   WHERE customer = ?")));

        assertThat(output).contains("Slow SQL 1200ms (success=true, batch=0): SELECT * FROM app.rma WHERE customer = ?");
    }

    @Test
    void 긴_SQL은_잘라서_남긴다(CapturedOutput output) {
        listener.afterQuery(exec(800), List.of(new QueryInfo("SELECT " + "x, ".repeat(600) + "y")));

        assertThat(output).contains("Slow SQL 800ms").contains("...");
        assertThat(output).doesNotContain(" y");
    }

    private static ExecutionInfo exec(long elapsedMs) {
        var info = new ExecutionInfo();
        info.setElapsedTime(elapsedMs);
        info.setSuccess(true);
        return info;
    }
}
