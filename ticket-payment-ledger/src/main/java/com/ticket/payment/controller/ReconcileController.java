package com.ticket.payment.controller;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import com.ticket.payment.dto.ReconcileTriggerRequest;
import com.ticket.payment.dto.ReconcileTriggerResponse;
import com.ticket.payment.service.ReconcileService;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * Manual financial reconciliation trigger endpoint (specs/02 section 3.4 interface 13).
 * Accepts both query parameter (?billDate=yyyy-MM-dd) and JSON body ({ "billDate": "yyyy-MM-dd" })
 * for 100% compatibility with specs/02 and deploy/k6/chaos_drills.ps1.
 */
@RestController
@RequestMapping("/api/v1/admin/reconcile")
@RequiredArgsConstructor
public class ReconcileController {

    private final ReconcileService reconcileService;

    @PostMapping("/trigger")
    public Result<ReconcileTriggerResponse> trigger(
            @RequestParam(value = "billDate", required = false) String queryBillDate,
            @RequestBody(required = false) ReconcileTriggerRequest body) {
        String rawDate = StringUtils.hasText(queryBillDate)
                ? queryBillDate.trim()
                : (body != null && StringUtils.hasText(body.getBillDate()) ? body.getBillDate().trim() : null);

        LocalDate billDate;
        if (!StringUtils.hasText(rawDate)) {
            billDate = LocalDate.now();
        } else {
            try {
                billDate = LocalDate.parse(rawDate);
            } catch (DateTimeParseException ex) {
                throw new BizException(ErrorCode.BAD_REQUEST, "billDate 格式非法，应为 yyyy-MM-dd: " + rawDate);
            }
        }
        return Result.ok(reconcileService.reconcile(billDate));
    }
}
