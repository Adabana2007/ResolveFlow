package com.resolveflow.controller;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.model.dto.CreateApprovalDTO;
import com.resolveflow.model.dto.DecideApprovalDTO;
import com.resolveflow.model.vo.ApprovalTicketVO;
import com.resolveflow.service.ApprovalService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 高危动作审批台控制器（支持客服发起审批，仅限 L2 专家与管理员批复）。 */
@RestController
@RequestMapping("/api/v1/approvals")
@RequiredArgsConstructor
public class ApprovalController {

    private final ApprovalService approvalService;

    @GetMapping
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<List<ApprovalTicketVO>> listApprovals(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(approvalService.listApprovals(status));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<ApprovalTicketVO> createManualApproval(@Valid @RequestBody CreateApprovalDTO dto) {
        return ApiResponse.ok(approvalService.createManualApproval(dto));
    }

    @PostMapping("/{approvalId}/decide")
    @PreAuthorize("hasAnyRole('L2_EXPERT','ADMIN')")
    public ApiResponse<ApprovalTicketVO> decideApproval(
            @PathVariable Long approvalId,
            @Valid @RequestBody DecideApprovalDTO dto) {
        return ApiResponse.ok(approvalService.decideApproval(approvalId, dto));
    }
}
