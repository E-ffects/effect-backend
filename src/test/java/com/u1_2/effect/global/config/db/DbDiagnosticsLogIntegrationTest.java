package com.u1_2.effect.global.config.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.u1_2.effect.TestcontainersConfiguration;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties = "spring.datasource.hikari.leak-detection-threshold=2000")
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class DbDiagnosticsLogIntegrationTest {

    @Autowired DataSource dataSource;

    @Test
    void 커넥션을_오래_쥐고_있으면_가져간_위치를_남긴다(CapturedOutput output) throws Exception {
        try (var connection = dataSource.getConnection()) {
            Thread.sleep(2600);
        }

        assertThat(output).contains("Connection leak detection triggered");
    }
}
