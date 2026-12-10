package com.resolveflow.security;

import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.config.ResolveFlowProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.IncorrectClaimException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MissingClaimException;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Component;

/** JWT 令牌签发与验签组件，强制校验 HMAC 签名、过期时间与固定 issuer。 */
@Component
public class JwtTokenProvider {

    private final SecretKey secretKey;
    private final String issuer;
    private final long ttlSeconds;

    public JwtTokenProvider(ResolveFlowProperties properties) {
        String rawSecret = properties.getSecurity().getJwtSecret();
        if (rawSecret == null || rawSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT secret must be at least 32 bytes for HS256");
        }
        this.secretKey = Keys.hmacShaKeyFor(rawSecret.getBytes(StandardCharsets.UTF_8));
        this.issuer = properties.getSecurity().getJwtIssuer();
        this.ttlSeconds = properties.getSecurity().getJwtTtlSeconds();
    }

    /** 基于权威身份上下文签发携带租户、角色与技能组声明的 JWT。 */
    public String generateToken(AuthUser user) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(ttlSeconds);
        return Jwts.builder()
                .issuer(issuer)
                .subject(String.valueOf(user.userId()))
                .claim("tenantId", user.tenantId())
                .claim("username", user.username())
                .claim("displayName", user.displayName())
                .claim("role", user.role())
                .claim("skillGroupIds", user.skillGroupIds())
                .claim("skillGroupCodes", user.skillGroupCodes())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .signWith(secretKey)
                .compact();
    }

    /** 校验签名、有效期与 issuer 并还原 AuthUser；校验不通过抛出 401 业务异常。 */
    public AuthUser parseAndValidate(String token) {
        try {
            // 强制 requireIssuer：防止跨环境或伪造签发方的令牌混入控制面。
            Claims claims = Jwts.parser()
                    .requireIssuer(issuer)
                    .verifyWith(secretKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            Long userId = Long.parseLong(claims.getSubject());
            Long tenantId = claims.get("tenantId", Number.class).longValue();
            String username = claims.get("username", String.class);
            String displayName = claims.get("displayName", String.class);
            String role = claims.get("role", String.class);

            List<Long> skillGroupIds = toLongList(claims.get("skillGroupIds", List.class));
            List<String> skillGroupCodes = toStringList(claims.get("skillGroupCodes", List.class));

            return new AuthUser(userId, tenantId, username, displayName, role, skillGroupIds, skillGroupCodes);
        } catch (IncorrectClaimException | MissingClaimException ex) {
            throw new BusinessException(
                    ErrorCodeEnum.INVALID_TOKEN_ISSUER,
                    "JWT issuer validation failed: " + ex.getMessage());
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BusinessException(
                    ErrorCodeEnum.UNAUTHORIZED,
                    "JWT validation failed: " + ex.getMessage());
        }
    }

    public long getTtlSeconds() {
        return ttlSeconds;
    }

    private List<Long> toLongList(List<?> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().map(item -> ((Number) item).longValue()).toList();
    }

    private List<String> toStringList(List<?> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().map(String::valueOf).toList();
    }
}
