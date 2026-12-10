package com.resolveflow.model.vo;

import lombok.Builder;
import lombok.Getter;

/** 技能组视图对象。 */
@Getter
@Builder
public class SkillGroupVO {

    private final Long id;
    private final String groupCode;
    private final String groupName;
    private final String description;
    private final String status;
}
