# ResolveFlow

一个面向 B 端技术支持场景的多租户工单协作与辅助排障系统。

项目把**工单业务控制面（Java 21 / Spring Boot 3.5）**和**大模型工作流服务（Python 3.12 / FastAPI / LangGraph）**拆分为两个独立服务：Java 负责多租户鉴权、工单状态机、高并发抢单、SLA 时效、审批与事务一致性；Python 保持无状态，仅负责检索、工具调用和内容生成，不直接连接业务数据库。

## 界面预览

以下为本地运行环境的实际界面截图（Vue 3 + Java 21 + Python 3.12 + PostgreSQL 16 + Redis 8 + RabbitMQ 4 + Milvus 2.6 + 通义千问 `qwen-plus`）：

### 工单中心
支持多维度筛选、关键字检索、实时 SLA 倒计时、一键受理及导出当前列表为 CSV。

![工单中心](docs/screenshots/01-ticket-hall.png)

### 工单详情与智能排查
顶部展示 5 阶段处理进度；左侧记录客户描述、报错日志与公开/内部沟通记录；右侧基于当前客服有权限查看的知识库文档和实时服务状态流式生成排查建议，引用标记支持点击展开原文，触发高风险操作时自动挂起并转入审批。

![工单详情与智能排查](docs/screenshots/02-ticket-ai-diagnosis.png)

### 审批中心
集中处理 P0 事故升级、客户赔付等敏感审批请求。二线专家或管理员审批通过后，自动恢复被挂起的排障工作流并写回工单结论。

![审批中心](docs/screenshots/03-approval-center.png)

### 团队知识库
按「全员可见 / 指定业务组可见 / 仅专家与主管可见」三级权限隔离文档；支持在线编辑、抽屉阅读以及下架归档（归档后同步删除 Milvus 中对应向量分片）。

![团队知识库](docs/screenshots/04-knowledge-base.png)

### 服务效能看板
统计团队 SLA 按时履约率、客户满意度评分（CSAT）、模型调用成功率、日配额消耗以及最近调用记录。

![服务效能看板](docs/screenshots/05-service-analytics.png)

### 团队与组织管理
管理员可维护客服、二线专家和客户账号，配置角色、启用/停用状态及所属业务组，并新建业务支持组。

![团队与组织管理](docs/screenshots/06-team-management.png)

## 系统架构

```mermaid
flowchart LR
    Web["Vue 3 + TypeScript 前端 (:5173)"]

    subgraph Java["Java 业务控制面 (:8080)"]
        API["REST API & SSE 代理<br/>JWT / 多租户 / RBAC / 限流配额"]
        Ticket["工单状态机 / 抢单 / SLA / CSAT"]
        Outbox["Transactional Outbox 中继"]
        KB["知识库与向量同步补偿"]
        Internal["内部只读接口 /internal/v1/*"]
    end

    subgraph Python["Python 无状态 AI 服务 (:8000)"]
        Triage["进单自动分派"]
        Graph["LangGraph 排查工作流<br/>Hybrid RAG + FastMCP + HITL"]
        Evolve["结单经验提取<br/>PII 脱敏 + 相似度查重"]
    end

    subgraph Infra["基础设施 (Docker Compose)"]
        PG[("PostgreSQL 16<br/>业务数据 + Flyway")]
        Redis[("Redis 8<br/>分布式锁 / Lua 限流<br/>LangGraph Checkpointer")]
        MQ[("RabbitMQ 4<br/>异步队列 + DLQ")]
        Milvus[("Milvus 2.6<br/>Dense + BM25 + ACL 过滤")]
        LLM["通义千问 DashScope API"]
    end

    Web <-->|HTTP / SSE| API
    API --> Ticket & KB
    Ticket --> PG & Redis
    Ticket --> Outbox --> MQ
    MQ -->|异步消费| Java
    API <-->|X-Internal-Token| Triage & Graph & Evolve
    KB -->|AfterCommit + Outbox 重试| Python
    Graph -->|FastMCP 只读查询| Internal
    Graph & Evolve --> Milvus & Redis & LLM
    Triage --> LLM
```

### 几个主要设计决策

更多背景与取舍见 [docs/adr.md](docs/adr.md)，开发过程中遇到的具体问题记录在 [docs/pitfalls.md](docs/pitfalls.md)。

- **Python 不直连业务库**：所有业务表只由 Java 读写。AI 在排查时需要查询客户等级、历史工单或服务健康度，统一通过 FastMCP 调用 Java 的 `/internal/v1/*` 只读接口，且工具入参中不暴露 `tenant_id` / `user_id` / `role`，避免 Prompt 注入导致越权查询。
- **并发抢单双层防护**：`POST /api/v1/tickets/{id}/claim` 先通过 Redisson `tryLock` 挡掉瞬时并发热点，再在 PostgreSQL 中用 `WHERE id = ? AND status = 'PENDING_CLAIM' AND version = ?` 做条件更新兜底，保证同一工单不会被重复认领。
- **异步事件可靠性**：进单分派、结单沉淀、知识库同步失败补偿均采用 Transactional Outbox 模式（与业务数据同事务写入 `outbox_event` 表），配合 RabbitMQ Publisher Confirm、死信队列和消费端 `consumed_event` 去重，避免丢消息或重复调用模型。
- **检索权限前置过滤**：知识库按父子分块写入 Milvus 2.6，查询时把租户和可见范围标签下推到向量检索过滤条件中，而不是召回后再过滤，避免跨部门文档泄露或 Top-K 结果被无权文档占满。
- **知识库 PG 与 Milvus 一致性**：发布、修改权限或下架归档在事务 `AfterCommit` 后调用 Python 更新/删除向量；若 AI 服务短暂不可用，自动写入 Outbox 异步重试队列，并保留手动重索引入口。
- **人工审批中断与恢复（HITL）**：排查工作流判断需要升级 P0 或发起赔付时，通过 LangGraph `interrupt()` 暂停执行并将状态持久化到 Redis 8；专家在审批中心提交决定后，通过 `Command(resume=...)` 恢复执行。

## 功能概览

- **账号与权限**：客户自助注册（后端固定角色为 `CUSTOMER`）、登录、修改个人姓名与密码、管理员维护团队成员和业务支持组（含防管理员停用自身校验）。
- **工单流转**：提单、自动分派、抢单受理、转派同事或跨组移交、调整紧急度并重算 SLA、手动或自动发起审批、标记解决、重新打开、结单、1–5 星客户满意度评价、列表 CSV 导出。
- **辅助排障与知识沉淀**：SSE 流式诊断输出（支持点击停止即时中断下游生成）、引用溯源抽屉、结单后自动进行双层 PII 脱敏（手机号、邮箱、身份证、银行卡、订单号、密钥、JWT、内网 IP 等，保留 `127.0.0.1` 等本地回环地址）并与已有文档做余弦查重，经专家对比审阅后发布入库。

## 压测与检索评测

评测数据集、复现脚本和原始输出 JSON 均保存在仓库中，详细分析见 [docs/eval-report.md](docs/eval-report.md)。

### 200 并发抢单测试

脚本：[scripts/bench_claim_200.py](scripts/bench_claim_200.py) / [scripts/k6_claim_200.js](scripts/k6_claim_200.js)（每轮同时释放 200 个请求竞争同一张待受理工单，共测 3 轮 600 次请求）：

| 轮次 | 并发数 | 抢单成功 (200) | 冲突拦截 (409) | 异常 (5xx) | 吞吐量 (QPS) | P50 / P99 |
|---|---:|---:|---:|---:|---:|---:|
| Round 1 | 200 | 1 | 199 | 0 | 303.1 | 551.5 ms / 642.3 ms |
| Round 2 | 200 | 1 | 199 | 0 | 317.7 | 434.8 ms / 609.3 ms |
| Round 3 | 200 | 1 | 199 | 0 | 222.8 | 817.7 ms / 849.8 ms |

3 轮结果均为单人成功、0 超卖、0 服务端报错，回查数据库工单终态与版本号全部一致。

### 90 题知识检索与安全评测（Milvus 2.6 + DashScope）

脚本：[ai-service/tests/evals/run_rag_ablation.py](ai-service/tests/evals/run_rag_ablation.py)（基于 40 篇 B 端排障语料，涵盖 40 题检索、15 题越权/注入、15 题域外问题、10 题 PII 脱敏与 10 题查重）：

| 实验方案 | 检索配置 | Recall@1 | Recall@3 | MRR@5 | 报错码 Exact R@3 | 平均耗时 |
|---|---|---:|---:|---:|---:|---:|
| V1 基线 | 固定分块 + 纯稠密向量 (`text-embedding-v3`) | 87.50% | 97.50% | 0.9313 | 95.83% | 169.2 ms |
| **V2（采用）** | **父子分块 + ACL 前置过滤 + Dense + BM25 RRF** | **90.00%** | **100.00%** | **0.9500** | **100.00%** | **170.4 ms** |
| V3 重排对比 | V2 + `gte-rerank-v2` 直接覆盖排序 | 80.00% | 95.00% | 0.8863 | 91.67% | 312.2 ms |

> 评测发现：在包含明确报错码（如 `ERR_PAY_50402`）的工单场景下，直接用纯语义精排模型覆盖 RRF 排序，容易把口语化的历史工单排到标准手册前面，并增加约 140 ms 延迟。因此线上默认采用 V2 混合检索方案。
>
> 安全与脱敏专项：15 题跨部门/越权注入测试 **0 次泄露**；10 题多类 PII 脱敏 **10/10 零残留**；10 题余弦查重分级 **10/10 准确**。

## 本地运行

### 环境依赖
- Docker & Docker Compose
- JDK 21、Maven 3.9+
- Python 3.12、uv
- Node.js 20+、pnpm

### 启动步骤

1. **启动中间件（PostgreSQL 16、Redis 8、RabbitMQ 4、Milvus 2.6、Langfuse）**

```bash
cp deploy/compose/.env.example deploy/compose/.env
# 如需接入通义千问，在 deploy/compose/.env 中填写 DASHSCOPE_API_KEY
docker compose -f deploy/compose/docker-compose.yml up -d
```

2. **启动 Python AI 服务（端口 `8000`）并导入示例知识库**

```bash
cd ai-service
uv sync
uv run python ../scripts/seed_milvus_kb.py
uv run uvicorn ai_service.main:app --host 127.0.0.1 --port 8000
```

3. **启动 Java 后端（端口 `8080`）**

```bash
cd backend
DEMO_SEED_ENABLED=true AI_TRIAGE_ENABLED=true AI_EVOLVE_ENABLED=true AI_KB_PUBLISH_ENABLED=true \
  mvn spring-boot:run
```

4. **启动 Vue 3 前端（端口 `5173`）**

```bash
cd web
pnpm install
pnpm run dev
```

启动后访问 `http://localhost:5173/login`。支持自助注册客户账号，也可使用初始化好的演示账号直接登录（密码统一为 `Pass1234!`）：

| 用户名 | 角色 | 说明 |
|---|---|---|
| `admin` | 团队管理员 | 含团队与业务组管理、审批、知识库、效能看板 |
| `l2_expert` | 二线专家 | 全业务组排障、审批处理、知识发布与归档 |
| `l1_pay` | 一线客服 | 仅限「支付与清结算组」及公开知识 |
| `l1_auth` | 一线客服 | 仅限「认证与账号安全组」及公开知识 |
| `customer` | 企业客户 | 提单、跟踪进度、重新打开与服务打分 |

### 运行自动化测试

```bash
# Java 单元测试与 Testcontainers 集成测试（15 个用例）
cd backend && mvn test

# Python 代码检查与测试（14 个用例）
cd ai-service && uv run ruff check src tests && uv run pytest -v

# 前端类型检查与构建
cd web && pnpm run build
```

## 目录结构

```text
ResolveFlow/
├── backend/              # Java 21 + Spring Boot 3.5 控制面源码与 Flyway 迁移
├── ai-service/           # Python 3.12 + FastAPI + LangGraph + Milvus 检索与评测
├── web/                  # Vue 3 + TypeScript + Vite 前端工作台
├── deploy/compose/       # Docker Compose 编排与 .env.example 模板
├── contracts/            # Java 与 Python 内部接口 OpenAPI 契约
├── scripts/              # 200 并发压测脚本、知识库初始化脚本、环境检查脚本
└── docs/                 # 架构说明、ADR、踩坑记录、评测报告及截图
```