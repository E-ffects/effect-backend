package com.u1_2.effect.global.config.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.u1_2.effect.TestcontainersConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties = {
        "app.db.slow-query-ms=50",
        "spring.datasource.hikari.leak-detection-threshold=2000"
})
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class DbDiagnosticsLogIntegrationTest {

    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;

    @Test
    void 감싼_DataSource에서도_Hikari_풀을_꺼낼_수_있다() throws Exception {
        // 커넥션 풀 지표·상태 확인이 unwrap으로 Hikari를 찾음
        assertThat(dataSource.isWrapperFor(HikariDataSource.class)).isTrue();
        assertThat(dataSource.unwrap(HikariDataSource.class).getLeakDetectionThreshold()).isEqualTo(2000);
    }

    @Test
    void 느린_SQL은_파라미터_값_없이_남는다(CapturedOutput output) {
        jdbc.sql("SELECT pg_sleep(0.2), CAST(:email AS text)").param("email", "hong@example.com").query().singleRow();

        assertThat(output).contains("Slow SQL", "SELECT pg_sleep(0.2), CAST(? AS text)");
        assertThat(output).doesNotContain("hong@example.com");
    }

    @Test
    void 커넥션을_오래_쥐고_있으면_가져간_위치를_남긴다(CapturedOutput output) throws Exception {
        try (var connection = dataSource.getConnection()) {
            Thread.sleep(2600);
        }

        assertThat(output).contains("Connection leak detection triggered");
    }
}
