package com.resolveflow.controller;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.model.dto.CreateUserDTO;
import com.resolveflow.model.dto.UpdateUserDTO;
import com.resolveflow.model.vo.UserSummaryVO;
import com.resolveflow.service.UserService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 团队成员与组织权限管理控制器。 */
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @GetMapping
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<List<UserSummaryVO>> listUsers(
            @RequestParam(defaultValue = "false") boolean staffOnly) {
        return ApiResponse.ok(userService.listUsers(staffOnly));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserSummaryVO> createUser(@Valid @RequestBody CreateUserDTO dto) {
        return ApiResponse.ok(userService.createUser(dto));
    }

    @PutMapping("/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserSummaryVO> updateUser(
            @PathVariable Long userId,
            @Valid @RequestBody UpdateUserDTO dto) {
        return ApiResponse.ok(userService.updateUser(userId, dto));
    }
}
