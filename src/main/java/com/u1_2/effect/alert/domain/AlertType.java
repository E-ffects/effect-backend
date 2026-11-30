package com.u1_2.effect.alert.domain;

public enum AlertType {

    CRITICAL("고위험"),
    RECURRENCE_REVIEW_REQUEST("재발 검토 요청"),
    CAUSE_CHECK_REQUEST("원인 확인 요청"),
    SPIKE("급증"),
    CAUSE_OUTCOME("원인 판정 결과"),
    ANALYSIS_OUTCOME("분석 결과"),
    NEW_INTAKE("신규 반품 접수");

    // DB와 API에서 쓰는 알림 이름이라 변경 시 화면 필터와 기존 이력을 함께 확인해야 함
    private final String label;

    AlertType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
