package com.u1_2.effect.dashboard.presentation.dto;

import java.time.LocalDate;
import java.util.List;

public record DashboardTrendResponse(List<Point> points, List<Countermeasure> countermeasures) {

    public record Point(LocalDate from, LocalDate to, String label, long count) {
    }

    /** category는 조치 유형 코드(INSPECTION 등), description은 무엇을 고쳤는지 한 줄 설명. label은 예전 화면용 "ID 코드" */
    public record Countermeasure(LocalDate date, String label, String category, String description) {
    }
}
