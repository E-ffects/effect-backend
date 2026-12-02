package com.u1_2.effect.global.time;

import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 화면에 보일 데이터의 기준 경계.
 *
 * <p>PCB 데이터셋에는 앱 시계(실제 한국 시각)보다 늦은 날짜의 접수·판정·대책도 들어 있음. 오늘 이후 날짜의 기록은
 * 아직 일어나지 않은 것으로 보고 조회에서 뺌. 경계는 서울 기준 내일 0시이고(오늘 하루는 포함), 대시보드 기간의
 * 끝 경계({@link KoreaDateRange#end()})와 같음.
 *
 * <p>쿼리는 {@link #known(String)}·{@link #knownOrNull(String)}로 조건을 만들고 {@code :cutoff} 파라미터에
 * {@link #endOfToday()}를 넣음. 비교 방식을 바꿀 때는 이 두 메서드만 고치면 됨.
 * 기준을 바꿀 일이 생기면(예: 시연용 기준일) 이 클래스와 {@code app.clock} 설정만 보면 됨.
 */
@Component
@RequiredArgsConstructor
public class DataCutoff {

    /** 쿼리에서 쓰는 파라미터 이름 */
    public static final String PARAM = "cutoff";

    private final Clock appClock;

    /** 서울 기준 내일 0시. 이 시각 이후의 기록은 숨김 */
    public OffsetDateTime endOfToday() {
        return KoreaTime.startOfDay(KoreaTime.today(appClock).plusDays(1));
    }

    /**
     * 기록이 이미 일어났는지 보는 SQL 조건. pcb 시각 컬럼은 문자열이므로 timestamptz로 바꿔 비교함.
     *
     * @param column 기록 시각 컬럼 (예: {@code c.opened_at})
     * @return {@code CAST(column AS timestamptz) < :cutoff}
     */
    public static String known(String column) {
        return "CAST(" + column + " AS timestamptz) < :" + PARAM;
    }

    /**
     * 시각이 오늘 이후면 아직 일어나지 않은 것으로 보고 null로 읽는 SQL 식 (예: 미래 시행일은 시행 전).
     *
     * @param column 기록 시각 컬럼 (예: {@code a.implemented_at})
     */
    public static String knownOrNull(String column) {
        return "CASE WHEN " + known(column) + " THEN CAST(" + column + " AS timestamptz) END";
    }
}
