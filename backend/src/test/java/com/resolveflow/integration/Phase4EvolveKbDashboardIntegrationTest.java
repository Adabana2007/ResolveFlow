package com.resolveflow.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.KbArticleMapper;
import com.resolveflow.mapper.KbDraftMapper;
import com.resolveflow.mapper.OutboxEventMapper;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.mapper.UserSkillGroupMapper;
import com.resolveflow.messaging.OutboxRelayScheduler;
import com.resolveflow.messaging.consumer.TicketEvolveConsumer;
import com.resolveflow.model.dto.ChangePasswordDTO;
import com.resolveflow.model.dto.CreateApprovalDTO;
import com.resolveflow.model.dto.CreateCommentDTO;
import com.resolveflow.model.dto.CreateTicketDTO;
import com.resolveflow.model.dto.CreateUserDTO;
import com.resolveflow.model.dto.DecideApprovalDTO;
import com.resolveflow.model.dto.LoginDTO;
import com.resolveflow.model.dto.OutboxTicketMessageDTO;
import com.resolveflow.model.dto.RateTicketDTO;
import com.resolveflow.model.dto.ReassignTicketDTO;
import com.resolveflow.model.dto.RegisterCustomerDTO;
import com.resolveflow.model.dto.ReviewKbDraftDTO;
import com.resolveflow.model.dto.TransitionTicketDTO;
import com.resolveflow.model.dto.UpdateKbAclDTO;
import com.resolveflow.model.dto.UpdateTicketPriorityDTO;
import com.resolveflow.model.dto.UpdateUserDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.KbArticleDO;
import com.resolveflow.model.entity.KbDraftDO;
import com.resolveflow.model.entity.OutboxEventDO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TenantDO;
import com.resolveflow.model.entity.TicketDO;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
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

/** Phase 4 Java 全链路集成测试：结单自进化飞轮、乐观锁审核发布、PG-Milvus Outbox 补偿与看板统计。 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Phase4EvolveKbDashboardIntegrationTest {

    private static final String INTERNAL_SECRET = "phase4-java-internal-secret";
    private static final AtomicInteger EVOLVE_CALL_COUNT = new AtomicInteger(0);
    private static final AtomicInteger KB_PUBLISH_CALL_COUNT = new AtomicInteger(0);
    private static final AtomicInteger KB_ARCHIVE_CALL_COUNT = new AtomicInteger(0);
    private static final AtomicBoolean FAIL_KB_PUBLISH = new AtomicBoolean(false);
    private static final AtomicReference<String> LAST_KB_PUBLISH_BODY = new AtomicReference<>("");
    private static HttpServer aiServer;

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("resolveflow_phase4")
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
            aiServer.createContext("/v1/ai/evolve/sop", exchange -> {
                EVOLVE_CALL_COUNT.incrementAndGet();
                String resp = """
                        {
                          "worthSaving": true,
                          "gateReason": "包含完整根因与解决方案",
                          "dedupAction": "NEW",
                          "matchedArticleId": null,
                          "similarityScore": 0.2145,
                          "structuredSop": {
                            "title": "ERR_MQ_REBALANCE_4091 消费组重平衡排查 SOP",
                            "symptom": "消费组在高峰期频繁触发重平衡，客户 [PHONE_REDACTED] 反馈消息延迟",
                            "rootCause": "单批处理超过 max.poll.interval.ms",
                            "troubleshootingSteps": [
                              "检查 Consumer Group Rebalance 日志",
                              "下调 max.poll.records 并放宽轮询超时"
                            ],
                            "resolution": "将 max.poll.records 降至 100 并启用异步批处理",
                            "errorCodes": ["ERR_MQ_REBALANCE_4091"],
                            "suggestedAclTags": ["GROUP:INFRA_DEPLOY"],
                            "piiRedactedCount": 2
                          },
                          "meta": {
                            "modelName": "qwen-plus",
                            "promptTokens": 320,
                            "completionTokens": 180,
                            "totalTokens": 500,
                            "latencyMs": 420,
                            "traceId": "p4-evolve-trace-001"
                          }
                        }
                        """;
                byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });

            aiServer.createContext("/v1/ai/kb/publish", exchange -> {
                String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                LAST_KB_PUBLISH_BODY.set(reqBody);
                KB_PUBLISH_CALL_COUNT.incrementAndGet();

                if (FAIL_KB_PUBLISH.get()) {
                    byte[] err = "{\"code\":\"AI_UNAVAILABLE\",\"message\":\"simulated outage\"}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(503, err.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(err);
                    }
                    return;
                }

                String resp = """
                        {
                          "articleId": 1,
                          "version": 1,
                          "chunkCount": 3,
                          "cleanedOldChunks": 0,
                          "meta": {
                            "modelName": "text-embedding-v3",
                            "promptTokens": 95,
                            "completionTokens": 0,
                            "totalTokens": 95,
                            "latencyMs": 110,
                            "traceId": "p4-kb-publish-trace-001"
                          }
                        }
                        """;
                byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            aiServer.createContext("/v1/ai/kb/archive", exchange -> {
                KB_ARCHIVE_CALL_COUNT.incrementAndGet();
                String resp = "{\"articleId\":1,\"deletedChunkCount\":3}";
                byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            aiServer.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start Phase 4 AI contract server", ex);
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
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
        registry.add("resolveflow.ai.evolve-enabled", () -> "true");
        registry.add("resolveflow.ai.kb-publish-enabled", () -> "true");
        registry.add("resolveflow.observability.langfuse-base-url", () -> "http://localhost:3000");
        registry.add("resolveflow.outbox.relay-fixed-delay-ms", () -> "600000");
        registry.add("resolveflow.sla.scan-fixed-delay-ms", () -> "600000");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TenantMapper tenantMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private SkillGroupMapper skillGroupMapper;

    @Autowired
    private UserSkillGroupMapper userSkillGroupMapper;

    @Autowired
    private KbDraftMapper kbDraftMapper;

    @Autowired
    private KbArticleMapper kbArticleMapper;

    @Autowired
    private OutboxEventMapper outboxEventMapper;

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private OutboxRelayScheduler outboxRelayScheduler;

    @Autowired
    private TicketEvolveConsumer ticketEvolveConsumer;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private Long tenantId;
    private Long infraGroupId;
    private Long adminUserId;
    private String customerToken;
    private String l1Token;
    private String l2Token;
    private String adminToken;

    @BeforeAll
    void seedUsersAndTokens() {
        TenantDO tenant = new TenantDO();
        tenant.setTenantCode("p4_acme");
        tenant.setTenantName("Phase4 Acme");
        tenant.setDailyTokenQuota(200_000);
        tenant.setStatus("ACTIVE");
        tenantMapper.insert(tenant);
        this.tenantId = tenant.getId();

        SkillGroupDO infraGroup = new SkillGroupDO();
        infraGroup.setTenantId(tenantId);
        infraGroup.setGroupCode("INFRA_DEPLOY");
        infraGroup.setGroupName("基础设施与部署组");
        infraGroup.setStatus("ACTIVE");
        skillGroupMapper.insert(infraGroup);
        this.infraGroupId = infraGroup.getId();

        createUser("p4_customer", "CUSTOMER");
        SysUserDO l1 = createUser("p4_l1", "L1_AGENT");
        SysUserDO l2 = createUser("p4_l2", "L2_EXPERT");
        SysUserDO admin = createUser("p4_admin", "ADMIN");
        this.adminUserId = admin.getId();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, l1.getId(), infraGroupId, now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, l2.getId(), infraGroupId, now);
        userSkillGroupMapper.insertIgnoreConflict(tenantId, admin.getId(), infraGroupId, now);

        this.customerToken = login("p4_customer");
        this.l1Token = login("p4_l1");
        this.l2Token = login("p4_l2");
        this.adminToken = login("p4_admin");
    }

    @AfterAll
    void tearDownServer() {
        if (aiServer != null) {
            aiServer.stop(0);
        }
    }

    @Test
    void fullKnowledgeEvolutionFlywheelWithOptimisticLockCompensationAndDashboard() throws Exception {
        EVOLVE_CALL_COUNT.set(0);
        KB_PUBLISH_CALL_COUNT.set(0);
        FAIL_KB_PUBLISH.set(false);

        // 1) 创建工单 -> 抢单 -> 添加排查结论 -> 解决 -> 结单（触发 TICKET_CLOSED Outbox）
        CreateTicketDTO createDto = new CreateTicketDTO();
        createDto.setTitle("ERR_MQ_REBALANCE_4091 消费组频繁重平衡");
        createDto.setDescription("生产环境订单消费组持续重平衡，值班电话 13800138000");
        createDto.setErrorLog("ERR_MQ_REBALANCE_4091 CommitFailedException");
        createDto.setPriority("P1");
        createDto.setSkillGroupId(infraGroupId);

        ResponseEntity<JsonNode> createResp = restTemplate.exchange(
                "/api/v1/tickets",
                HttpMethod.POST,
                new HttpEntity<>(createDto, bearerHeaders(customerToken)),
                JsonNode.class);
        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Long ticketId = createResp.getBody().at("/data/id").asLong();
        String ticketNo = createResp.getBody().at("/data/ticketNo").asText();

        // 等待进单分诊异步消费者将状态从 TRIAGING 流转至 PENDING_CLAIM 后再抢单
        outboxRelayScheduler.relayPendingEvents();
        awaitCondition(() -> {
            TicketDO t = ticketMapper.selectById(ticketId);
            return t != null && "PENDING_CLAIM".equals(t.getStatus());
        });

        ResponseEntity<JsonNode> claimResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/claim",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(claimResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        CreateCommentDTO commentDto = new CreateCommentDTO();
        commentDto.setVisibility("INTERNAL");
        commentDto.setContent("下调 max.poll.records=100 并调大超时后消费组彻底恢复稳定。");
        ResponseEntity<JsonNode> commentResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/comments",
                HttpMethod.POST,
                new HttpEntity<>(commentDto, bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(commentResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        TransitionTicketDTO resolveDto = new TransitionTicketDTO();
        resolveDto.setTargetStatus("RESOLVED");
        resolveDto.setReason("已完成参数调优并验证恢复");
        ResponseEntity<JsonNode> resolveResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(resolveDto, bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(resolveResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        TransitionTicketDTO closeDto = new TransitionTicketDTO();
        closeDto.setTargetStatus("CLOSED");
        closeDto.setReason("客户确认无异常，结单沉淀知识");
        ResponseEntity<JsonNode> closeResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(closeDto, bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(closeResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 2) 中继 Outbox -> MQ -> TicketEvolveConsumer 消费并生成 PENDING 草稿
        outboxRelayScheduler.relayPendingEvents();

        KbDraftDO draft = awaitDraftForTicket(ticketId);
        assertThat(draft).isNotNull();
        assertThat(draft.getReviewStatus()).isEqualTo("PENDING");
        assertThat(draft.getDedupAction()).isEqualTo("NEW");
        assertThat(EVOLVE_CALL_COUNT.get()).isEqualTo(1);

        // 2.1) 验证 LLM 调用前只读幂等预检：重投同一 eventId 绝不重复调用 Python LLM
        OutboxEventDO closedEvent = outboxEventMapper.selectOne(new LambdaQueryWrapper<OutboxEventDO>()
                .eq(OutboxEventDO::getAggregateId, ticketId)
                .eq(OutboxEventDO::getEventType, "TICKET_CLOSED")
                .last("LIMIT 1"));
        assertThat(closedEvent).isNotNull();
        ticketEvolveConsumer.processIdempotently(OutboxTicketMessageDTO.builder()
                .eventId(closedEvent.getEventId())
                .tenantId(tenantId)
                .ticketId(ticketId)
                .ticketNo(ticketNo)
                .eventType("TICKET_CLOSED")
                .build());
        assertThat(EVOLVE_CALL_COUNT.get()).isEqualTo(1);

        // 3) 权限隔离：L1 客服调用审核发布草稿必须返回 403
        ReviewKbDraftDTO publishDto = new ReviewKbDraftDTO();
        publishDto.setAction("PUBLISH");
        publishDto.setReviewComment("核对脱敏与步骤无误，准予发布");

        ResponseEntity<JsonNode> l1ReviewResp = restTemplate.exchange(
                "/api/v1/kb/drafts/" + draft.getId() + "/review",
                HttpMethod.POST,
                new HttpEntity<>(publishDto, bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(l1ReviewResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 4) L2 专家审核发布 -> 写入正式 kb_article 并在 AfterCommit 同步 Milvus
        ResponseEntity<JsonNode> expertReviewResp = restTemplate.exchange(
                "/api/v1/kb/drafts/" + draft.getId() + "/review",
                HttpMethod.POST,
                new HttpEntity<>(publishDto, bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(expertReviewResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(expertReviewResp.getBody().at("/data/reviewStatus").asText()).isEqualTo("PUBLISHED");
        assertThat(KB_PUBLISH_CALL_COUNT.get()).isEqualTo(1);

        KbArticleDO publishedArticle = kbArticleMapper.selectOne(new LambdaQueryWrapper<KbArticleDO>()
                .eq(KbArticleDO::getTenantId, tenantId)
                .eq(KbArticleDO::getSourceTicketId, ticketId)
                .last("LIMIT 1"));
        assertThat(publishedArticle).isNotNull();
        assertThat(publishedArticle.getActiveVersion()).isEqualTo(1);

        // 4.1) 重复审核同一草稿必须被乐观锁/状态守卫拦截返回 409，绝不二次写 Milvus
        ResponseEntity<JsonNode> dupReviewResp = restTemplate.exchange(
                "/api/v1/kb/drafts/" + draft.getId() + "/review",
                HttpMethod.POST,
                new HttpEntity<>(publishDto, bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(dupReviewResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(KB_PUBLISH_CALL_COUNT.get()).isEqualTo(1);

        // 5) 模拟 AI 服务短暂宕机下更新 ACL -> 快路径失败自动落 Outbox 补偿，恢复后中继收敛到 version=2
        FAIL_KB_PUBLISH.set(true);
        UpdateKbAclDTO aclDto = new UpdateKbAclDTO();
        aclDto.setVisibilityScope("EXPERT");
        aclDto.setAclTags(List.of("EXPERT"));

        ResponseEntity<JsonNode> aclResp = restTemplate.exchange(
                "/api/v1/kb/articles/" + publishedArticle.getId() + "/acl",
                HttpMethod.PUT,
                new HttpEntity<>(aclDto, bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(aclResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(aclResp.getBody().at("/data/activeVersion").asInt()).isEqualTo(2);
        assertThat(KB_PUBLISH_CALL_COUNT.get()).isEqualTo(2);

        OutboxEventDO compEvent = outboxEventMapper.selectOne(new LambdaQueryWrapper<OutboxEventDO>()
                .eq(OutboxEventDO::getAggregateType, "KB_ARTICLE")
                .eq(OutboxEventDO::getAggregateId, publishedArticle.getId())
                .eq(OutboxEventDO::getStatus, "PENDING")
                .last("LIMIT 1"));
        assertThat(compEvent).isNotNull();

        FAIL_KB_PUBLISH.set(false);
        int compRelayed = outboxRelayScheduler.relayPendingEvents();
        assertThat(compRelayed).isGreaterThanOrEqualTo(1);
        awaitCondition(() -> KB_PUBLISH_CALL_COUNT.get() >= 3);
        assertThat(LAST_KB_PUBLISH_BODY.get()).contains("\"version\":2").contains("\"EXPERT\"");

        // 5.1) 手动重索引端点验证
        ResponseEntity<JsonNode> reindexResp = restTemplate.exchange(
                "/api/v1/kb/articles/" + publishedArticle.getId() + "/reindex",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(reindexResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(KB_PUBLISH_CALL_COUNT.get()).isEqualTo(4);

        // 6) Dashboard 看板聚合接口与 RBAC 校验
        ResponseEntity<JsonNode> custDashResp = restTemplate.exchange(
                "/api/v1/dashboard/overview",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(customerToken)),
                JsonNode.class);
        assertThat(custDashResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<JsonNode> dashResp = restTemplate.exchange(
                "/api/v1/dashboard/overview",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(dashResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode overview = dashResp.getBody().at("/data");
        assertThat(overview.at("/totalTickets").asLong()).isGreaterThanOrEqualTo(1L);
        assertThat(overview.at("/activeKbArticles").asLong()).isGreaterThanOrEqualTo(1L);
        assertThat(overview.at("/publishedKbDrafts").asLong()).isGreaterThanOrEqualTo(1L);
        assertThat(overview.at("/totalAiCalls").asLong()).isGreaterThanOrEqualTo(4L);
        assertThat(overview.at("/langfuseBaseUrl").asText()).isEqualTo("http://localhost:3000");
        assertThat(overview.at("/recentAiCalls").isArray()).isTrue();
        assertThat(overview.at("/recentAiCalls/0/langfuseTraceUrl").asText()).startsWith("http://localhost:3000/traces?search=");

        List<AiCallLogDO> evolveLogs = aiCallLogMapper.selectList(new LambdaQueryWrapper<AiCallLogDO>()
                .eq(AiCallLogDO::getTenantId, tenantId)
                .eq(AiCallLogDO::getScene, "EVOLVE"));
        assertThat(evolveLogs).hasSize(1);

        // 7) 归档知识文档并验证 Milvus 删除同步与列表过滤
        KB_ARCHIVE_CALL_COUNT.set(0);
        ResponseEntity<JsonNode> archiveResp = restTemplate.exchange(
                "/api/v1/kb/articles/" + publishedArticle.getId() + "/archive",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(archiveResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        KbArticleDO archivedRow = kbArticleMapper.selectById(publishedArticle.getId());
        assertThat(archivedRow).isNotNull();
        assertThat(archivedRow.getStatus()).isEqualTo("ARCHIVED");
        assertThat(KB_ARCHIVE_CALL_COUNT.get()).isEqualTo(1);

        ResponseEntity<JsonNode> activeListResp = restTemplate.exchange(
                "/api/v1/kb/articles",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(activeListResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        boolean stillActive = false;
        for (JsonNode item : activeListResp.getBody().at("/data")) {
            if (item.at("/id").asLong() == publishedArticle.getId()) {
                stillActive = true;
            }
        }
        assertThat(stillActive).isFalse();
    }

    @Test
    void stagesAbcAccountTeamTicketLifecycleApprovalAndCsat() throws Exception {
        // 1) 客户自助注册（后端固定 CUSTOMER）+ 重复用户名拦截 409
        RegisterCustomerDTO regDto = new RegisterCustomerDTO();
        regDto.setTenantCode("p4_acme");
        regDto.setUsername("new_cust_abc");
        regDto.setDisplayName("自助注册客户");
        regDto.setPassword("Init1234!");

        ResponseEntity<JsonNode> regResp = restTemplate.postForEntity(
                "/api/v1/auth/register", regDto, JsonNode.class);
        assertThat(regResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(regResp.getBody().at("/data/user/role").asText()).isEqualTo("CUSTOMER");
        String newCustToken = regResp.getBody().at("/data/accessToken").asText();

        ResponseEntity<JsonNode> dupRegResp = restTemplate.postForEntity(
                "/api/v1/auth/register", regDto, JsonNode.class);
        assertThat(dupRegResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 2) 修改密码：错误原密码 400，正确原密码成功，新密码可登录
        ChangePasswordDTO badPwd = new ChangePasswordDTO();
        badPwd.setOldPassword("WrongPwd!");
        badPwd.setNewPassword("NewPwd5678!");
        ResponseEntity<JsonNode> badPwdResp = restTemplate.exchange(
                "/api/v1/auth/password",
                HttpMethod.PUT,
                new HttpEntity<>(badPwd, bearerHeaders(newCustToken)),
                JsonNode.class);
        assertThat(badPwdResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ChangePasswordDTO okPwd = new ChangePasswordDTO();
        okPwd.setOldPassword("Init1234!");
        okPwd.setNewPassword("NewPwd5678!");
        okPwd.setDisplayName("已改名客户");
        ResponseEntity<JsonNode> okPwdResp = restTemplate.exchange(
                "/api/v1/auth/password",
                HttpMethod.PUT,
                new HttpEntity<>(okPwd, bearerHeaders(newCustToken)),
                JsonNode.class);
        assertThat(okPwdResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 改名后无需重新登录，/auth/me 应立刻返回最新 displayName
        ResponseEntity<JsonNode> meAfterPwdResp = restTemplate.exchange(
                "/api/v1/auth/me",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(newCustToken)),
                JsonNode.class);
        assertThat(meAfterPwdResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(meAfterPwdResp.getBody().at("/data/displayName").asText()).isEqualTo("已改名客户");

        LoginDTO reLogin = new LoginDTO();
        reLogin.setTenantCode("p4_acme");
        reLogin.setUsername("new_cust_abc");
        reLogin.setPassword("NewPwd5678!");
        ResponseEntity<JsonNode> reLoginResp = restTemplate.postForEntity("/api/v1/auth/login", reLogin, JsonNode.class);
        assertThat(reLoginResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reLoginResp.getBody().at("/data/user/displayName").asText()).isEqualTo("已改名客户");
        newCustToken = reLoginResp.getBody().at("/data/accessToken").asText();

        // 3) 管理员成员管理 + RBAC + 禁止停用自身
        CreateUserDTO newAgentDto = new CreateUserDTO();
        newAgentDto.setUsername("p4_agent_new");
        newAgentDto.setDisplayName("新入职专员");
        newAgentDto.setPassword("Agent1234!");
        newAgentDto.setRole("L1_AGENT");
        newAgentDto.setSkillGroupIds(List.of(infraGroupId));

        ResponseEntity<JsonNode> forbiddenCreate = restTemplate.exchange(
                "/api/v1/users",
                HttpMethod.POST,
                new HttpEntity<>(newAgentDto, bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(forbiddenCreate.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<JsonNode> createAgentResp = restTemplate.exchange(
                "/api/v1/users",
                HttpMethod.POST,
                new HttpEntity<>(newAgentDto, bearerHeaders(adminToken)),
                JsonNode.class);
        assertThat(createAgentResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Long newAgentId = createAgentResp.getBody().at("/data/id").asLong();

        UpdateUserDTO selfDisable = new UpdateUserDTO();
        selfDisable.setStatus("DISABLED");
        ResponseEntity<JsonNode> selfDisableResp = restTemplate.exchange(
                "/api/v1/users/" + adminUserId,
                HttpMethod.PUT,
                new HttpEntity<>(selfDisable, bearerHeaders(adminToken)),
                JsonNode.class);
        assertThat(selfDisableResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 4) 全生命周期：提单 -> 认领 -> 转派 -> 调整紧急度 -> 人工审批 -> 解决 -> 重开 -> 解决 -> 客户评价 -> 看板 CSAT
        CreateTicketDTO ticketDto = new CreateTicketDTO();
        ticketDto.setTitle("客户自助提单：对象存储回调延迟");
        ticketDto.setDescription("生产桶异步回调平均延迟超过 3 分钟，请协助排查。");
        ticketDto.setPriority("P2");
        ticketDto.setSkillGroupId(infraGroupId);

        ResponseEntity<JsonNode> created = restTemplate.exchange(
                "/api/v1/tickets",
                HttpMethod.POST,
                new HttpEntity<>(ticketDto, bearerHeaders(newCustToken)),
                JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        Long ticketId = created.getBody().at("/data/id").asLong();

        outboxRelayScheduler.relayPendingEvents();
        awaitCondition(() -> {
            TicketDO t = ticketMapper.selectById(ticketId);
            return t != null && "PENDING_CLAIM".equals(t.getStatus());
        });

        assertThat(restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/claim",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(l1Token)),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        ReassignTicketDTO reassignDto = new ReassignTicketDTO();
        reassignDto.setAssigneeId(newAgentId);
        reassignDto.setReason("交由值班专员继续跟进");
        ResponseEntity<JsonNode> reassignResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/reassign",
                HttpMethod.POST,
                new HttpEntity<>(reassignDto, bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(reassignResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reassignResp.getBody().at("/data/assigneeId").asLong()).isEqualTo(newAgentId);

        UpdateTicketPriorityDTO prioDto = new UpdateTicketPriorityDTO();
        prioDto.setPriority("P0");
        prioDto.setReason("影响核心业务链路，升级为紧急");
        ResponseEntity<JsonNode> prioResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/priority",
                HttpMethod.PUT,
                new HttpEntity<>(prioDto, bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(prioResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prioResp.getBody().at("/data/priority").asText()).isEqualTo("P0");

        CreateApprovalDTO approvalDto = new CreateApprovalDTO();
        approvalDto.setTicketId(ticketId);
        approvalDto.setActionType("ESCALATE_P0");
        approvalDto.setReason("申请高级专家紧急介入");
        ResponseEntity<JsonNode> approvalResp = restTemplate.exchange(
                "/api/v1/approvals",
                HttpMethod.POST,
                new HttpEntity<>(approvalDto, bearerHeaders(l1Token)),
                JsonNode.class);
        assertThat(approvalResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Long approvalId = approvalResp.getBody().at("/data/id").asLong();

        DecideApprovalDTO decideDto = new DecideApprovalDTO();
        decideDto.setDecision("APPROVED");
        decideDto.setDecisionComment("已批准紧急响应");
        ResponseEntity<JsonNode> decideResp = restTemplate.exchange(
                "/api/v1/approvals/" + approvalId + "/decide",
                HttpMethod.POST,
                new HttpEntity<>(decideDto, bearerHeaders(l2Token)),
                JsonNode.class);
        assertThat(decideResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(decideResp.getBody().at("/data/status").asText()).isEqualTo("APPROVED");

        TransitionTicketDTO resolveDto = new TransitionTicketDTO();
        resolveDto.setTargetStatus("RESOLVED");
        resolveDto.setReason("已完成回调并发度扩容");
        assertThat(restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(resolveDto, bearerHeaders(l2Token)),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        TransitionTicketDTO reopenDto = new TransitionTicketDTO();
        reopenDto.setTargetStatus("IN_PROGRESS");
        reopenDto.setReason("客户复测仍有偶发抖动，重新打开");
        assertThat(restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(reopenDto, bearerHeaders(l2Token)),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(resolveDto, bearerHeaders(l2Token)),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        RateTicketDTO rateDto = new RateTicketDTO();
        rateDto.setScore(5);
        rateDto.setComment("响应非常迅速，彻底解决问题！");
        ResponseEntity<JsonNode> rateResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/rate",
                HttpMethod.POST,
                new HttpEntity<>(rateDto, bearerHeaders(newCustToken)),
                JsonNode.class);
        assertThat(rateResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rateResp.getBody().at("/data/satisfactionScore").asInt()).isEqualTo(5);

        ResponseEntity<JsonNode> dashResp = restTemplate.exchange(
                "/api/v1/dashboard/overview",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(adminToken)),
                JsonNode.class);
        assertThat(dashResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dashResp.getBody().at("/data/ratedTicketCount").asLong()).isGreaterThanOrEqualTo(1L);
        assertThat(dashResp.getBody().at("/data/avgSatisfactionScore").asDouble()).isEqualTo(5.0);
    }

    private KbDraftDO awaitDraftForTicket(Long ticketId) throws InterruptedException {
        for (int i = 0; i < 40; i++) {
            KbDraftDO draft = kbDraftMapper.selectOne(new LambdaQueryWrapper<KbDraftDO>()
                    .eq(KbDraftDO::getTenantId, tenantId)
                    .eq(KbDraftDO::getSourceTicketId, ticketId)
                    .last("LIMIT 1"));
            if (draft != null) {
                return draft;
            }
            Thread.sleep(150L);
        }
        return null;
    }

    private void awaitCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 40; i++) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(150L);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private SysUserDO createUser(String username, String role) {
        SysUserDO user = new SysUserDO();
        user.setTenantId(tenantId);
        user.setUsername(username);
        user.setDisplayName(username);
        user.setPasswordHash(passwordEncoder.encode("Pass1234!"));
        user.setRole(role);
        user.setStatus("ACTIVE");
        sysUserMapper.insert(user);
        return user;
    }

    private String login(String username) {
        LoginDTO dto = new LoginDTO();
        dto.setTenantCode("p4_acme");
        dto.setUsername(username);
        dto.setPassword("Pass1234!");
        ResponseEntity<JsonNode> resp = restTemplate.postForEntity("/api/v1/auth/login", dto, JsonNode.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody().at("/data/accessToken").asText();
    }

    private HttpHeaders bearerHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }
}
