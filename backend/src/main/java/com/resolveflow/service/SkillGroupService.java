package com.resolveflow.service;

import com.resolveflow.model.dto.CreateSkillGroupDTO;
import com.resolveflow.model.vo.SkillGroupVO;
import java.util.List;

/** 技能组与成员分配管理服务接口。 */
public interface SkillGroupService {

    /** 查询当前租户下的全部启用技能组。 */
    List<SkillGroupVO> listSkillGroups();

    /** 创建新技能组（仅管理员可调用）。 */
    SkillGroupVO createSkillGroup(CreateSkillGroupDTO dto);

    /** 幂等绑定指定用户到目标技能组。 */
    void assignUserToGroup(Long skillGroupId, Long userId);
}
