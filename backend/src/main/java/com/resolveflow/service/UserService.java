package com.resolveflow.service;

import com.resolveflow.model.dto.CreateUserDTO;
import com.resolveflow.model.dto.UpdateUserDTO;
import com.resolveflow.model.vo.UserSummaryVO;
import java.util.List;

/** 租户成员与组织权限管理服务接口。 */
public interface UserService {

    /** 查询本租户成员列表；staffOnly=true 时仅返回可接单的内部成员（客服/专家/管理员）。 */
    List<UserSummaryVO> listUsers(boolean staffOnly);

    UserSummaryVO createUser(CreateUserDTO dto);

    UserSummaryVO updateUser(Long userId, UpdateUserDTO dto);
}
