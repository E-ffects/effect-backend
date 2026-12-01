package com.u1_2.effect.dashboard.presentation.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record CsDashboardResponse(Period period, OffsetDateTime asOf, Kpis kpis) {

    public record Period(LocalDate from, LocalDate to) {
    }

    public record Kpis(
            long receivedCount, long pendingCount, long closedCount, long estimatedLossKrw,
            Rate firstReplySlaRate, Rate customerActionExecutionRate
    ) {
    }

    public record Rate(Double value, long num, long den) {
    }
}
