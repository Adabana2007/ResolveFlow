package com.resolveflow.controller;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.model.dto.ChangePasswordDTO;
import com.resolveflow.model.dto.LoginDTO;
import com.resolveflow.model.dto.RegisterCustomerDTO;
import com.resolveflow.model.vo.CurrentUserVO;
import com.resolveflow.model.vo.LoginVO;
import com.resolveflow.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 认证、客户自助注册与个人密码管理控制器。 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping("/login")
    public ApiResponse<LoginVO> login(@Valid @RequestBody LoginDTO dto) {
        return ApiResponse.ok(authService.login(dto));
    }

    @PostMapping("/register")
    public ApiResponse<LoginVO> registerCustomer(@Valid @RequestBody RegisterCustomerDTO dto) {
        return ApiResponse.ok(authService.registerCustomer(dto));
    }

    @PutMapping("/password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody ChangePasswordDTO dto) {
        authService.changePassword(dto);
        return ApiResponse.ok();
    }

    @GetMapping("/me")
    public ApiResponse<CurrentUserVO> me() {
        return ApiResponse.ok(authService.getCurrentUser());
    }
}
