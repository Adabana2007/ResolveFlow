package com.resolveflow.service;

import com.resolveflow.model.dto.CreateApprovalDTO;
import com.resolveflow.model.dto.DecideApprovalDTO;
import com.resolveflow.model.vo.ApprovalTicketVO;
import java.util.List;

/** 高危动作审批管理与工作流恢复服务接口。 */
public interface ApprovalService {

    /** 查询当前租户下的审批单列表（支持按状态筛选）。 */
    List<ApprovalTicketVO> listApprovals(String status);

    /** 客服手动发起事故升级或客户赔付审批单，并将工单置入待审批状态。 */
    ApprovalTicketVO createManualApproval(CreateApprovalDTO dto);

    /**
     * L2 专家或管理员审批高危动作：乐观锁防连点重入，并在 PostgreSQL 事务 AfterCommit 回调 Python 恢复。
     */
    ApprovalTicketVO decideApproval(Long approvalId, DecideApprovalDTO dto);
}
