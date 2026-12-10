package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AclContext;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.mapper.UserSkillGroupMapper;
import com.resolveflow.model.dto.ChangePasswordDTO;
import com.resolveflow.model.dto.LoginDTO;
import com.resolveflow.model.dto.RegisterCustomerDTO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TenantDO;
import com.resolveflow.model.vo.CurrentUserVO;
import com.resolveflow.model.vo.LoginVO;
import com.resolveflow.security.JwtTokenProvider;
import com.resolveflow.service.AuthService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 认证服务实现，负责多租户登录校验、技能组加载与 JWT 签发。 */
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final TenantMapper tenantMapper;
    private final SysUserMapper sysUserMapper;
    private final UserSkillGroupMapper userSkillGroupMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    @Override
    public LoginVO login(LoginDTO dto) {
        TenantDO tenant = tenantMapper.selectOne(new LambdaQueryWrapper<TenantDO>()
                .select(TenantDO::getId, TenantDO::getTenantCode, TenantDO::getStatus)
                .eq(TenantDO::getTenantCode, dto.getTenantCode().trim())
                .eq(TenantDO::getStatus, "ACTIVE"));
        if (tenant == null) {
            throw new BusinessException(ErrorCodeEnum.INVALID_CREDENTIALS, "Tenant not found or suspended");
        }

        SysUserDO user = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(
                        SysUserDO::getId,
                        SysUserDO::getTenantId,
                        SysUserDO::getUsername,
                        SysUserDO::getPasswordHash,
                        SysUserDO::getDisplayName,
                        SysUserDO::getRole,
                        SysUserDO::getStatus)
                .eq(SysUserDO::getTenantId, tenant.getId())
                .eq(SysUserDO::getUsername, dto.getUsername().trim())
                .eq(SysUserDO::getStatus, "ACTIVE"));
        if (user == null || !passwordEncoder.matches(dto.getPassword(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCodeEnum.INVALID_CREDENTIALS, "Username or password mismatch");
        }

        List<SkillGroupDO> groups = userSkillGroupMapper.listActiveSkillGroupsByUser(tenant.getId(), user.getId());
        List<Long> groupIds = groups.stream().map(SkillGroupDO::getId).toList();
        List<String> groupCodes = groups.stream().map(SkillGroupDO::getGroupCode).toList();

        AuthUser authUser = new AuthUser(
                user.getId(),
                user.getTenantId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getRole(),
                groupIds,
                groupCodes);
        return buildLoginVO(authUser);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LoginVO registerCustomer(RegisterCustomerDTO dto) {
        String tenantCode = dto.getTenantCode().trim();
        TenantDO tenant = tenantMapper.selectOne(new LambdaQueryWrapper<TenantDO>()
                .select(TenantDO::getId, TenantDO::getTenantCode, TenantDO::getStatus)
                .eq(TenantDO::getTenantCode, tenantCode)
                .eq(TenantDO::getStatus, "ACTIVE"));
        if (tenant == null) {
            throw new BusinessException(
                    ErrorCodeEnum.NOT_FOUND,
                    "Tenant not found: " + tenantCode,
                    "未找到对应的企业空间，请核对空间标识");
        }

        String username = dto.getUsername().trim();
        SysUserDO existing = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId)
                .eq(SysUserDO::getTenantId, tenant.getId())
                .eq(SysUserDO::getUsername, username)
                .last("LIMIT 1"));
        if (existing != null) {
            throw new BusinessException(
                    ErrorCodeEnum.CONCURRENT_CONFLICT,
                    "Username already exists: " + username,
                    "该用户名已被占用，请更换其他用户名");
        }

        // 自助注册接口强制限定为 CUSTOMER：严禁通过注册入口创建内部客服或专家账号以防越权提权。
        SysUserDO newUser = new SysUserDO();
        newUser.setTenantId(tenant.getId());
        newUser.setUsername(username);
        newUser.setDisplayName(dto.getDisplayName().trim());
        newUser.setPasswordHash(passwordEncoder.encode(dto.getPassword()));
        newUser.setRole("CUSTOMER");
        newUser.setStatus("ACTIVE");
        sysUserMapper.insert(newUser);

        AuthUser authUser = new AuthUser(
                newUser.getId(),
                tenant.getId(),
                newUser.getUsername(),
                newUser.getDisplayName(),
                newUser.getRole(),
                List.of(),
                List.of());
        return buildLoginVO(authUser);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changePassword(ChangePasswordDTO dto) {
        AuthUser currentUser = UserContextHolder.requireCurrentUser();
        SysUserDO user = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId, SysUserDO::getPasswordHash, SysUserDO::getDisplayName)
                .eq(SysUserDO::getId, currentUser.userId())
                .eq(SysUserDO::getTenantId, currentUser.tenantId()));
        if (user == null || !passwordEncoder.matches(dto.getOldPassword(), user.getPasswordHash())) {
            throw new BusinessException(
                    ErrorCodeEnum.BAD_REQUEST,
                    "Original password mismatch",
                    "原密码不正确，请重新输入");
        }

        user.setPasswordHash(passwordEncoder.encode(dto.getNewPassword()));
        if (dto.getDisplayName() != null && !dto.getDisplayName().isBlank()) {
            user.setDisplayName(dto.getDisplayName().trim());
        }
        sysUserMapper.updateById(user);
    }

    private LoginVO buildLoginVO(AuthUser authUser) {
        String token = jwtTokenProvider.generateToken(authUser);
        return LoginVO.builder()
                .accessToken(token)
                .tokenType("Bearer")
                .expiresInSeconds(jwtTokenProvider.getTtlSeconds())
                .user(toCurrentUserVO(authUser))
                .build();
    }

    @Override
    public CurrentUserVO getCurrentUser() {
        AuthUser current = UserContextHolder.requireCurrentUser();
        SysUserDO freshUser = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUserDO>()
                .select(SysUserDO::getId, SysUserDO::getDisplayName, SysUserDO::getRole)
                .eq(SysUserDO::getId, current.userId())
                .eq(SysUserDO::getTenantId, current.tenantId()));
        if (freshUser == null) {
            return toCurrentUserVO(current);
        }
        AuthUser refreshed = new AuthUser(
                current.userId(),
                current.tenantId(),
                current.username(),
                freshUser.getDisplayName(),
                freshUser.getRole(),
                current.skillGroupIds(),
                current.skillGroupCodes());
        return toCurrentUserVO(refreshed);
    }

    private CurrentUserVO toCurrentUserVO(AuthUser user) {
        AclContext aclContext = AclContext.fromAuthUser(user);
        return CurrentUserVO.builder()
                .userId(user.userId())
                .tenantId(user.tenantId())
                .username(user.username())
                .displayName(user.displayName())
                .role(user.role())
                .skillGroupIds(user.skillGroupIds())
                .skillGroupCodes(user.skillGroupCodes())
                .allowedAclTags(aclContext.allowedAclTags())
                .build();
    }
}
