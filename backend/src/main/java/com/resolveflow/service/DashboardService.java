package com.resolveflow.service;

import com.resolveflow.model.vo.DashboardOverviewVO;

/** SLA 指标、知识自进化概览与 AI Token 成本统计看板服务接口。 */
public interface DashboardService {

    /** 聚合当前租户的工单 SLA、审批/草稿待办及 AI 调用成本台账。 */
    DashboardOverviewVO getOverview();
}
