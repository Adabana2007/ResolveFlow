package com.resolveflow.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.common.constant.SecurityConstants;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 请求级 JWT 认证过滤器，负责注入 Spring Security 与 ThreadLocal 上下文并在请求结束时强制清理。 */
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider jwtTokenProvider;
    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader(SecurityConstants.AUTHORIZATION_HEADER);
        try {
            if (header != null && header.startsWith(SecurityConstants.BEARER_PREFIX)) {
                String token = header.substring(SecurityConstants.BEARER_PREFIX.length()).trim();
                AuthUser authUser = jwtTokenProvider.parseAndValidate(token);
                UserContextHolder.set(authUser);

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                authUser,
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_" + authUser.role())));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
            filterChain.doFilter(request, response);
        } catch (BusinessException ex) {
            SecurityContextHolder.clearContext();
            writeUnauthorizedResponse(response, ex);
        } finally {
            // 无论业务成功或异常都必须清理 ThreadLocal：防止 Servlet 线程池复用导致跨用户身份串号。
            UserContextHolder.clear();
        }
    }

    private void writeUnauthorizedResponse(HttpServletResponse response, BusinessException ex) throws IOException {
        response.setStatus(ex.getErrorCode().getHttpStatus().value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiResponse<Void> body = ApiResponse.fail(ex.getErrorCode(), ex.getMessage(), ex.getUserMessage());
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
