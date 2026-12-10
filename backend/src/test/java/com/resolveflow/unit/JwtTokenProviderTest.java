package com.resolveflow.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AclContext;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.security.JwtTokenProvider;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JWT 签名与 issuer 强校验及 ACL 标签计算单元测试。 */
class JwtTokenProviderTest {

    @Test
    void shouldGenerateAndValidateTokenAndRejectWrongIssuer() {
        ResolveFlowProperties propsA = buildProps("resolveflow-auth");
        ResolveFlowProperties propsB = buildProps("rogue-issuer");

        JwtTokenProvider providerA = new JwtTokenProvider(propsA);
        JwtTokenProvider providerB = new JwtTokenProvider(propsB);

        AuthUser user = new AuthUser(
                10L, 1L, "agent_pay", "支付一线", "L1_AGENT", List.of(2L), List.of("PAYMENT_BILLING"));

        String token = providerA.generateToken(user);
        AuthUser parsed = providerA.parseAndValidate(token);
        assertThat(parsed.userId()).isEqualTo(10L);
        assertThat(parsed.tenantId()).isEqualTo(1L);
        assertThat(parsed.role()).isEqualTo("L1_AGENT");
        assertThat(parsed.skillGroupCodes()).containsExactly("PAYMENT_BILLING");

        assertThatThrownBy(() -> providerB.parseAndValidate(token))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCodeEnum.INVALID_TOKEN_ISSUER);
    }

    @Test
    void shouldComputeStrictAclTagsByRole() {
        AuthUser customer = new AuthUser(1L, 1L, "c1", "客户", "CUSTOMER", List.of(2L), List.of("PAYMENT_BILLING"));
        assertThat(AclContext.fromAuthUser(customer).allowedAclTags()).containsExactly("PUBLIC");

        AuthUser l1 = new AuthUser(2L, 1L, "a1", "客服", "L1_AGENT", List.of(2L), List.of("PAYMENT_BILLING"));
        assertThat(AclContext.fromAuthUser(l1).allowedAclTags())
                .containsExactly("PUBLIC", "GROUP:PAYMENT_BILLING");

        AuthUser l2 = new AuthUser(3L, 1L, "e1", "专家", "L2_EXPERT", List.of(2L), List.of("PAYMENT_BILLING"));
        assertThat(AclContext.fromAuthUser(l2).allowedAclTags())
                .containsExactly("PUBLIC", "GROUP:PAYMENT_BILLING", "EXPERT");
    }

    private ResolveFlowProperties buildProps(String issuer) {
        ResolveFlowProperties props = new ResolveFlowProperties();
        props.getSecurity().setJwtSecret("resolveflow_unit_test_secret_key_at_least_32_bytes_long");
        props.getSecurity().setJwtIssuer(issuer);
        props.getSecurity().setJwtTtlSeconds(3600L);
        return props;
    }
}
