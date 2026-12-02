package com.u1_2.effect.config.ai;

/**
 * AI가 사례·기준표·대책을 다시 읽어야 하는 변경이 저장됐다는 이벤트.
 *
 * <p>대책 등록·시행일 기록처럼 AI 원천 데이터를 바꾸는 서비스가 트랜잭션 안에서 발행하면,
 * {@link CaseSourceRefreshListener}가 커밋 뒤에 {@code POST /cases/refresh}를 호출함.
 * 새 변경 지점을 추가할 때는 이 이벤트만 발행하면 됨.
 *
 * @param reason AI 로그에 남길 변경 이름 (예: CORRECTIVE_ACTION_CREATED)
 */
public record CaseSourceChanged(String reason) {

    public static final String CORRECTIVE_ACTION_CREATED = "CORRECTIVE_ACTION_CREATED";
    public static final String CORRECTIVE_ACTION_IMPLEMENTED = "CORRECTIVE_ACTION_IMPLEMENTED";
}
