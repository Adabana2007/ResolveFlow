package com.resolveflow.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.resolveflow.common.constant.RabbitMqConstants;
import com.resolveflow.manager.SlaEscalationManager;
import com.resolveflow.mapper.ConsumedEventMapper;
import com.resolveflow.mapper.OutboxEventMapper;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.mapper.TicketEventLogMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.mapper.UserSkillGroupMapper;
import com.resolveflow.messaging.OutboxRelayScheduler;
import com.resolveflow.messaging.consumer.TicketTriageConsumer;
import com.resolveflow.model.dto.CreateCommentDTO;
import com.resolveflow.model.dto.CreateTicketDTO;
import com.resolveflow.model.dto.LoginDTO;
import com.resolveflow.model.dto.OutboxTicketMessageDTO;
import com.resolveflow.model.dto.TransitionTicketDTO;
import com.resolveflow.model.entity.ConsumedEventDO;
import com.resolveflow.model.entity.OutboxEventDO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TenantDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.entity.TicketEventLogDO;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Phase 1 全栈可靠性和并发验收测试（真实 PostgreSQL 16 + Redis 8 + RabbitMQ 4）。 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Phase1ReliabilityIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("resolveflow_test")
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
    }

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) {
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
        // 测试中通过显式触发验证定时调度逻辑，避免后台轮询干扰断言时序。
        registry.add("resolveflow.sla.scan-fixed-delay-ms", () -> "600000");
        registry.add("resolveflow.outbox.relay-fixed-delay-ms", () -> "600000");
    }

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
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
    private TicketEventLogMapper ticketEventLogMapper;
    @Autowired
    private OutboxEventMapper outboxEventMapper;
    @Autowired
    private ConsumedEventMapper consumedEventMapper;
    @Autowired
    private OutboxRelayScheduler outboxRelayScheduler;
    @Autowired
    private TicketTriageConsumer ticketTriageConsumer;
    @Autowired
    private SlaEscalationManager slaEscalationManager;

    private String customerToken;
    private String agentToken;
    private String expertToken;
    private Long paymentGroupId;

    @BeforeAll
    void seedTestUsers() {
        TenantDO tenant = new TenantDO();
        tenant.setTenantCode("acme");
        tenant.setTenantName("Acme SaaS");
        tenant.setDailyTokenQuota(500000);
        tenant.setStatus("ACTIVE");
        tenantMapper.insert(tenant);

        SkillGroupDO payGroup = new SkillGroupDO();
        payGroup.setTenantId(tenant.getId());
        payGroup.setGroupCode("PAYMENT_BILLING");
        payGroup.setGroupName("支付与账单组");
        payGroup.setStatus("ACTIVE");
        skillGroupMapper.insert(payGroup);
        this.paymentGroupId = payGroup.getId();

        String pwdHash = passwordEncoder.encode("Pass123456!");
        SysUserDO customer = createUser(tenant.getId(), "cust_vip", "VIP 客户", "CUSTOMER", "VIP", pwdHash);
        SysUserDO agent = createUser(tenant.getId(), "agent_pay", "支付一线客服", "L1_AGENT", "STANDARD", pwdHash);
        SysUserDO expert = createUser(tenant.getId(), "expert_l2", "二线技术专家", "L2_EXPERT", "STANDARD", pwdHash);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        userSkillGroupMapper.insertIgnoreConflict(tenant.getId(), agent.getId(), payGroup.getId(), now);
        userSkillGroupMapper.insertIgnoreConflict(tenant.getId(), expert.getId(), payGroup.getId(), now);

        this.customerToken = loginAndExtractToken("acme", customer.getUsername(), "Pass123456!");
        this.agentToken = loginAndExtractToken("acme", agent.getUsername(), "Pass123456!");
        this.expertToken = loginAndExtractToken("acme", expert.getUsername(), "Pass123456!");
    }

    @Test
    void shouldVerifyFlywayCreatedAllThirteenTablesOnEmptyDatabase() {
        Integer tableCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = 'public' AND table_type = 'BASE TABLE' "
                        + "AND table_name != 'flyway_schema_history'",
                Integer.class);
        assertThat(tableCount).isEqualTo(13);
    }

    @Test
    void shouldEnforceRbacValidationAndVisibilityBoundaries() {
        // 缺少必填字段返回 400 而非 500
        CreateTicketDTO badDto = new CreateTicketDTO();
        ResponseEntity<JsonNode> badResp = restTemplate.exchange(
                "/api/v1/tickets",
                HttpMethod.POST,
                new HttpEntity<>(badDto, authHeaders(customerToken)),
                JsonNode.class);
        assertThat(badResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badResp.getBody().get("errorCode").asText()).isEqualTo("ERR_COMMON_40001");

        // 客户调用 /auth/me 仅获得 PUBLIC ACL 标签
        ResponseEntity<JsonNode> meResp = restTemplate.exchange(
                "/api/v1/auth/me",
                HttpMethod.GET,
                new HttpEntity<>(authHeaders(customerToken)),
                JsonNode.class);
        assertThat(meResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(meResp.getBody().at("/data/allowedAclTags").toString()).isEqualTo("[\"PUBLIC\"]");

        // 客户禁止访问管理员建组接口与抢单接口（403）
        ResponseEntity<JsonNode> forbiddenClaim = restTemplate.exchange(
                "/api/v1/tickets/99999/claim",
                HttpMethod.POST,
                new HttpEntity<>(authHeaders(customerToken)),
                JsonNode.class);
        assertThat(forbiddenClaim.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void shouldRunOutboxRabbitMqIdempotentConsumeAnd200ConcurrentClaims() throws Exception {
        // 1. 客户提单 -> 事务落库 + Outbox 写入 + RabbitMQ 消费幂等降级到 PENDING_CLAIM
        CreateTicketDTO createDto = new CreateTicketDTO();
        createDto.setTitle("支付回调超时 ERR_PAY_50402");
        createDto.setDescription("大促高峰期回调 5 秒超时");
        createDto.setErrorLog("ERR_PAY_50402: Payment webhook delivery timeout (>5000ms)");
        createDto.setPriority("P2");
        createDto.setSkillGroupId(paymentGroupId);

        ResponseEntity<JsonNode> createResp = restTemplate.exchange(
                "/api/v1/tickets",
                HttpMethod.POST,
                new HttpEntity<>(createDto, authHeaders(customerToken)),
                JsonNode.class);
        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Long ticketId = createResp.getBody().at("/data/id").asLong();

        // 显式触发一次中继兜底并轮询等待 MQ 消费者将状态推进至 PENDING_CLAIM
        outboxRelayScheduler.relayPendingEvents();
        waitUntilTicketStatus(ticketId, "PENDING_CLAIM", 10_000L);

        OutboxEventDO outbox = outboxEventMapper.selectOne(new LambdaQueryWrapper<OutboxEventDO>()
                .eq(OutboxEventDO::getAggregateId, ticketId)
                .eq(OutboxEventDO::getEventType, "TICKET_CREATED"));
        assertThat(outbox).isNotNull();
        assertThat(outbox.getStatus()).isEqualTo("SENT");

        // 验证重复投递幂等：重复调用消费逻辑不会抛 PG 异常也不会新增重复审计日志
        long eventLogCountBefore = ticketEventLogMapper.selectCount(new LambdaQueryWrapper<TicketEventLogDO>()
                .eq(TicketEventLogDO::getTicketId, ticketId));
        OutboxTicketMessageDTO dupMsg = OutboxTicketMessageDTO.builder()
                .eventId(outbox.getEventId())
                .tenantId(outbox.getTenantId())
                .ticketId(ticketId)
                .ticketNo(createResp.getBody().at("/data/ticketNo").asText())
                .eventType("TICKET_CREATED")
                .build();
        ticketTriageConsumer.processIdempotently(dupMsg);
        long eventLogCountAfter = ticketEventLogMapper.selectCount(new LambdaQueryWrapper<TicketEventLogDO>()
                .eq(TicketEventLogDO::getTicketId, ticketId));
        assertThat(eventLogCountAfter).isEqualTo(eventLogCountBefore);

        long consumedCount = consumedEventMapper.selectCount(new LambdaQueryWrapper<ConsumedEventDO>()
                .eq(ConsumedEventDO::getEventId, outbox.getEventId())
                .eq(ConsumedEventDO::getConsumerGroup, RabbitMqConstants.CONSUMER_GROUP_TRIAGE));
        assertThat(consumedCount).isEqualTo(1L);

        // 2. 200 并发同时抢同一张工单：严格断言仅 1 人成功、199 人 409 冲突、0 个 500
        int concurrency = 200;
        int versionBeforeClaim = ticketMapper.selectById(ticketId).getVersion();
        CountDownLatch readyLatch = new CountDownLatch(concurrency);
        CountDownLatch startLatch = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger conflictCount = new AtomicInteger(0);
        AtomicInteger unexpectedErrorCount = new AtomicInteger(0);

        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                concurrency,
                concurrency,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(concurrency),
                new CustomizableThreadFactory("rf-claim-stress-"),
                new ThreadPoolExecutor.AbortPolicy());
        try {
            List<Future<?>> futures = new ArrayList<>(concurrency);
            for (int i = 0; i < concurrency; i++) {
                String token = (i % 2 == 0) ? agentToken : expertToken;
                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    try {
                        startLatch.await();
                        ResponseEntity<JsonNode> resp = restTemplate.exchange(
                                "/api/v1/tickets/" + ticketId + "/claim",
                                HttpMethod.POST,
                                new HttpEntity<>(authHeaders(token)),
                                JsonNode.class);
                        if (resp.getStatusCode() == HttpStatus.OK) {
                            successCount.incrementAndGet();
                        } else if (resp.getStatusCode() == HttpStatus.CONFLICT) {
                            conflictCount.incrementAndGet();
                        } else {
                            unexpectedErrorCount.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        unexpectedErrorCount.incrementAndGet();
                    }
                }));
            }
            assertThat(readyLatch.await(15, TimeUnit.SECONDS)).isTrue();
            startLatch.countDown();
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(conflictCount.get()).isEqualTo(199);
        assertThat(unexpectedErrorCount.get()).isZero();

        TicketDO claimed = ticketMapper.selectById(ticketId);
        assertThat(claimed.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(claimed.getAssigneeId()).isNotNull();
        assertThat(claimed.getVersion()).isEqualTo(versionBeforeClaim + 1);

        // 3. 验证客户禁止发 INTERNAL 备注，且读取详情时看不到内部备注
        CreateCommentDTO internalComment = new CreateCommentDTO();
        internalComment.setVisibility("INTERNAL");
        internalComment.setContent("内部排查记录：支付网关 P99 延迟升高");
        ResponseEntity<JsonNode> customerInternalResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/comments",
                HttpMethod.POST,
                new HttpEntity<>(internalComment, authHeaders(customerToken)),
                JsonNode.class);
        assertThat(customerInternalResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<JsonNode> agentInternalResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/comments",
                HttpMethod.POST,
                new HttpEntity<>(internalComment, authHeaders(agentToken)),
                JsonNode.class);
        assertThat(agentInternalResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<JsonNode> customerDetail = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId,
                HttpMethod.GET,
                new HttpEntity<>(authHeaders(customerToken)),
                JsonNode.class);
        assertThat(customerDetail.getBody().at("/data/comments").size()).isZero();

        // 4. 验证 SLA 超时自动升级及其幂等性（连续扫描两次只升级一次）
        ticketMapper.update(null, new LambdaUpdateWrapper<TicketDO>()
                .eq(TicketDO::getId, ticketId)
                .set(TicketDO::getSlaResolveDue, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(5)));
        int firstEscalate = slaEscalationManager.scanAndEscalateOverdueTickets();
        int secondEscalate = slaEscalationManager.scanAndEscalateOverdueTickets();
        assertThat(firstEscalate).isEqualTo(1);
        assertThat(secondEscalate).isZero();

        TicketDO escalated = ticketMapper.selectById(ticketId);
        assertThat(escalated.getPriority()).isEqualTo("P1");
        assertThat(escalated.getSlaEscalated()).isTrue();

        // 5. 验证非法状态跳跃返回 409，合法结单 IN_PROGRESS -> RESOLVED -> CLOSED 写入 Outbox
        TransitionTicketDTO illegalJump = new TransitionTicketDTO();
        illegalJump.setTargetStatus("CLOSED");
        ResponseEntity<JsonNode> illegalResp = restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(illegalJump, authHeaders(agentToken)),
                JsonNode.class);
        assertThat(illegalResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(illegalResp.getBody().get("errorCode").asText()).isEqualTo("ERR_TICKET_40901");

        TransitionTicketDTO toResolved = new TransitionTicketDTO();
        toResolved.setTargetStatus("RESOLVED");
        toResolved.setReason("已完成幂等对账补单");
        assertThat(restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(toResolved, authHeaders(agentToken)),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        TransitionTicketDTO toClosed = new TransitionTicketDTO();
        toClosed.setTargetStatus("CLOSED");
        assertThat(restTemplate.exchange(
                "/api/v1/tickets/" + ticketId + "/transition",
                HttpMethod.POST,
                new HttpEntity<>(toClosed, authHeaders(customerToken)),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        outboxRelayScheduler.relayPendingEvents();
        OutboxEventDO closedOutbox = outboxEventMapper.selectOne(new LambdaQueryWrapper<OutboxEventDO>()
                .eq(OutboxEventDO::getAggregateId, ticketId)
                .eq(OutboxEventDO::getEventType, "TICKET_CLOSED"));
        assertThat(closedOutbox).isNotNull();
        assertThat(closedOutbox.getStatus()).isEqualTo("SENT");
    }

    private SysUserDO createUser(
            Long tenantId,
            String username,
            String displayName,
            String role,
            String tier,
            String passwordHash) {
        SysUserDO user = new SysUserDO();
        user.setTenantId(tenantId);
        user.setUsername(username);
        user.setDisplayName(displayName);
        user.setRole(role);
        user.setCustomerTier(tier);
        user.setPasswordHash(passwordHash);
        user.setStatus("ACTIVE");
        sysUserMapper.insert(user);
        return user;
    }

    private String loginAndExtractToken(String tenantCode, String username, String password) {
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

    private void waitUntilTicketStatus(Long ticketId, String expectedStatus, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            TicketDO current = ticketMapper.selectById(ticketId);
            if (current != null && expectedStatus.equals(current.getStatus())) {
                return;
            }
            Thread.sleep(150L);
        }
        TicketDO latest = ticketMapper.selectById(ticketId);
        assertThat(latest != null ? latest.getStatus() : null).isEqualTo(expectedStatus);
    }
}
