# ResolveFlow 系统架构与边界设计

## 1. 总体架构

```mermaid
flowchart TB
    Web["Vue 3 + TypeScript 工作台（4个核心页）"] -->|HTTP + JWT / SSE| Java

    subgraph ControlPlane["Java 业务控制面（Spring Boot 3.5.16 / Java 21）"]
        Java["API 接入 / RBAC & ACL 下推 / SSE 流式网关 & Lua 限流"]
        TicketCore["工单状态机 / 乐观锁并发抢单 / SLA 幂等升级"]
        Approval["高危动作审批流 (HITL) / SOP 草稿 Diff 审核发布"]
        Outbox["Outbox 本地消息表 + RabbitMQ 异步编排 + DLQ"]
    end

    subgraph DataPlane["Python 无状态 AI 计算面（FastAPI + LangGraph / Python 3.12）"]
        Triage["进单结构化分诊 + Top-3 相似工单"]
        Agent["LangGraph 诊断 Agent + FastMCP 只读工具"]
        RAG["Pre-filter ACL + Hybrid (Dense+BM25+RRF) + Rerank"]
        Evolve["结单知识自进化（价值门控→PII脱敏→SOP提炼→查重）"]
    end

    Java -->|"HTTP/JSON + SSE + W3C traceparent + AclContext"| DataPlane
    Outbox -->|RabbitMQ 持久队列 + DLQ| DataPlane
    Agent -->|FastMCP 只读调用（服务端注入身份）| Java

    ControlPlane --> PG[("PostgreSQL 16 + Flyway（13张表）")]
    ControlPlane --> Redis[("Redis 8（锁 / Lua限流 / Checkpointer）")]
    DataPlane --> Milvus[("Milvus 2.6（Dense + BM25 Sparse + ACL标量索引）")]
    DataPlane --> Redis
    DataPlane --> Langfuse["Langfuse v2（LLM 链路与成本观测）"]
```

## 2. 不可逾越的双栈边界

1. **Java 控制面是唯一业务权威写入口**：租户、用户、技能组、工单状态机、抢单并发控制、SLA、审批单、知识库元数据、Token 配额、审计日志全部只在 Java 的 PostgreSQL 事务内写入。
2. **Python 计算面严格无状态且禁写业务库**：仅操作 Milvus、Redis（LangGraph Checkpoint）与阿里云百炼 LLM/Embedding/Rerank API；读取客户工单/账号/服务健康状态一律经 `X-Internal-Token` 鉴权调用 Java `/internal/mcp/*` 只读接口。
3. **权限由 Java 权威计算并下推**：Java 校验 JWT 后构造 `AclContext(tenantId, skillGroupIds, role, userId)` 透传至 Python；Python 在 Milvus 向量检索阶段执行 **Pre-filter（前置标量过滤）**。

## 3. 13 张 PostgreSQL 核心表概览

| 业务域 | 数据表 | 核心职责 |
|---|---|---|
| 租户与权限 | `tenant`、`sys_user`、`skill_group`、`user_skill_group` | 多租户配额、RBAC 角色、技能组归属 |
| 工单与审批 | `ticket`、`ticket_comment`、`ticket_event_log`、`approval_ticket` | 工单状态机、乐观锁抢单、SLA、审计日志、HITL 审批单 |
| 知识与自进化 | `kb_article`、`kb_draft` | 正式知识库（ACL+版本）、AI 结单提炼 SOP 草稿与查重 Diff |
| 消息与治理 | `outbox_event`、`consumed_event`、`ai_call_log` | Outbox 可靠投递、MQ 消费幂等去重、AI Token/耗时成本台账 |

## 4. 跨服务错误码与降级策略

| Python 返回状态码 | 含义 | Java 控制面处理策略 |
|---|---|---|
| `400` / `401` / `403` | 契约/鉴权错误 | 不重试，直接记错并告警 |
| `422` | 业务参数或 Schema 校验失败 | **不重试**（避免毒丸消息无限循环），记审计日志并人工兜底 |
| `429` / `502` / `504` | 上游模型限流/网关异常/超时 | 异步链路（MQ）指数退避重试，超限进 DLQ；同步 SSE 返回友好重试提示 |
| `503` / 连接拒绝 | AI 服务不可用（如 `docker stop ai-service`） | **优雅降级**：工单主链路零 500，进单分诊自动流转 `PENDING_CLAIM` 人工池，结单提炼延后重试 |
