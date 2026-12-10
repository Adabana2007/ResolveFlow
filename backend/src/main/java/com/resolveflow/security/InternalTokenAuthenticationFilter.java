package com.resolveflow.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.constant.SecurityConstants;
import com.resolveflow.config.ResolveFlowProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 保护 /internal/mcp/** 只读端点：恒定时间校验 X-Internal-Token 并强制要求 X-Tenant-Id。 */
@Component
@RequiredArgsConstructor
public class InternalTokenAuthenticationFilter extends OncePerRequestFilter {

    private static final String INTERNAL_PREFIX = "/internal/mcp/";

    private final ResolveFlowProperties properties;
    private final ObjectMapper objectMapper;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(INTERNAL_PREFIX);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String provided = request.getHeader(SecurityConstants.INTERNAL_TOKEN_HEADER);
        String expected = properties.getSecurity().getInternalToken();

        // 恒定时间字节比对共享令牌：防止时序侧信道泄露内部认证凭据。
        boolean validToken = provided != null
                && expected != null
                && MessageDigest.isEqual(
                        provided.getBytes(StandardCharsets.UTF_8),
                        expected.getBytes(StandardCharsets.UTF_8));
        if (!validToken) {
            writeError(response, ErrorCodeEnum.UNAUTHORIZED, "Invalid or missing X-Internal-Token");
            return;
        }

        String tenantHeader = request.getHeader(SecurityConstants.TENANT_ID_HEADER);
        if (tenantHeader == null || tenantHeader.isBlank()) {
            writeError(response, ErrorCodeEnum.MISSING_HEADER, "Missing required header: X-Tenant-Id");
            return;
        }

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "internal-mcp-client",
                null,
                List.of(new SimpleGrantedAuthority("ROLE_INTERNAL_MCP")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        filterChain.doFilter(request, response);
    }

    private void writeError(HttpServletResponse response, ErrorCodeEnum code, String detail) throws IOException {
        response.setStatus(code.getHttpStatus().value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(
                ApiResponse.fail(code, detail, code.getDefaultUserMessage())));
    }
}
