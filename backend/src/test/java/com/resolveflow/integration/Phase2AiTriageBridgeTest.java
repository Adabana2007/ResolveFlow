package com.resolveflow.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.SkillGroupMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TenantMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.messaging.OutboxRelayScheduler;
import com.resolveflow.model.dto.CreateTicketDTO;
import com.resolveflow.model.dto.LoginDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.SkillGroupDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TenantDO;
import com.resolveflow.model.entity.TicketDO;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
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

/** Phase 2 跨栈分诊契约打通与 AI 宕机零 500 降级集成测试。 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Phase2AiTriageBridgeTest {

    private static final AtomicBoolean SIMULATE_AI_DOWN = new AtomicBoolean(false);
    private static final AtomicReference<String> CAPTURED_INTERNAL_TOKEN = new AtomicReference<>();
    private static final AtomicReference<String> CAPTURED_TRACEPARENT = new AtomicReference<>();
    private static HttpServer aiContractServer;

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("resolveflow_phase2")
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
        startLocalAiContractServer();
    }

    private static void startLocalAiContractServer() {
        try {
            aiContractServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            aiContractServer.createContext("/v1/ai/triage", exchange -> {
                CAPTURED_INTERNAL_TOKEN.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
                CAPTURED_TRACEPARENT.set(exchange.getRequestHeaders().getFirst("traceparent"));

                if (SIMULATE_AI_DOWN.get()) {
                    byte[] body = "{\"errorCode\":\"AI_SERVICE_UNAVAILABLE\",\"retryable\":true}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(503, body.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(body);
                    }
                    return;
                }

                // 故意包含额外未知字段 futureExtraField：验证 Java DTO @JsonIgnoreProperties 容错不崩溃。
                String json = """
                        {
                          "priority": "P1",
                          "skillGroupCode": "PAYMENT_BILLING",
                          "summary": "支付网关异步回调超时，建议排查商户回调耗时并补单",
                          "suspectedErrorCodes": ["ERR_PAY_50402"],
                          "confidence": 0.94,
                          "similarTickets": [
                            {"articleId": 2025, "sourceTicketId": 2025, "title": "VIP商户支付回调超时", "score": 0.89, "snippet": "ERR_PAY_50402"}
                          ],
                          "meta": {
                            "modelName": "qwen-turbo",
                            "promptTokens": 310,
                            "completionTokens": 92,
                            "totalTokens": 402,
                            "latencyMs": 420,
                            "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
                          },
                          "futureExtraField": "must-be-ignored-safely"
                        }
                        """;
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            });
            aiContractServer.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start local AI contract test server", ex);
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
        registry.add("resolveflow.ai.triage-enabled", () -> "true");
        registry.add("resolveflow.ai.base-url", () -> "http://127.0.0.1:" + aiContractServer.getAddress().getPort());
        registry.add("resolveflow.security.internal-token", () -> "phase2-contract-secret");
        registry.add("resolveflow.sla.scan-fixed-delay-ms", () -> "600000");
        registry.add("resolveflow.outbox.relay-fixed-delay-ms", () -> "600000");
    }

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
    private TicketMapper ticketMapper;
    @Autowired
    private AiCallLogMapper aiCallLogMapper;
    @Autowired
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    @Autowired
    private OutboxRelayScheduler outboxRelayScheduler;

    private String customerToken;
    private Long paymentGroupId;

    @BeforeAll
    void initTenantAndCustomer() {
        TenantDO tenant = new TenantDO();
        tenant.setTenantCode("bridge");
        tenant.setTenantName("Bridge Tenant");
        tenant.setDailyTokenQuota(500000);
        tenant.setStatus("ACTIVE");
        tenantMapper.insert(tenant);

        SkillGroupDO payGroup = new SkillGroupDO();
        payGroup.setTenantId(tenant.getId());
        payGroup.setGroupCode("PAYMENT_BILLING");
        payGroup.setGroupName("支付组");
        payGroup.setStatus("ACTIVE");
        skillGroupMapper.insert(payGroup);
        this.paymentGroupId = payGroup.getId();

        SysUserDO customer = new SysUserDO();
        customer.setTenantId(tenant.getId());
        customer.setUsername("cust_bridge");
        customer.setDisplayName("桥接测试客户");
        customer.setRole("CUSTOMER");
        customer.setCustomerTier("VIP");
        customer.setPasswordHash(passwordEncoder.encode("Pass123456!"));
        customer.setStatus("ACTIVE");
        sysUserMapper.insert(customer);

        LoginDTO login = new LoginDTO();
        login.setTenantCode("bridge");
        login.setUsername("cust_bridge");
        login.setPassword("Pass123456!");
        ResponseEntity<JsonNode> resp = restTemplate.postForEntity("/api/v1/auth/login", login, JsonNode.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        this.customerToken = resp.getBody().at("/data/accessToken").asText();
    }

    @AfterAll
    void stopServer() {
        if (aiContractServer != null) {
            aiContractServer.stop(0);
        }
    }

    @Test
    void shouldCompleteAiTriageAndDegradeGracefullyWhenAiUnavailable() throws Exception {
        // 1. 正常分诊链路：验证内部 Token、W3C traceparent、优先级/技能组回写与 ai_call_log 成本落账
        SIMULATE_AI_DOWN.set(false);
        CreateTicketDTO dto = new CreateTicketDTO();
        dto.setTitle("支付回调超时 ERR_PAY_50402");
        dto.setDescription("商户回调超过 5 秒超时");
        dto.setErrorLog("ERR_PAY_50402");

        ResponseEntity<JsonNode> created = restTemplate.exchange(
                "/api/v1/tickets",
                HttpMethod.POST,
                new HttpEntity<>(dto, authHeaders()),
                JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        Long ticketId = created.getBody().at("/data/id").asLong();

        outboxRelayScheduler.relayPendingEvents();
        waitUntilStatus(ticketId, "PENDING_CLAIM");

        assertThat(CAPTURED_INTERNAL_TOKEN.get()).isEqualTo("phase2-contract-secret");
        assertThat(CAPTURED_TRACEPARENT.get()).matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-01$");

        TicketDO triaged = ticketMapper.selectById(ticketId);
        assertThat(triaged.getPriority()).isEqualTo("P1");
        assertThat(triaged.getSkillGroupId()).isEqualTo(paymentGroupId);
        assertThat(triaged.getTriagePayload()).contains("ERR_PAY_50402");

        AiCallLogDO callLog = aiCallLogMapper.selectOne(new LambdaQueryWrapper<AiCallLogDO>()
                .eq(AiCallLogDO::getTicketId, ticketId)
                .eq(AiCallLogDO::getScene, "TRIAGE"));
        assertThat(callLog).isNotNull();
        assertThat(callLog.getStatus()).isEqualTo("SUCCESS");
        assertThat(callLog.getModelName()).isEqualTo("qwen-turbo");
        assertThat(callLog.getTotalTokens()).isEqualTo(402);

        // 2. AI 宕机/503 降级演练：提单主链路 0 个 500，工单自动落入 PENDING_CLAIM 人工池并记 DEGRADED 台账
        SIMULATE_AI_DOWN.set(true);
        CreateTicketDTO degradedDto = new CreateTicketDTO();
        degradedDto.setTitle("AI 离线时提单降级验证");
        degradedDto.setDescription("验证 ai-service 不可用时主链路零 500");

        ResponseEntity<JsonNode> degradedCreated = restTemplate.exchange(
                "/api/v1/tickets",
                HttpMethod.POST,
                new HttpEntity<>(degradedDto, authHeaders()),
                JsonNode.class);
        assertThat(degradedCreated.getStatusCode()).isEqualTo(HttpStatus.OK);
        Long degradedTicketId = degradedCreated.getBody().at("/data/id").asLong();

        outboxRelayScheduler.relayPendingEvents();
        waitUntilStatus(degradedTicketId, "PENDING_CLAIM");

        TicketDO degradedTicket = ticketMapper.selectById(degradedTicketId);
        JsonNode degradedNode = objectMapper.readTree(degradedTicket.getTriagePayload());
        assertThat(degradedNode.get("degraded").asBoolean()).isTrue();
        assertThat(degradedNode.get("reason").asText()).isEqualTo("AI_HTTP_503");

        AiCallLogDO degradedLog = aiCallLogMapper.selectOne(new LambdaQueryWrapper<AiCallLogDO>()
                .eq(AiCallLogDO::getTicketId, degradedTicketId)
                .eq(AiCallLogDO::getScene, "TRIAGE"));
        assertThat(degradedLog).isNotNull();
        assertThat(degradedLog.getStatus()).isEqualTo("DEGRADED");
    }

    private HttpHeaders authHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(customerToken);
        return headers;
    }

    private void waitUntilStatus(Long ticketId, String targetStatus) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            TicketDO row = ticketMapper.selectById(ticketId);
            if (row != null && targetStatus.equals(row.getStatus())) {
                return;
            }
            Thread.sleep(150L);
        }
        assertThat(ticketMapper.selectById(ticketId).getStatus()).isEqualTo(targetStatus);
    }
}
