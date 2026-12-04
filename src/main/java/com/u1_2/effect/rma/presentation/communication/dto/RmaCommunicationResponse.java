package com.u1_2.effect.rma.presentation.communication.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record RmaCommunicationResponse(String rmaId, String messageId, String csStatus, OffsetDateTime sentAt,
                                       String stage) {

    public record History(List<Item> items) {
    }

    /** stage는 CS가 기록한 회신 단계. 고객 메시지와 단계 없이 기록한 예전 회신은 null */
    public record Item(String messageId, String audience, String authorRole, String authorName, String messageText,
                       OffsetDateTime sentAt, String stage) {
    }
}
