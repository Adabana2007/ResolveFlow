package com.resolveflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.resolveflow.model.entity.KbDraftDO;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Param;

/** AI 结单自进化 SOP 草稿数据访问接口。 */
public interface KbDraftMapper extends BaseMapper<KbDraftDO> {

    /** 乐观锁条件审核草稿；仅当仍为 PENDING 且版本匹配时生效，防连点重复发布进 Milvus。 */
    int reviewDraftOptimistically(
            @Param("draftId") Long draftId,
            @Param("tenantId") Long tenantId,
            @Param("reviewStatus") String reviewStatus,
            @Param("reviewerId") Long reviewerId,
            @Param("reviewComment") String reviewComment,
            @Param("expectedVersion") Integer expectedVersion,
            @Param("now") OffsetDateTime now);
}
