package com.resolveflow.controller;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.model.dto.CreateSkillGroupDTO;
import com.resolveflow.model.vo.SkillGroupVO;
import com.resolveflow.service.SkillGroupService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 技能组与成员管理控制器。 */
@RestController
@RequestMapping("/api/v1/skill-groups")
@RequiredArgsConstructor
public class SkillGroupController {

    private final SkillGroupService skillGroupService;

    @GetMapping
    public ApiResponse<List<SkillGroupVO>> listSkillGroups() {
        return ApiResponse.ok(skillGroupService.listSkillGroups());
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<SkillGroupVO> createSkillGroup(@Valid @RequestBody CreateSkillGroupDTO dto) {
        return ApiResponse.ok(skillGroupService.createSkillGroup(dto));
    }

    @PostMapping("/{skillGroupId}/members/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Void> assignMember(
            @PathVariable Long skillGroupId,
            @PathVariable Long userId) {
        skillGroupService.assignUserToGroup(skillGroupId, userId);
        return ApiResponse.ok();
    }
}
