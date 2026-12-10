# ResolveFlow 架构决策记录（ADR）

> 记录开发过程中真实做出的架构与技术选型决策，作为后续项目演进与面试复盘的核心素材。

---

## ADR-001：采用「Java 业务控制面 + Python 无状态 AI 计算面」双栈架构

- **日期**：2026-12-09
- **状态**：已采纳
- **背景**：项目需兼顾高并发事务（抢单、状态机、审批、Outbox）与现代 AI 工程（LangGraph HITL、FastMCP、PyMilvus 混合检索、消融评测）。
- **决策**：Java（Spring Boot 3.5 + Java 21）负责全部业务写事务、鉴权、限流、配额、SLA 与 MQ 编排；Python（FastAPI + LangGraph + Python 3.12）作为无状态 AI 计算服务，依赖层完全不引入 PostgreSQL 驱动，严禁直连写业务库。
- **权衡与收益**：
  - 避免在尚不成熟的 Java AI 生态里硬造 LangGraph/Rerank/评测轮子，同时保留 Java 强类型事务与企业并发治理优势；
  - 故障域彻底隔离：关闭 `ai-service` 容器后，核心工单主链路保持零 500 降级运行；
  - 代价是引入跨语言契约维护成本，通过 `contracts/ai-internal-openapi.yaml` + 双端契约测试与 `@JsonIgnoreProperties(ignoreUnknown = true)` 兜底。

---

## ADR-002：跨语言通信采用 OpenAPI 3.1 HTTP/JSON + SSE，而非 gRPC

- **日期**：2026-12-09
- **状态**：已采纳
- **背景**：Java 与 Python 之间存在异步批处理（分诊、结单提炼、知识发布）和同步流式诊断（SSE）两类调用。
- **决策**：统一采用 OpenAPI 3.1 契约约束的 HTTP/JSON 与 SSE（`WebClient` → `SseEmitter`），全链路透传 W3C `traceparent`。
- **权衡与收益**：AI 调用耗时瓶颈在 LLM 推理（秒级），Protobuf 二进制序列化收益微乎其微；HTTP + SSE 天然契合浏览器流式渲染与 `AbortController` 断连取消，调试和联调成本显著更低。

---

## ADR-003：业务数据库选型 PostgreSQL 16 且遵循阿里规约不建物理外键

- **日期**：2026-12-09
- **状态**：已采纳
- **背景**：项目存在多处半结构化字段（`triage_payload`、`action_payload`、`acl_tags`、`structured_sop`），且自托管 Langfuse 强依赖 PostgreSQL。
- **决策**：
  1. 统一使用 PostgreSQL 16，单实例隔离 `resolveflow` 与 `langfuse` 两个库，节省单机内存；
  2. 利用 PG `JSONB + GIN`、部分唯一索引（`WHERE is_deleted = FALSE` 完美解决逻辑删除唯一键冲突）与 `INSERT ... ON CONFLICT DO NOTHING`（幂等消费）；
  3. 严格遵循《阿里巴巴 Java 开发手册》`05-(三)6【强制】`，不建物理外键与级联，关联完整性在应用层校验并建索引，数据库层用 `CHECK` 与 `UNIQUE` 约束兜底。

---

## ADR-004：Redis 升级锁定为 Redis 8，满足 LangGraph Checkpointer 模块依赖

- **日期**：2026-12-09
- **状态**：已采纳
- **背景**：Phase 3 诊断 Agent 需要基于 `langgraph-checkpoint-redis`（`AsyncRedisSaver`）持久化 `interrupt()` 挂起状态。
- **决策**：使用 `redis:8.10.2` 替代普通 `redis:7-alpine`。
- **权衡与收益**：`langgraph-checkpoint-redis` 强依赖 `RedisJSON` 与 `RediSearch` 模块，裸 `redis:7-alpine` 会在 `setup()` 阶段报错；Redis 8 原生内置上述模块，同时完全兼容 Java 侧 Redisson 3.52 与 Lua 滑动窗口限流脚本。

---

## ADR-005：可观测平台选型 Langfuse v2 复用现有 PostgreSQL

- **日期**：2026-12-09
- **状态**：已采纳
- **背景**：本机 Docker 可用内存约 7.6 GB，且后续需部署到轻量云服务器进行公网演示。
- **决策**：采用 `langfuse/langfuse:2` 单容器部署并复用 PostgreSQL 16，而非 Langfuse v3（需额外启动 ClickHouse + Worker）。
- **权衡与收益**：在保留 Trace、Generation、Token/成本统计与评测打分核心能力的前提下，节省约 4 GB 内存开销，确保本地与轻量云稳定运行。

---

## ADR-006：Java 后端采用单 Maven 模块 + 严格分层分包

- **日期**：2026-12-09
- **状态**：已采纳
- **背景**：Java 控制面为单一部署进程。
- **决策**：不拆多 Maven 子模块，采用单模块内严格按 `controller → service(impl) → manager → mapper` + `domain` + `model(entity/dto/query/vo)` 分层治理。
- **权衡与收益**：减少 POM 版本仲裁与跨模块重构摩擦，同时完整落实阿里分层与对象隔离规约。

---

## ADR-007：模型服务锁定阿里云百炼（DashScope）一站式组合

- **日期**：2026-12-09
- **状态**：已采纳
- **决策**：分诊使用 `qwen-turbo`、诊断与 SOP 提炼使用 `qwen-plus`、向量化使用 `text-embedding-v3`（原生 1024 维，与 Milvus Schema 严格一致）、精排使用 `gte-rerank-v2`。
- **权衡与收益**：单一 API Key 覆盖 LLM + Embedding + Rerank，避免本地 CPU 跑 Rerank 导致评测和演示延迟过高。

---

## ADR-008：PostgreSQL 与 Milvus 双写采用「AfterCommit 快路径 + Outbox 异步补偿」最终一致模型

- **日期**：2026-12-10
- **状态**：已采纳
- **背景**：知识库发布、SOP 草稿转正和 ACL 权限调整需同时更新 PostgreSQL 元数据（权威源）与 Milvus 2.6 向量索引。若仅在 `AfterCommit` 同步调 Python `/v1/ai/kb/publish`，一旦 `ai-service` 短暂重启或超时，PG 权限已收紧但 Milvus 仍保留旧切片，会产生越权窗口与版本漂移。
- **决策**：
  1. 正常路径保留 `AfterCommit` 同步调用，确保专家点击发布或改 ACL 后秒级可召回、不阻塞 PG 事务连接；
  2. 同步调用失败时，自动向 `outbox_event` 写入 `KB_ARTICLE / KB_PUBLISH_RETRY` 事件，由 `OutboxRelayScheduler` 投递至持久化队列 `resolveflow.kb.publish.q`（配 DLQ）；
  3. 补偿消费者 `KbPublishCompensationConsumer` **始终回查 PG 最新 `kb_article` 记录**（而非盲信旧事件载荷），按当前最高 `active_version` 与 `acl_tags` 原子切活 Milvus，杜绝乱序消息覆盖新权限；同时在 `KbController` 暴露 `/api/v1/kb/articles/{id}/reindex` 手动兜底入口。
- **权衡与收益**：兼顾正常态低延迟与异常态强收敛，避免引入分布式事务（2PC/XA）对向量库不可用的生态限制。

---

## ADR-009：高成本 LLM MQ 消费采用「事务外只读幂等预检 + 短事务 ON CONFLICT 并发兜底」

- **日期**：2026-12-10
- **状态**：已采纳
- **背景**：结单知识自进化消费者 `TicketEvolveConsumer` 需调用 `qwen-plus` 与 Embedding，单次调用耗时长、成本高，且严禁在数据库事务内发起远程 LLM 请求。若仅在事务落库阶段判重，RabbitMQ 重投同一事件时会白耗一次 LLM Token。
- **决策**：调用 Python 前先在 `OutboxManager.isEventAlreadyConsumed()` 中执行轻量 `LIMIT 1` 只读预检（符合阿里规约禁 `COUNT(*)`），挡掉绝大多数重投；远程调用完成后再开短事务用 `INSERT ... ON CONFLICT DO NOTHING` 兜底并发竞争。
- **权衡与收益**：既避免长事务锁连接池，又防止 MQ 重投放大 LLM 账单，且保持 PostgreSQL 事务不因唯一键异常进入 aborted 状态。
