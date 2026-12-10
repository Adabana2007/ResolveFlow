package com.resolveflow.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.resolveflow.domain.enums.TicketPriorityEnum;
import com.resolveflow.domain.sla.SlaPolicyCalculator;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.ApprovalTicketMapper;
import com.resolveflow.mapper.KbArticleMapper;
import com.resolveflow.mapper.KbDraftMapper;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.mapper.TicketCommentMapper;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.mapper.UserSkillGroupMapper;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.ApprovalTicketDO;
import com.resolveflow.model.entity.KbArticleDO;
import com.resolveflow.model.entity.KbDraftDO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TenantDO;
import com.resolveflow.model.entity.TicketCommentDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 本地与公网演示环境幂等种子数据初始化器，仅在 resolveflow.demo.seed-enabled=true 时运行。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "resolveflow.demo", name = "seed-enabled", havingValue = "true")
public class DemoDataSeeder implements ApplicationRunner {

    private static final String DEMO_TENANT_CODE = "acme";
    private static final String DEMO_PASSWORD = "Pass1234!";

    private final TenantMapper tenantMapper;
    private final SysUserMapper sysUserMapper;
    private final SkillGroupMapper skillGroupMapper;
    private final UserSkillGroupMapper userSkillGroupMapper;
    private final TicketMapper ticketMapper;
    private final TicketCommentMapper ticketCommentMapper;
    private final TicketEventLogMapper ticketEventLogMapper;
    private final ApprovalTicketMapper approvalTicketMapper;
    private final KbArticleMapper kbArticleMapper;
    private final KbDraftMapper kbDraftMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final PasswordEncoder passwordEncoder;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void run(ApplicationArguments args) {
        // 幂等检查：租户 acme 已存在时直接跳过，避免重复灌入演示数据。
        TenantDO existing = tenantMapper.selectOne(new LambdaQueryWrapper<TenantDO>()
                .select(TenantDO::getId)
                .eq(TenantDO::getTenantCode, DEMO_TENANT_CODE)
                .last("LIMIT 1"));
        if (existing != null) {
            return;
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        TenantDO tenant = new TenantDO();
        tenant.setTenantCode(DEMO_TENANT_CODE);
        tenant.setTenantName("Acme Cloud Tech (Demo)");
        tenant.setDailyTokenQuota(500_000);
        tenant.setStatus("ACTIVE");
        tenantMapper.insert(tenant);
        Long tenantId = tenant.getId();

        SkillGroupDO payGroup = createGroup(tenantId, "PAYMENT_BILLING", "支付与清结算组", "支付网关、异步回调、对账与退款");
        SkillGroupDO authGroup = createGroup(tenantId, "AUTH_ACCOUNT", "认证与账号安全组", "JWT、OAuth2、RBAC 与 SSO 登录");
        SkillGroupDO apiGroup = createGroup(tenantId, "API_BACKEND", "核心接口与后端组", "微服务超时、连接池与 SQL 慢查询");
        SkillGroupDO infraGroup = createGroup(tenantId, "INFRA_DEPLOY", "基础设施与中间件组", "K8s、RabbitMQ、Redis 与 Milvus");

        SysUserDO customer = createUser(tenantId, "customer", "林晓明（企业客户）", "CUSTOMER");
        SysUserDO l1Pay = createUser(tenantId, "l1_pay", "陈佳宁（支付一线）", "L1_AGENT");
        SysUserDO l1Auth = createUser(tenantId, "l1_auth", "周子涵（认证一线）", "L1_AGENT");
        SysUserDO l2Expert = createUser(tenantId, "l2_expert", "陆远航（L2 架构专家）", "L2_EXPERT");
        SysUserDO admin = createUser(tenantId, "admin", "系统管理员", "ADMIN");

        userSkillGroupMapper.insertIgnoreConflict(tenantId, l1Pay.getId(), payGroup.getId(), now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, l1Auth.getId(), authGroup.getId(), now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, l2Expert.getId(), payGroup.getId(), now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, l2Expert.getId(), authGroup.getId(), now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, l2Expert.getId(), apiGroup.getId(), now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, l2Expert.getId(), infraGroup.getId(), now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, admin.getId(), payGroup.getId(), now);

        // 演示知识库条目（覆盖 PUBLIC / GROUP / EXPERT 三级 ACL）
        KbArticleDO payArticle = createKbArticle(
                tenantId,
                "ERR_PAY_50402 支付网关异步回调超时与签名核验手册",
                "# ERR_PAY_50402 支付网关异步回调超时\n\n"
                        + "## 现象\n第三方支付异步回调连续超时，订单停留在 PAYING 状态。\n\n"
                        + "## 根因\n验签公钥缓存未刷新或上游代理超时时间短于 10s。\n\n"
                        + "## 解决方案\n1. 检查回调日志中的时间戳偏移。\n2. 手动触发商户公钥刷新并补发对账任务。",
                "GROUP",
                "[\"GROUP:PAYMENT_BILLING\"]");
        createKbArticle(
                tenantId,
                "ERR_AUTH_40108 JWT Issuer 校验失败与时钟漂移排查",
                "# ERR_AUTH_40108 JWT Issuer 校验失败\n\n"
                        + "## 现象\n多机房切换后接口批量返回 401 Unauthorized。\n\n"
                        + "## 解决方案\n核对网关与认证中心 JWT_ISSUER 配置一致性并开启 NTP 同步。",
                "GROUP",
                "[\"GROUP:AUTH_ACCOUNT\"]");
        createKbArticle(
                tenantId,
                "核心资金异常 P0 应急熔断与补偿审批规范（专家机密）",
                "# P0 资金异常应急熔断规范\n\n"
                        + "## 适用范围\n仅限 L2 专家与管理员查阅。涉及通道批量退款与 P0 升级必须走 HITL 人工审批留痕。",
                "EXPERT",
                "[\"EXPERT\"]");

        // 演示工单 1：待抢单池（P1 支付回调故障）
        TicketDO t1 = createTicket(
                tenantId,
                "RF-20261210-1001",
                "ERR_PAY_50402 支付网关异步回调超时导致 VIP 商户订单卡单",
                "下午 14:20 起华东大区大客户支付回调连续报 ERR_PAY_50402，约 32 笔订单卡在待确认状态，急需排查并评估是否升级 P0。",
                "2026-12-10T06:21:08Z ERROR PaymentCallbackController - ERR_PAY_50402 upstream gateway verify timeout (5040ms)",
                customer.getId(),
                null,
                payGroup.getId(),
                "PENDING_CLAIM",
                TicketPriorityEnum.P1,
                "{\"summary\":\"命中支付回调超时特征 ERR_PAY_50402，已自动路由至支付与清结算组\",\"confidence\":0.94,\"suspectedErrorCodes\":[\"ERR_PAY_50402\"]}",
                now);
        insertEvent(tenantId, t1.getId(), "TICKET_TRIAGED", "TRIAGING", "PENDING_CLAIM", "AI");

        // 演示工单 2：排查中（待 AI 流式诊断）
        TicketDO t2 = createTicket(
                tenantId,
                "RF-20261210-1002",
                "ERR_AUTH_40108 多节点切换后部分用户 Token 校验失败",
                "灰度发布后约 5% 客户接口返回 401，错误码 ERR_AUTH_40108，刷新重新登录后暂时恢复。",
                "WARN JwtAuthenticationFilter - ERR_AUTH_40108 invalid jwt issuer expected=resolveflow-auth",
                customer.getId(),
                l1Auth.getId(),
                authGroup.getId(),
                "IN_PROGRESS",
                TicketPriorityEnum.P2,
                "{\"summary\":\"疑似 JWT Issuer 或密钥轮转不同步，归属认证与账号安全组\",\"confidence\":0.91,\"suspectedErrorCodes\":[\"ERR_AUTH_40108\"]}",
                now);
        insertEvent(tenantId, t2.getId(), "TICKET_CLAIMED", "PENDING_CLAIM", "IN_PROGRESS", "USER");

        // 演示工单 3：等待高危审批（配套一条 PENDING approval_ticket）
        TicketDO t3 = createTicket(
                tenantId,
                "RF-20261210-1003",
                "核心渠道批量扣款重复回调请求升级 P0 并触发风控补偿",
                "客户反馈同一订单扣款两次，AI 诊断建议立即升级 P0 并联动清结算补偿。",
                "ERROR SettlementGuard - ERR_PAY_50402 duplicate callback settlement conflict",
                customer.getId(),
                l1Pay.getId(),
                payGroup.getId(),
                "WAITING_APPROVAL",
                TicketPriorityEnum.P0,
                null,
                now);

        ApprovalTicketDO approval = new ApprovalTicketDO();
        approval.setTenantId(tenantId);
        approval.setTicketId(t3.getId());
        approval.setActionType("ESCALATE_P0");
        approval.setActionPayload("{\"targetPriority\":\"P0\",\"reason\":\"VIP 商户重复扣款风险\",\"affectedOrders\":12}");
        approval.setLanggraphThreadId("demo-hitl-thread-1003");
        approval.setStatus("PENDING");
        approval.setRequesterId(l1Pay.getId());
        approval.setVersion(0);
        approvalTicketMapper.insert(approval);

        // 演示工单 4：已结单 + 一条待专家 Diff 审核的 UPDATE 型 SOP 草稿
        TicketDO t4 = createTicket(
                tenantId,
                "RF-20261210-1004",
                "ERR_PAY_50402 回调超时新增 Redis 分布式验签缓存穿透根因",
                "排查发现除公钥缓存外，大促期间 Redis 验签缓存击穿也会诱发 ERR_PAY_50402。",
                "ERROR ERR_PAY_50402 redis cache stampede on merchant public key",
                customer.getId(),
                l2Expert.getId(),
                payGroup.getId(),
                "CLOSED",
                TicketPriorityEnum.P1,
                null,
                now);
        TicketCommentDO c4 = new TicketCommentDO();
        c4.setTenantId(tenantId);
        c4.setTicketId(t4.getId());
        c4.setAuthorId(l2Expert.getId());
        c4.setVisibility("INTERNAL");
        c4.setContent("为商户公钥增加本地 Caffeine 一级缓存 + 随机 TTL 防雪崩后，回调 P99 从 5200ms 降至 48ms。");
        ticketCommentMapper.insert(c4);

        KbDraftDO draft = new KbDraftDO();
        draft.setTenantId(tenantId);
        draft.setSourceTicketId(t4.getId());
        draft.setTitle("ERR_PAY_50402 支付网关异步回调超时与缓存击穿排查 SOP（修订版）");
        draft.setStructuredSop("{\"title\":\"ERR_PAY_50402 支付网关异步回调超时与缓存击穿排查 SOP（修订版）\","
                + "\"symptom\":\"第三方支付异步回调连续超时，订单停留在 PAYING 状态，大促高峰期尤为明显。\","
                + "\"rootCause\":\"1. 验签公钥缓存未刷新；2. 高峰期 Redis 验签缓存击穿导致批量回源验签阻塞。\","
                + "\"troubleshootingSteps\":[\"检查回调日志中的时间戳偏移与 P99 耗时\",\"核查 Redis 商户公钥 Key 命中率\",\"开启本地 Caffeine 一级缓存并设置随机 TTL\"],"
                + "\"resolution\":\"手动刷新商户公钥并启用二级缓存防雪崩，同时补发对账任务。\","
                + "\"errorCodes\":[\"ERR_PAY_50402\"],\"suggestedAclTags\":[\"GROUP:PAYMENT_BILLING\"],\"piiRedactedCount\":3}");
        draft.setDedupAction("UPDATE");
        draft.setMatchedArticleId(payArticle.getId());
        draft.setSimilarityScore(new BigDecimal("0.8640"));
        draft.setReviewStatus("PENDING");
        draft.setVersion(0);
        kbDraftMapper.insert(draft);

        // 演示 AI 调用成本台账样本
        seedAiLog(tenantId, t1.getId(), l1Pay.getId(), "4bf92f3577b34da6a3ce929d0e0e4701", "TRIAGE", "qwen-turbo", 410, 120, 380, "SUCCESS");
        seedAiLog(tenantId, t2.getId(), l1Auth.getId(), "4bf92f3577b34da6a3ce929d0e0e4702", "DIAGNOSE", "qwen-plus", 1420, 480, 1650, "SUCCESS");
        seedAiLog(tenantId, t4.getId(), l2Expert.getId(), "4bf92f3577b34da6a3ce929d0e0e4703", "EVOLVE", "qwen-plus", 960, 340, 1120, "SUCCESS");
        seedAiLog(tenantId, t4.getId(), l2Expert.getId(), "4bf92f3577b34da6a3ce929d0e0e4704", "KB_PUBLISH", "text-embedding-v3", 280, 0, 145, "SUCCESS");

        log.info("ResolveFlow demo seed initialized for tenant={} (5 users, 4 skill groups, 4 tickets, 3 KB articles, 1 pending approval, 1 pending SOP diff draft)",
                DEMO_TENANT_CODE);
    }

    private SkillGroupDO createGroup(Long tenantId, String code, String name, String desc) {
        SkillGroupDO g = new SkillGroupDO();
        g.setTenantId(tenantId);
        g.setGroupCode(code);
        g.setGroupName(name);
        g.setDescription(desc);
        g.setStatus("ACTIVE");
        skillGroupMapper.insert(g);
        return g;
    }

    private SysUserDO createUser(Long tenantId, String username, String displayName, String role) {
        SysUserDO u = new SysUserDO();
        u.setTenantId(tenantId);
        u.setUsername(username);
        u.setDisplayName(displayName);
        u.setPasswordHash(passwordEncoder.encode(DEMO_PASSWORD));
        u.setRole(role);
        u.setStatus("ACTIVE");
        sysUserMapper.insert(u);
        return u;
    }

    private KbArticleDO createKbArticle(
            Long tenantId, String title, String contentMd, String scope, String aclTagsJson) {
        KbArticleDO a = new KbArticleDO();
        a.setTenantId(tenantId);
        a.setTitle(title);
        a.setContentMd(contentMd);
        a.setVisibilityScope(scope);
        a.setAclTags(aclTagsJson);
        a.setActiveVersion(1);
        a.setReuseCount(3);
        a.setStatus("ACTIVE");
        a.setVersion(0);
        kbArticleMapper.insert(a);
        return a;
    }

    private TicketDO createTicket(
            Long tenantId,
            String ticketNo,
            String title,
            String desc,
            String errLog,
            Long creatorId,
            Long assigneeId,
            Long skillGroupId,
            String status,
            TicketPriorityEnum priority,
            String triagePayload,
            OffsetDateTime now) {
        SlaPolicyCalculator.SlaDeadlines deadlines = SlaPolicyCalculator.calculate(priority, now);
        TicketDO t = new TicketDO();
        t.setTenantId(tenantId);
        t.setTicketNo(ticketNo);
        t.setTitle(title);
        t.setDescription(desc);
        t.setErrorLog(errLog);
        t.setCreatorId(creatorId);
        t.setAssigneeId(assigneeId);
        t.setSkillGroupId(skillGroupId);
        t.setStatus(status);
        t.setPriority(priority.name());
        t.setTriagePayload(triagePayload);
        t.setSlaResponseDue(deadlines.responseDue());
        t.setSlaResolveDue(deadlines.resolveDue());
        t.setSlaEscalated(Boolean.FALSE);
        t.setVersion(0);
        ticketMapper.insert(t);
        return t;
    }

    private void insertEvent(
            Long tenantId, Long ticketId, String type, String from, String to, String opType) {
        TicketEventLogDO logRow = new TicketEventLogDO();
        logRow.setTenantId(tenantId);
        logRow.setTicketId(ticketId);
        logRow.setEventType(type);
        logRow.setFromStatus(from);
        logRow.setToStatus(to);
        logRow.setOperatorType(opType);
        logRow.setDetailPayload("{\"seeded\":true}");
        ticketEventLogMapper.insert(logRow);
    }

    private void seedAiLog(
            Long tenantId,
            Long ticketId,
            Long userId,
            String traceId,
            String scene,
            String model,
            int promptTokens,
            int completionTokens,
            int latencyMs,
            String status) {
        AiCallLogDO row = new AiCallLogDO();
        row.setTenantId(tenantId);
        row.setTicketId(ticketId);
        row.setUserId(userId);
        row.setTraceId(traceId);
        row.setScene(scene);
        row.setModelName(model);
        row.setPromptTokens(promptTokens);
        row.setCompletionTokens(completionTokens);
        row.setTotalTokens(promptTokens + completionTokens);
        row.setLatencyMs(latencyMs);
        row.setStatus(status);
        aiCallLogMapper.insert(row);
    }
}
