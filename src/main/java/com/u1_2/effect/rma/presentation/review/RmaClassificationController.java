package com.u1_2.effect.rma.presentation.review;

import com.u1_2.effect.config.jwt.AuthUser;
import com.u1_2.effect.global.annotation.CurrentUser;
import com.u1_2.effect.global.dto.ResponseDto;
import com.u1_2.effect.rma.application.review.RmaClassificationService;
import com.u1_2.effect.rma.presentation.review.dto.RmaClassificationResponse;
import com.u1_2.effect.rma.presentation.review.dto.UpdateRmaClassificationRequest;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"local", "test", "prod"})
@RequiredArgsConstructor
public class RmaClassificationController {

    private final RmaClassificationService service;

    @Operation(summary = "현재 상세 불량 유형과 접수 분류, 재분류 이력")
    @GetMapping("/rmas/{rmaId}/classification")
    public ResponseEntity<ResponseDto<RmaClassificationResponse>> find(
            @PathVariable String rmaId, @CurrentUser AuthUser user
    ) {
        return ResponseEntity.ok(ResponseDto.ofSuccess(service.find(rmaId, user.role())));
    }

    @Operation(summary = "품질관리자의 상세 불량 유형 재분류와 재분석 등록")
    @PutMapping("/rmas/{rmaId}/classification")
    public ResponseEntity<ResponseDto<RmaClassificationResponse>> update(
            @PathVariable String rmaId, @Valid @RequestBody UpdateRmaClassificationRequest request,
            @CurrentUser AuthUser user
    ) {
        return ResponseEntity.ok(ResponseDto.ofSuccess(service.update(rmaId, request, user)));
    }
}
