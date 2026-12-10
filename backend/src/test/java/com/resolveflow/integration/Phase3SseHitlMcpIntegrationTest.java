package com.resolveflow.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.manager.RateLimitQuotaManager;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.ApprovalTicketMapper;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.mapper.TicketCommentMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.mapper.UserSkillGroupMapper;
import com.resolveflow.messaging.OutboxRelayScheduler;
import com.resolveflow.model.dto.CopilotDiagnoseRequestDTO;
import com.resolveflow.model.dto.CreateTicketDTO;
import com.resolveflow.model.dto.DecideApprovalDTO;
import com.resolveflow.model.dto.LoginDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.ApprovalTicketDO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TenantDO;
import com.resolveflow.model.entity.TicketCommentDO;
import com.resolveflow.model.entity.TicketDO;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Phase 3 Java 全链路集成测试：/internal/mcp/*、Redis Lua 限流配额、SSE 断连止损与 HITL 审批闭环。 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Phase3SseHitlMcpIntegrationTest {

    private static final String INTERNAL_SECRET = "phase3-java-internal-secret";
    private static final AtomicInteger RESUME_CALL_COUNT = new AtomicInteger(0);
    private static final AtomicBoolean SLOW_STREAM_MODE = new AtomicBoolean(false);
    private static volatile CountDownLatch upstreamCancelledLatch = new CountDownLatch(1);
    private static HttpServer aiServer;

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("resolveflow_phase3")
                    .withUsername("resolveflow")
                    .withPassword("test_pg_pwd");

    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8.10.2"))
                    .withCommand("redis-server", "--requirepass", "test_redis_pwd")
                    .withExposedPorts(6379);

    @Container
    static final RabbitMQContainer RABBITMQ =
            new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.3.6-management"));

    static {
        POSTGRES.start();
        REDIS.start();
        RABBITMQ.start();
        startAiContractServer();
    }

    private static void startAiContractServer() {
        try {
            aiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            aiServer.createContext("/v1/ai/diagnose/stream", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream os = exchange.getResponseBody()) {
                    if (SLOW_STREAM_MODE.get()) {
                        // 持续缓慢发送分片，直到 Java SseEmitter 取消上游导致写流抛 IOException。
                        try {
                            for (int i = 0; i < 60; i++) {
                                String evt = "event: token\ndata: {\"delta\":\"chunk-" + i + "\"}\n\n";
                                os.write(evt.getBytes(StandardCharsets.UTF_8));
                                os.flush();
                                Thread.sleep(150L);
                            }
                        } catch (IOException | InterruptedException ex) {
                            upstreamCancelledLatch.countDown();
                        }
                        return;
                    }

                    String sseBody = ""
                            + "event: step\ndata: {\"step\":\"acl_rag\",\"status\":\"completed\",\"message\":\"ok\"}\n\n"
                            + "event: token\ndata: {\"delta\":\"定位到支付回调超时\"}\n\n"
                            + "event: interrupt\ndata: {\"threadId\":\"thread-p3-001\",\"actionType\":\"ESCALATE_P0\","
                            + "\"reason\":\"VIP 客户受支付通道异常影响\",\"actionPayload\":{\"targetPriority\":\"P0\"}}\n\n"
                            + "event: done\ndata: {\"threadId\":\"thread-p3-001\",\"interrupted\":true,"
                            + "\"replyDraft\":\"您好，正在加急处理\",\"meta\":{\"modelName\":\"qwen-plus\","
                            + "\"promptTokens\":180,\"completionTokens\":60,\"totalTokens\":240,\"latencyMs\":310}}\n\n";
                    os.write(sseBody.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            });

            aiServer.createContext("/v1/ai/approvals/", exchange -> {
                RESUME_CALL_COUNT.incrementAndGet();
                String resp = """
                        {
                          "threadId": "thread-p3-001",
                          "status": "COMPLETED",
                          "finalDiagnosis": "[HITL 审批已通过] 已升级 P0 并联动二线专家排查",
                          "replyDraft": "您好，已为您升级 P0 紧急处理",
                          "meta": {"modelName": "qwen-plus", "promptTokens": 0, "completionTokens": 0, "totalTokens": 0, "latencyMs": 45}
                        }
                        """;
                byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            aiServer.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start Phase 3 AI contract server", ex);
        }
    }

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "test_redis_pwd");
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBITMQ::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBITMQ::getAdminPassword);
        registry.add("resolveflow.security.internal-token", () -> INTERNAL_SECRET);
        registry.add("resolveflow.ai.base-url", () -> "http://127.0.0.1:" + aiServer.getAddress().getPort());
        registry.add("resolveflow.ai.triage-enabled", () -> "false");
        registry.add("resolveflow.sla.scan-fixed-delay-ms", () -> "600000");
        registry.add("resolveflow.outbox.relay-fixed-delay-ms", () -> "600000");
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private TenantMapper tenantMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private SkillGroupMapper skillGroupMapper;
    @Autowired
    private UserSkillGroupMapper userSkillGroupMapper;
    @Autowired
    private TicketMapper ticketMapper;
    @Autowired
    private TicketCommentMapper ticketCommentMapper;
    @Autowired
    private ApprovalTicketMapper approvalTicketMapper;
    @Autowired
    private AiCallLogMapper aiCallLogMapper;
    @Autowired
    private OutboxRelayScheduler outboxRelayScheduler;
    @Autowired
    private RateLimitQuotaManager rateLimitQuotaManager;

    private Long tenantId;
    private Long customerId;
    private Long paymentGroupId;
    private String customerToken;
    private String agentToken;
    private String expertToken;

    @BeforeAll
    void initData() {
        TenantDO tenant = new TenantDO();
        tenant.setTenantCode("p3tenant");
        tenant.setTenantName("Phase 3 Tenant");
        tenant.setDailyTokenQuota(1000);
        tenant.setStatus("ACTIVE");
        tenantMapper.insert(tenant);
        this.tenantId = tenant.getId();

        SkillGroupDO payGroup = new SkillGroupDO();
        payGroup.setTenantId(tenantId);
        payGroup.setGroupCode("PAYMENT_BILLING");
        payGroup.setGroupName("支付组");
        payGroup.setStatus("ACTIVE");
        skillGroupMapper.insert(payGroup);
        this.paymentGroupId = payGroup.getId();

        String hash = passwordEncoder.encode("Pass123456!");
        SysUserDO customer = insertUser("p3_vip", "VIP 客户", "CUSTOMER", "VIP", hash);
        this.customerId = customer.getId();
        SysUserDO agent = insertUser("p3_l1", "支付一线", "L1_AGENT", "STANDARD", hash);
        SysUserDO expert = insertUser("p3_l2", "支付二线专家", "L2_EXPERT", "STANDARD", hash);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, agent.getId(), paymentGroupId, now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, expert.getId(), paymentGroupId, now);

        this.customerToken = login("p3tenant", "p3_vip", "Pass123456!");
        this.agentToken = login("p3tenant", "p3_l1", "Pass123456!");
        this.expertToken = login("p3tenant", "p3_l2", "Pass123456!");
    }

    @AfterAll
    void tearDown() {
        if (aiServer != null) {
            aiServer.stop(0);
        }
    }

    @Test
    void shouldSecureInternalMcpReadOnlyEndpoints() {
        // 缺少内部令牌 -> 401
        ResponseEntity<JsonNode> unauth = restTemplate.getForEntity(
                "/internal/mcp/customers/" + customerId + "/account",
                JsonNode.class);
        assertThat(unauth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 正确令牌但缺少 X-Tenant-Id -> 400
        HttpHeaders tokenOnly = new HttpHeaders();
        tokenOnly.set("X-Internal-Token", INTERNAL_SECRET);
        ResponseEntity<JsonNode> noTenant = restTemplate.exchange(
                "/internal/mcp/customers/" + customerId + "/account",
                HttpMethod.GET,
                new HttpEntity<>(tokenOnly),
                JsonNode.class);
        assertThat(noTenant.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 合法调用返回脱敏账号与服务健康状态
        HttpHeaders valid = new HttpHeaders();
        valid.set("X-Internal-Token", INTERNAL_SECRET);
        valid.set("X-Tenant-Id", String.valueOf(tenantId));
        ResponseEntity<JsonNode> accResp = restTemplate.exchange(
                "/internal/mcp/customers/" + customerId + "/account",
                HttpMethod.GET,
                new HttpEntity<>(valid),
                JsonNode.class);
        assertThat(accResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accResp.getBody().get("customerTier").asText()).isEqualTo("VIP");
        assertThat(accResp.getBody().has("passwordHash")).isFalse();

        ResponseEntity<JsonNode> healthResp = restTemplate.exchange(
                "/internal/mcp/services/health?serviceName=payment",
                HttpMethod.GET,
                new HttpEntity<>(valid),
                JsonNode.class);
        assertThat(healthResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(healthResp.getBody().at("/services/0/status").asText()).isEqualTo("DEGRADED");
    }

    @Test
    void shouldEnforceRedisLuaSlidingWindowRateLimitAndDailyQuota() {
        rateLimitQuotaManager.assertWithinRateLimit("unit:rl:" + tenantId, 2, 10_000L);
        rateLimitQuotaManager.assertWithinRateLimit("unit:rl:" + tenantId, 2, 10_000L);
        assertThatThrownBy(() -> rateLimitQuotaManager.assertWithinRateLimit("unit:rl:" + tenantId, 2, 10_000L))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCodeEnum.RATE_LIMITED);

        // 建一个配额为 500 的独立租户验证每日配额拦截
        TenantDO tightTenant = new TenantDO();
        tightTenant.setTenantCode("tight_quota");
        tightTenant.setTenantName("Tight Quota Tenant");
        tightTenant.setDailyTokenQuota(500);
        tightTenant.setStatus("ACTIVE");
        tenantMapper.insert(tightTenant);

        rateLimitQuotaManager.assertDailyQuotaAvailable(tightTenant.getId());
        rateLimitQuotaManager.consumeDailyTokens(tightTenant.getId(), 500);
        assertThatThrownBy(() -> rateLimitQuotaManager.assertDailyQuotaAvailable(tightTenant.getId()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCodeEnum.TOKEN_QUOTA_EXCEEDED);
    }

    @Test
    void shouldCompleteSseHitlInterruptApprovalAfterCommitResumeAndClientDisconnectStopLoss() throws Exception {
        // 1. 创建并抢占工单进入 IN_PROGRESS
        CreateTicketDTO createDto = new CreateTicketDTO();
        createDto.setTitle("VIP 支付回调超时 ERR_PAY_50402");
        createDto.setDescription("大促回调 5 秒超时");
        createDto.setErrorLog("ERR_PAY_50402");
        createDto.setPriority("P1");
        createDto.setSkillGroupId(paymentGroupId);

        ResponseEntity<JsonNode> created = restTemplate.exchange(
                "/api/v1/tickets",
                HttpMethod.POST,
                new HttpEntity<>(createDto, authHeaders(customerToken)),
                JsonNode.class);
        Long ticketId = created.getBody().at("/data/id").asLong();
        outboxRelayScheduler.relayPendingEvents();
        waitUntilTicketStatus(ticketId, "PENDING_CLAIM");

        ResponseEntity<JsonNode> claimed = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/claim",
                HttpMethod.POST,
                new HttpEntity<>(authHeaders(agentToken)),
                JsonNode.class);
        assertThat(claimed.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 2. 发起 SSE 流式诊断 -> 收到 interrupt 自动生成 approval_ticket 并切为 WAITING_APPROVAL
        SLOW_STREAM_MODE.set(false);
        CopilotDiagnoseRequestDTO diagDto = new CopilotDiagnoseRequestDTO();
        diagDto.setUserQuestion("请结合客户等级和服务状态排查");

        ResponseEntity<String> sseResp = restTemplate.exchange(
                "/api/v1/copilot/tickets/" + ticketId + "/diagnose/stream",
                HttpMethod.POST,
                new HttpEntity<>(diagDto, authHeaders(agentToken)),
                String.class);
        assertThat(sseResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sseResp.getBody()).contains("event:interrupt", "thread-p3-001", "event:done");

        ApprovalTicketDO approval = approvalTicketMapper.selectOne(new LambdaQueryWrapper<ApprovalTicketDO>()
                .eq(ApprovalTicketDO::getLanggraphThreadId, "thread-p3-001"));
        assertThat(approval).isNotNull();
        assertThat(approval.getStatus()).isEqualTo("PENDING");
        assertThat(ticketMapper.selectById(ticketId).getStatus()).isEqualTo("WAITING_APPROVAL");

        // 3. L1 客服越权审批被 403 拦截
        DecideApprovalDTO approveDto = new DecideApprovalDTO();
        approveDto.setDecision("APPROVED");
        approveDto.setDecisionComment("批准升级 P0");
        ResponseEntity<JsonNode> forbiddenApprove = restTemplate.exchange(
                "/api/v1/approvals/" + approval.getId() + "/decide",
                HttpMethod.POST,
                new HttpEntity<>(approveDto, authHeaders(agentToken)),
                JsonNode.class);
        assertThat(forbiddenApprove.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 4. L2 专家审批通过 -> 工单升 P0 回 IN_PROGRESS -> AfterCommit 回调 Python 恢复写入内部评论
        RESUME_CALL_COUNT.set(0);
        ResponseEntity<JsonNode> approved = restTemplate.exchange(
                "/api/v1/approvals/" + approval.getId() + "/decide",
                HttpMethod.POST,
                new HttpEntity<>(approveDto, authHeaders(expertToken)),
                JsonNode.class);
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody().at("/data/status").asText()).isEqualTo("APPROVED");
        assertThat(RESUME_CALL_COUNT.get()).isEqualTo(1);

        TicketDO afterApprove = ticketMapper.selectById(ticketId);
        assertThat(afterApprove.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(afterApprove.getPriority()).isEqualTo("P0");

        List<TicketCommentDO> comments = ticketCommentMapper.selectList(new LambdaQueryWrapper<TicketCommentDO>()
                .eq(TicketCommentDO::getTicketId, ticketId));
        assertThat(comments).anyMatch(c -> c.getContent().contains("HITL 审批恢复结论"));

        // 5. 专家重复点击审批 -> 409 冲突且不会再次回调 Python Command(resume)
        ResponseEntity<JsonNode> dupApprove = restTemplate.exchange(
                "/api/v1/approvals/" + approval.getId() + "/decide",
                HttpMethod.POST,
                new HttpEntity<>(approveDto, authHeaders(expertToken)),
                JsonNode.class);
        assertThat(dupApprove.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(RESUME_CALL_COUNT.get()).isEqualTo(1);

        // 6. 客户端中途断连止损演练：读到首片后断开 Socket，上游流在 5 秒内感知取消
        SLOW_STREAM_MODE.set(true);
        upstreamCancelledLatch = new CountDownLatch(1);
        HttpURLConnection conn = (HttpURLConnection) URI.create(
                "http://127.0.0.1:" + serverPort + "/api/v1/copilot/tickets/" + ticketId + "/diagnose/stream")
                .toURL()
                .openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + agentToken);
        conn.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = conn.getOutputStream()) {
            out.write("{\"userQuestion\":\"slow stream\"}".getBytes(StandardCharsets.UTF_8));
        }
        assertThat(conn.getResponseCode()).isEqualTo(200);
        try (InputStream in = conn.getInputStream()) {
            byte[] buf = new byte[128];
            int read = in.read(buf);
            assertThat(read).isGreaterThan(0);
        } finally {
            conn.disconnect();
        }
        assertThat(upstreamCancelledLatch.await(5, TimeUnit.SECONDS)).isTrue();

        long diagLogs = aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLogDO>()
                .eq(AiCallLogDO::getTicketId, ticketId)
                .eq(AiCallLogDO::getScene, "DIAGNOSE"));
        assertThat(diagLogs).isGreaterThanOrEqualTo(2L);
    }

    private SysUserDO insertUser(
            String username,
            String displayName,
            String role,
            String tier,
            String pwdHash) {
        SysUserDO user = new SysUserDO();
        user.setTenantId(tenantId);
        user.setUsername(username);
        user.setDisplayName(displayName);
        user.setRole(role);
        user.setCustomerTier(tier);
        user.setPasswordHash(pwdHash);
        user.setStatus("ACTIVE");
        sysUserMapper.insert(user);
        return user;
    }

    private String login(String tenantCode, String username, String password) {
        LoginDTO dto = new LoginDTO();
        dto.setTenantCode(tenantCode);
        dto.setUsername(username);
        dto.setPassword(password);
        ResponseEntity<JsonNode> resp = restTemplate.postForEntity("/api/v1/auth/login", dto, JsonNode.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody().at("/data/accessToken").asText();
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return headers;
    }

    private void waitUntilTicketStatus(Long ticketId, String expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            TicketDO t = ticketMapper.selectById(ticketId);
            if (t != null && expected.equals(t.getStatus())) {
                return;
            }
            Thread.sleep(150L);
        }
        assertThat(ticketMapper.selectById(ticketId).getStatus()).isEqualTo(expected);
    }
}
