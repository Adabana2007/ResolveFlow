package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.UserSkillGroupMapper;
import com.resolveflow.model.dto.CreateSkillGroupDTO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.vo.SkillGroupVO;
import com.resolveflow.service.SkillGroupService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 技能组管理服务实现，严格按当前登录租户隔离数据。 */
@Service
@RequiredArgsConstructor
public class SkillGroupServiceImpl implements SkillGroupService {

    private final SkillGroupMapper skillGroupMapper;
    private final SysUserMapper sysUserMapper;
    private final UserSkillGroupMapper userSkillGroupMapper;

    @Override
    public List<SkillGroupVO> listSkillGroups() {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        List<SkillGroupDO> rows = skillGroupMapper.selectList(new LambdaQueryWrapper<SkillGroupDO>()
                .select(
                        SkillGroupDO::getId,
                        SkillGroupDO::getGroupCode,
                        SkillGroupDO::getGroupName,
                        SkillGroupDO::getDescription,
                        SkillGroupDO::getStatus)
                .eq(SkillGroupDO::getTenantId, currentUser.tenantId())
                .orderByAsc(SkillGroupDO::getId));
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream().map(this::toVO).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SkillGroupVO createSkillGroup(CreateSkillGroupDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        String normalizedCode = dto.getGroupCode().trim().toUpperCase();

        // 先按租户+编码判重返回 409：避免依赖 PG 唯一键异常导致同一事务进入 aborted 状态。
        SkillGroupDO existing = skillGroupMapper.selectOne(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getId)
                .eq(SkillGroupDO::getTenantId, currentUser.tenantId())
                .eq(SkillGroupDO::getGroupCode, normalizedCode)
                .last("LIMIT 1"));
        if (existing != null) {
            throw new BusinessException(
                    ErrorCodeEnum.DUPLICATE_RESOURCE,
                    "Skill group code already exists: " + normalizedCode,
                    "技能组编码已存在");
        }

        SkillGroupDO entity = new SkillGroupDO();
        entity.setTenantId(currentUser.tenantId());
        entity.setGroupCode(normalizedCode);
        entity.setGroupName(dto.getGroupName().trim());
        entity.setDescription(dto.getDescription());
        entity.setStatus("ACTIVE");
        skillGroupMapper.insert(entity);
        return toVO(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignUserToGroup(Long skillGroupId, Long userId) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        Long tenantId = currentUser.tenantId();

        // 应用层校验同租户归属：表设计遵循无物理外键规约，防止跨租户绑定技能组。
        SkillGroupDO group = skillGroupMapper.selectOne(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getId)
                .eq(SkillGroupDO::getId, skillGroupId)
                .eq(SkillGroupDO::getTenantId, tenantId));
        if (group == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "Skill group not found: " + skillGroupId);
        }

        SysUserDO user = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId)
                .eq(SysUserDO::getId, userId)
                .eq(SysUserDO::getTenantId, tenantId));
        if (user == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "User not found: " + userId);
        }

        userSkillGroupMapper.insertIgnoreConflict(tenantId, userId, skillGroupId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    private SkillGroupVO toVO(SkillGroupDO entity) {
        return SkillGroupVO.builder()
                .id(entity.getId())
                .groupCode(entity.getGroupCode())
                .groupName(entity.getGroupName())
                .description(entity.getDescription())
                .status(entity.getStatus())
                .build();
    }
}
