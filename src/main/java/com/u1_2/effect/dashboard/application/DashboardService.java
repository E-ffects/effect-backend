package com.u1_2.effect.dashboard.application;

import com.u1_2.effect.dashboard.domain.DashboardRepository;
import com.u1_2.effect.dashboard.presentation.dto.CsDashboardResponse;
import com.u1_2.effect.dashboard.presentation.dto.CsDashboardResponse.Kpis;
import com.u1_2.effect.dashboard.presentation.dto.CsDashboardResponse.Period;
import com.u1_2.effect.dashboard.presentation.dto.CsDashboardResponse.Rate;
import com.u1_2.effect.dashboard.presentation.dto.DashboardSummaryResponse;
import com.u1_2.effect.dashboard.presentation.dto.GetDashboardRequest;
import com.u1_2.effect.global.time.KoreaDateRange;
import com.u1_2.effect.global.time.KoreaTime;
import com.u1_2.effect.user.application.RoleAccess;
import com.u1_2.effect.user.domain.Role;
import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DashboardService {

    private final DashboardRepository repository;
    private final Clock appClock;

    public CsDashboardResponse getCs(GetDashboardRequest request, Role role) {
        RoleAccess.require(role, Role.CS);

        var asOf = KoreaTime.inSeoul(OffsetDateTime.now(appClock));
        var period = KoreaDateRange.resolve(request.from(), request.to(), asOf.toLocalDate());
        var values = repository.findKpis(period.start(), period.end(), asOf);
        return new CsDashboardResponse(new Period(period.from(), period.to()), asOf,
                new Kpis(values.receivedCount(), values.pendingCount(), values.closedCount(),
                        values.estimatedLossKrw(),
                        rate(values.replySlaNum(), values.replySlaDen()),
                        rate(values.actionExecNum(), values.actionExecDen())));
    }

    private Rate rate(long numerator, long denominator) {
        return new Rate(denominator == 0 ? null : Math.round(numerator * 1000.0 / denominator) / 10.0,
                numerator, denominator);
    }

    public DashboardSummaryResponse getCsSummary(GetDashboardRequest request, Role role) {
        // 처리 중은 날짜와 무관한 현재 건수라 선택 기간 접수·종료와 구분해 표시함
        var kpis = getCs(request, role).kpis();
        return new DashboardSummaryResponse("선택 기간에 %d건이 접수되고 %d건이 종료됐습니다. 현재 처리 중인 접수는 %d건입니다."
                .formatted(kpis.receivedCount(), kpis.closedCount(), kpis.pendingCount()));
    }
}
