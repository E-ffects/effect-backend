package com.u1_2.effect.global.config.db;

import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * DataSource를 감싸 느린 SQL을 남김. JPA와 JdbcClient가 같은 DataSource를 쓰므로 둘 다 잡힘.
 * 기준은 app.db.slow-query-ms (0 이하면 감싸지 않음)
 */
@Configuration(proxyBeanMethods = false)
public class SlowQueryLogConfig {

    @Bean
    static BeanPostProcessor slowQueryDataSourceProxy(Environment environment) {
        long thresholdMs = environment.getProperty("app.db.slow-query-ms", Long.class, 500L);
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (thresholdMs <= 0 || !(bean instanceof DataSource dataSource) || bean instanceof ProxyDataSource) {
                    return bean;
                }
                return ProxyDataSourceBuilder.create(dataSource)
                        .name(beanName)
                        .listener(new SlowQueryLogListener(thresholdMs))
                        .build();
            }
        };
    }
}
