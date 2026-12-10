package com.resolveflow.controller;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.model.vo.DashboardOverviewVO;
import com.resolveflow.service.DashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** SLA 达成率、知识自进化与 AI 成本看板控制器。 */
@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    @GetMapping("/overview")
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<DashboardOverviewVO> getOverview() {
        return ApiResponse.ok(dashboardService.getOverview());
    }
}
