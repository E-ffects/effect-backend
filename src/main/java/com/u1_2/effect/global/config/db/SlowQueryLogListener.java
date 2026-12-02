package com.u1_2.effect.global.config.db;

import java.util.List;
import java.util.stream.Collectors;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 기준 시간보다 오래 걸린 SQL을 WARN으로 남김.
 * 파라미터 값(고객명·연락처 등)은 남기지 않고 SQL 문장만 공백을 줄여 남김
 */
public class SlowQueryLogListener implements QueryExecutionListener {

    static final int MAX_SQL_LENGTH = 1000;
    private static final Logger log = LoggerFactory.getLogger("com.u1_2.effect.db.SlowQuery");

    private final long thresholdMs;

    public SlowQueryLogListener(long thresholdMs) {
        this.thresholdMs = thresholdMs;
    }

    @Override
    public void beforeQuery(ExecutionInfo execInfo, List<QueryInfo> queryInfoList) {
    }

    @Override
    public void afterQuery(ExecutionInfo execInfo, List<QueryInfo> queryInfoList) {
        if (execInfo.getElapsedTime() < thresholdMs) {
            return;
        }
        String sql = queryInfoList.stream()
                .map(QueryInfo::getQuery)
                .map(query -> query.replaceAll("\\s+", " ").strip())
                .collect(Collectors.joining("; "));
        if (sql.length() > MAX_SQL_LENGTH) {
            sql = sql.substring(0, MAX_SQL_LENGTH) + "...";
        }
        log.warn("Slow SQL {}ms (success={}, batch={}): {}",
                execInfo.getElapsedTime(), execInfo.isSuccess(), execInfo.getBatchSize(), sql);
    }
}
