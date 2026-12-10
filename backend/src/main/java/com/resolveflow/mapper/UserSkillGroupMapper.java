package com.resolveflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.UserSkillGroupDO;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 用户与技能组关联数据访问接口。 */
public interface UserSkillGroupMapper extends BaseMapper<UserSkillGroupDO> {

    /** 查询指定用户在租户内所属的全部启用技能组。 */
    List<SkillGroupDO> listActiveSkillGroupsByUser(
            @Param("tenantId") Long tenantId,
            @Param("userId") Long userId);

    /** 幂等绑定用户与技能组，冲突时忽略且不中止当前 PostgreSQL 事务。 */
    int insertIgnoreConflict(
            @Param("tenantId") Long tenantId,
            @Param("userId") Long userId,
            @Param("skillGroupId") Long skillGroupId,
            @Param("now") OffsetDateTime now);
}
