package com.resolveflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.resolveflow.model.entity.ApprovalTicketDO;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Param;

/** 高危动作 HITL 审批单数据访问接口。 */
public interface ApprovalTicketMapper extends BaseMapper<ApprovalTicketDO> {

    /** 乐观锁条件更新审批单；仅当仍为 PENDING 且版本匹配时生效，防连点重复触发 Command(resume)。 */
    int decideApprovalOptimistically(
            @Param("approvalId") Long approvalId,
            @Param("tenantId") Long tenantId,
            @Param("decision") String decision,
            @Param("approverId") Long approverId,
            @Param("decisionComment") String decisionComment,
            @Param("expectedVersion") Integer expectedVersion,
            @Param("now") OffsetDateTime now);
}
