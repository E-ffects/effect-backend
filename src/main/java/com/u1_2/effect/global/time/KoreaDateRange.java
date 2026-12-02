package com.u1_2.effect.global.time;

import com.u1_2.effect.global.exception.ApiException;
import com.u1_2.effect.global.exception.CommonErrorCode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 서울 날짜 기준 조회 기간.
 *
 * @param from  시작일(포함)
 * @param to    종료일(포함). 요청한 값 그대로 응답에 씀
 * @param today 앱 기준 오늘. 데이터셋에는 오늘 이후 날짜의 기록도 있으므로 {@link #end()}는 오늘을 넘지 않음
 */
public record KoreaDateRange(LocalDate from, LocalDate to, LocalDate today) {

    public static KoreaDateRange resolve(LocalDate requestedFrom, LocalDate requestedTo, LocalDate today) {
        return resolve(requestedFrom, requestedTo, today, 30);
    }

    public static KoreaDateRange resolve(
            LocalDate requestedFrom, LocalDate requestedTo, LocalDate today, int defaultDays
    ) {
        LocalDate to = requestedTo == null ? today : requestedTo;
        validateYear(to);
        LocalDate from = requestedFrom == null ? to.minusDays(defaultDays - 1L) : requestedFrom;
        validateYear(from);
        if (from.isAfter(to)) {
            throw new ApiException(CommonErrorCode.INVALID_INPUT);
        }
        return new KoreaDateRange(from, to, today);
    }

    public OffsetDateTime start() {
        return KoreaTime.startOfDay(from);
    }

    // 시작일과 종료일을 모두 포함하도록 서울 기준 다음 날 자정을 제외 경계로 씀.
    // 종료일이 오늘보다 늦어도 오늘 이후 기록은 세지 않음 (DataCutoff와 같은 경계)
    public OffsetDateTime end() {
        LocalDate last = today != null && to.isAfter(today) ? today : to;
        return KoreaTime.startOfDay(last.plusDays(1));
    }

    public OffsetDateTime previousStart() {
        return KoreaTime.startOfDay(from.minusDays(days()));
    }

    public void requireAtMostDays(int maxDays) {
        if (days() > maxDays) {
            throw new ApiException(CommonErrorCode.INVALID_INPUT);
        }
    }

    private long days() {
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    private static void validateYear(LocalDate date) {
        if (date.getYear() < 1 || date.getYear() > 9999) {
            throw new ApiException(CommonErrorCode.INVALID_INPUT);
        }
    }
}
