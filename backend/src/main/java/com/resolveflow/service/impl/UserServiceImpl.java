package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.UserSkillGroupMapper;
import com.resolveflow.model.dto.CreateUserDTO;
import com.resolveflow.model.dto.UpdateUserDTO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.UserSkillGroupDO;
import com.resolveflow.model.vo.UserSummaryVO;
import com.resolveflow.service.UserService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 租户成员与业务组权限管理实现（严格租户隔离与自保护防误禁用）。 */
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private static final Set<String> VALID_ROLES = Set.of("CUSTOMER", "L1_AGENT", "L2_EXPERT", "ADMIN");
    private static final Set<String> VALID_STATUSES = Set.of("ACTIVE", "DISABLED");

    private final SysUserMapper sysUserMapper;
    private final SkillGroupMapper skillGroupMapper;
    private final UserSkillGroupMapper userSkillGroupMapper;
    private final PasswordEncoder passwordEncoder;

    @Override
    public List<UserSummaryVO> listUsers(boolean staffOnly) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        LambdaQueryWrapper<SysUserDO> wrapper = new LambdaQueryWrapper<SysUserDO>()
                .select(
                        SysUserDO::getId,
                        SysUserDO::getUsername,
                        SysUserDO::getDisplayName,
                        SysUserDO::getRole,
                        SysUserDO::getStatus,
                        SysUserDO::getCreateTime)
                .eq(SysUserDO::getTenantId, currentUser.tenantId())
                .orderByAsc(SysUserDO::getId);
        if (staffOnly) {
            wrapper.in(SysUserDO::getRole, List.of("L1_AGENT", "L2_EXPERT", "ADMIN"))
                    .eq(SysUserDO::getStatus, "ACTIVE");
        }
        List<SysUserDO> users = sysUserMapper.selectList(wrapper);
        if (users == null || users.isEmpty()) {
            return List.of();
        }

        List<SkillGroupDO> allGroups = skillGroupMapper.selectList(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getId, SkillGroupDO::getGroupName)
                .eq(SkillGroupDO::getTenantId, currentUser.tenantId()));
        Map<Long, String> groupNameMap = allGroups == null
                ? Map.of()
                : allGroups.stream().collect(Collectors.toMap(SkillGroupDO::getId, SkillGroupDO::getGroupName, (a, b) -> a));

        Set<Long> userIds = users.stream().map(SysUserDO::getId).collect(Collectors.toSet());
        List<UserSkillGroupDO> bindings = userSkillGroupMapper.selectList(new LambdaQueryWrapper<UserSkillGroupDO>()
                .select(UserSkillGroupDO::getUserId, UserSkillGroupDO::getSkillGroupId)
                .eq(UserSkillGroupDO::getTenantId, currentUser.tenantId())
                .in(UserSkillGroupDO::getUserId, userIds));
        Map<Long, List<Long>> groupsByUser = bindings == null
                ? Map.of()
                : bindings.stream().collect(Collectors.groupingBy(
                        UserSkillGroupDO::getUserId,
                        Collectors.mapping(UserSkillGroupDO::getSkillGroupId, Collectors.toList())));

        return users.stream()
                .map(u -> {
                    List<Long> gIds = groupsByUser.getOrDefault(u.getId(), List.of());
                    List<String> gNames = gIds.stream()
                            .map(groupNameMap::get)
                            .filter(Objects::nonNull)
                            .toList();
                    return UserSummaryVO.builder()
                            .id(u.getId())
                            .username(u.getUsername())
                            .displayName(u.getDisplayName())
                            .role(u.getRole())
                            .status(u.getStatus())
                            .skillGroupIds(gIds)
                            .skillGroupNames(gNames)
                            .createTime(u.getCreateTime())
                            .build();
                })
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserSummaryVO createUser(CreateUserDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        String role = normalizeRole(dto.getRole());
        String username = dto.getUsername().trim();

        SysUserDO existing = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId)
                .eq(SysUserDO::getTenantId, currentUser.tenantId())
                .eq(SysUserDO::getUsername, username)
                .last("LIMIT 1"));
        if (existing != null) {
            throw new BusinessException(
                    ErrorCodeEnum.CONCURRENT_CONFLICT,
                    "Username already exists: " + username,
                    "该用户名已存在，请更换其他用户名");
        }

        SysUserDO user = new SysUserDO();
        user.setTenantId(currentUser.tenantId());
        user.setUsername(username);
        user.setDisplayName(dto.getDisplayName().trim());
        user.setPasswordHash(passwordEncoder.encode(dto.getPassword()));
        user.setRole(role);
        user.setStatus("ACTIVE");
        sysUserMapper.insert(user);

        List<Long> boundIds = replaceUserSkillGroups(currentUser.tenantId(), user.getId(), dto.getSkillGroupIds());
        return buildSingleVO(currentUser.tenantId(), user, boundIds);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserSummaryVO updateUser(Long userId, UpdateUserDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        String role = normalizeRole(dto.getRole());
        String status = normalizeStatus(dto.getStatus());

        // 防止管理员误停用自身账号导致租户失去管理入口。
        if (Objects.equals(userId, currentUser.userId()) && "DISABLED".equals(status)) {
            throw new BusinessException(
                    ErrorCodeEnum.BAD_REQUEST,
                    "Cannot disable current admin user",
                    "不能停用当前正在使用的管理员账号");
        }

        SysUserDO user = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId, SysUserDO::getTenantId, SysUserDO::getUsername, SysUserDO::getCreateTime)
                .eq(SysUserDO::getId, userId)
                .eq(SysUserDO::getTenantId, currentUser.tenantId()));
        if (user == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "User not found: id=" + userId);
        }

        user.setDisplayName(dto.getDisplayName().trim());
        user.setRole(role);
        user.setStatus(status);
        sysUserMapper.updateById(user);

        List<Long> boundIds = replaceUserSkillGroups(currentUser.tenantId(), user.getId(), dto.getSkillGroupIds());
        return buildSingleVO(currentUser.tenantId(), user, boundIds);
    }

    private List<Long> replaceUserSkillGroups(Long tenantId, Long userId, List<Long> requestedGroupIds) {
        userSkillGroupMapper.delete(new LambdaQueryWrapper<UserSkillGroupDO>()
                .eq(UserSkillGroupDO::getTenantId, tenantId)
                .eq(UserSkillGroupDO::getUserId, userId));
        if (requestedGroupIds == null || requestedGroupIds.isEmpty()) {
            return List.of();
        }
        List<Long> distinctIds = requestedGroupIds.stream().filter(Objects::nonNull).distinct().toList();
        List<SkillGroupDO> validGroups = skillGroupMapper.selectList(new LambdaQueryWrapper<SkillGroupDO>()
                .select(SkillGroupDO::getId)
                .eq(SkillGroupDO::getTenantId, tenantId)
                .in(SkillGroupDO::getId, distinctIds));
        List<Long> validIds = validGroups == null ? List.of() : validGroups.stream().map(SkillGroupDO::getId).toList();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        for (Long gid : validIds) {
            userSkillGroupMapper.insertIgnoreConflict(tenantId, userId, gid, now);
        }
        return validIds;
    }

    private UserSummaryVO buildSingleVO(Long tenantId, SysUserDO user, List<Long> groupIds) {
        List<String> groupNames = groupIds.isEmpty()
                ? List.of()
                : skillGroupMapper.selectList(new LambdaQueryWrapper<SkillGroupDO>()
                                .select(SkillGroupDO::getGroupName)
                                .eq(SkillGroupDO::getTenantId, tenantId)
                                .in(SkillGroupDO::getId, groupIds))
                        .stream()
                        .map(SkillGroupDO::getGroupName)
                        .toList();
        return UserSummaryVO.builder()
                .id(user.getId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .role(user.getRole())
                .status(user.getStatus())
                .skillGroupIds(groupIds)
                .skillGroupNames(groupNames)
                .createTime(user.getCreateTime())
                .build();
    }

    private String normalizeRole(String raw) {
        String r = raw.trim().toUpperCase();
        if (!VALID_ROLES.contains(r)) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid role: " + raw);
        }
        return r;
    }

    private String normalizeStatus(String raw) {
        String s = raw.trim().toUpperCase();
        if (!VALID_STATUSES.contains(s)) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid status: " + raw);
        }
        return s;
    }
}
