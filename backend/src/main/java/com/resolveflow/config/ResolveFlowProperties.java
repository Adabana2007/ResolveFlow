package com.resolveflow.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** ResolveFlow 自定义业务与基础设施强类型配置项。 */
@Data
@ConfigurationProperties(prefix = "resolveflow")
public class ResolveFlowProperties {

    private Security security = new Security();
    private Ai ai = new Ai();
    private Outbox outbox = new Outbox();
    private Sla sla = new Sla();
    private Observability observability = new Observability();
    private Demo demo = new Demo();

    @Data
    public static class Security {
        private String jwtSecret;
        private String jwtIssuer = "resolveflow-auth";
        private long jwtTtlSeconds = 7200L;
        private String internalToken;
    }

    @Data
    public static class Ai {
        private String baseUrl = "http://localhost:8000";
        private boolean triageEnabled = false;
        private boolean evolveEnabled = false;
        private boolean kbPublishEnabled = false;
        private int triageTimeoutMs = 15000;
        private int connectTimeoutMs = 3000;
    }

    @Data
    public static class Outbox {
        private long relayFixedDelayMs = 2000L;
        private int batchSize = 50;
        private int maxRetryCount = 5;
    }

    @Data
    public static class Sla {
        private long scanFixedDelayMs = 30000L;
        private int batchSize = 100;
    }

    @Data
    public static class Observability {
        private String langfuseBaseUrl = "http://localhost:3000";
    }

    @Data
    public static class Demo {
        private boolean seedEnabled = false;
    }
}
