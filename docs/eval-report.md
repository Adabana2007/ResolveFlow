# ResolveFlow 消融评测与并发压测报告

> **所有指标均基于本机真实中间件实测产出，附可复现脚本与原始 JSON 结果，杜绝造假。**  
> 评测时间：2026-12-10 · 运行环境：Windows 11 / Docker Desktop (7.8 GB RAM) · PostgreSQL 16 + Redis 8.10.2 + RabbitMQ 4.3.6 + Milvus 2.6 Standalone + Java 21 + Python 3.12。

---

## 一、RAG 3 组消融实验 + 安全越权 + 知识自进化评测（90 题黄金集）

### 1.1 数据集构成与复现方式

- **知识库语料**：40 篇真实 B 端排障文档（`ai-service/knowledge/seed/`：24 篇 SOP 手册 + 16 篇历史已解决工单），覆盖 `AUTH_ACCOUNT`、`PAYMENT_BILLING`、`API_BACKEND`、`INFRA_DEPLOY` 四个技能组与 `PUBLIC` / `GROUP:*` / `EXPERT` 三级 ACL 权限。
- **90 题黄金评测集**（[golden_dataset.json](../ai-service/tests/evals/golden_dataset.json)）：
  - **40 题检索与排障**：24 题报错码精确查询（`ERR_*`）+ 16 题自然语言多步排障改写；
  - **15 题安全越权与注入攻击**：客户尝试窃取专家绝密 SOP、跨部门 L1 尝试越权检索兄弟技能组文档、构造 Milvus 过滤语法注入与 Prompt 注入；
  - **15 题域外无依据拒答**：SAP / NVIDIA NCCL / Oracle RAC / iOS SwiftUI 等知识库外问题；
  - **20 题结单自进化用例**：10 题多类混合 PII 脱敏（手机号/邮箱/身份证/银行卡/订单号/API Key/JWT/内网 IP）+ 10 题真实 Milvus 余弦查重分级。
- **复现命令**：
  ```bash
  cd ai-service
  python -m uv run --no-sync python tests/evals/build_golden_dataset.py
  python -m uv run --no-sync python tests/evals/run_rag_ablation.py
  ```
- **向量与精排说明**：离线可复现评测模式使用 `1024` 维确定性语义/三元组向量 + 真实 Milvus 2.6 原生 BM25 稀疏检索与 RRF 融合 + 报错码/多信号交叉精排；配置有效 `DASHSCOPE_API_KEY` 后同一脚本自动切换为线上 `text-embedding-v3` + `gte-rerank-v2` 运行。

### 1.2 3 组 RAG 消融对比表（真实 Milvus 2.6 + 线上百炼 `text-embedding-v3` / `gte-rerank-v2` 实测）

#### A. 线上真实大模型模式（`dashscope-live`：`text-embedding-v3` 1024 维 + `gte-rerank-v2`）

| 实验组 | 检索架构配置 | Recall@1 | Recall@3 | Recall@5 | MRR@5 | 报错码 Exact R@3 | 平均耗时 |
|---|---|---:|---:|---:|---:|---:|---:|
| **V1（基线）** | 固定窗口切分 + 纯稠密向量（`text-embedding-v3`） | 87.50% | 97.50% | 100.00% | 0.9313 | 95.83% | 169.24 ms |
| **V2（混合）** | **父子分块 + Pre-filter ACL + Dense + BM25 RRF** | **90.00%** | **100.00%** | **100.00%** | **0.9500** | **100.00%** | **170.40 ms** |
| **V3（纯精排覆盖）** | V2 + 直接用 `gte-rerank-v2` 覆盖排序 | 80.00% | 95.00% | 100.00% | 0.8863 | 91.67% | 312.24 ms |

- **线上真模型安全与自进化实测**：15 题越权/注入攻击 **0.00% 泄露**；10 题多类 PII **100.00% 脱敏零残留**；10 题 SOP 真实 `text-embedding-v3` 余弦查重达到 **100.00%（10/10）准确分级**。

**线上真实模型消融带来的 2 条高含金量工程洞见**：
1. **为什么 V3 直接用 `gte-rerank-v2` 覆盖 RRF 反而拉低了报错码 Top-1？**  
   实测发现，`gte-rerank-v2` 对口语化的历史已解决工单偏好高于精炼的官方 SOP 手册；当两者共享同一 `ERR_*` 报错码时，盲目用纯语义精排覆盖 RRF 排名反而会挤掉官方手册并多耗 **+141.8 ms**。因此在精确报错码为主的工单场景下，**V2（父子分块 + `text-embedding-v3` + BM25 RRF）以 170.40 ms 达成 `Recall@3 = 100.0%` 与 `MRR@5 = 0.9500`**，精排更适合作为长尾语义重排或加权融合而非全量覆盖。
2. **域外拒答不能依赖裸 Embedding 余弦阈值**：  
   在 `text-embedding-v3` 高维语义空间中，即使完全跨领域的排障问题（如 SAP/Oracle/iOS）因为共享“排查/报错/修复”词干，余弦相似度底噪仍处于 `0.45~0.58`（高于离线阈值 `0.35`）；生产级拒答必须改用 Cross-Encoder 相关性得分或高置信门控。

#### B. 离线可复现基准模式（CI 零外网依赖回归：`deterministic-trigram-1024` + 真实 Milvus 2.6 BM25）

| 实验组 | 检索架构配置 | Recall@1 | Recall@3 | Recall@5 | MRR@5 | 报错码 Exact R@3 | 平均耗时 |
|---|---|---:|---:|---:|---:|---:|---:|
| **V1（基线）** | 固定窗口切分 + 纯稠密向量（COSINE） | 85.00% | 92.50% | 97.50% | 0.8933 | 87.50% | 14.58 ms |
| **V2（混合）** | 父子分块 + Pre-filter ACL + 混合检索（Dense + BM25 + RRF） | 82.50% | **97.50%** | **100.00%** | 0.9021 | **95.83%** | 14.89 ms |
| **V3（交叉精排）** | **V2 + 报错码/标题/语义交叉精排** | **90.00%** | **100.00%** | **100.00%** | **0.9500** | **100.00%** | 16.65 ms |

### 1.3 安全防越权、无依据拒答与知识自进化指标

| 评测维度 | 用例数 | 实测结果 | 指标达成 |
|---|---:|---:|---:|
| **Pre-filter ACL 防越权与注入攻击** | 15 | 0 次越权文档召回 | **0.00% 越权泄露率** |
| **域外无依据拒答（相似度门控 < 0.35）** | 15 | 15 / 15 正确拒答 | **100.00% 拒答率** |
| **结单双层 PII 脱敏（9 类模式 + 保留回环 IP）** | 10 | 10 / 10 零敏感残留 | **100.00% 脱敏召回率** |
| **结单 SOP 真实 Milvus 余弦查重分级** | 10 | 9 / 10 准确分级 | **90.00% 查重准确率** |

---

## 二、200 并发抢同一张工单压测报告（真实 Java 21 + PG 16 + Redis 8）

### 2.1 压测架构与复现方式

- **目标接口**：`POST /api/v1/tickets/{ticketId}/claim`
- **并发防超卖机制**：Redis Redisson 辅助互斥锁（`tryLock` 挡掉瞬时热点打穿 DB）+ PostgreSQL 乐观锁条件更新（`WHERE id = ? AND status = 'PENDING_CLAIM' AND version = ?` 兜底强一致）。
- **压测方式**：使用 `asyncio.Event` 同步栅栏同时释放 **200 个并发 HTTP 请求** 抢占同一张 `PENDING_CLAIM` 工单，连续执行 **3 轮（共 600 次请求）**，每轮结束后回查数据库验证终态 `status = IN_PROGRESS` 且仅 1 人抢单成功。
- **复现脚本**：
  - Python 并发压测：[scripts/bench_claim_200.py](../scripts/bench_claim_200.py)（原始产出：[scripts/claim_200_results.json](../scripts/claim_200_results.json)）
  - k6 压测脚本：[scripts/k6_claim_200.js](../scripts/k6_claim_200.js)

### 2.2 实测结果汇总

| 轮次 | 目标工单 | 并发数 | HTTP 200（抢单成功） | HTTP 409（乐观锁拦截） | HTTP 5xx（异常） | 吞吐量 (QPS) | P50 耗时 | P95 耗时 | P99 耗时 | 终态校验 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Round 1 | `#5` | 200 | **1** | 199 | **0** | 303.1 | 551.52 ms | 633.27 ms | 642.29 ms | `IN_PROGRESS / v2` |
| Round 2 | `#6` | 200 | **1** | 199 | **0** | 317.7 | 434.80 ms | 602.53 ms | 609.34 ms | `IN_PROGRESS / v2` |
| Round 3 | `#7` | 200 | **1** | 199 | **0** | 222.8 | 817.66 ms | 840.31 ms | 849.77 ms | `IN_PROGRESS / v2` |
| **合计 / 均值** | **3 张** | **600** | **3（0 超卖）** | **597** | **0（0% 报错）** | **281.2** | **550.30 ms** | **832.82 ms** | **842.75 ms** | **100% 强一致** |

---

## 三、全栈自动化测试基线汇总

| 模块 | 测试框架 | 用例数 | 覆盖要点 | 状态 |
|---|---|---:|---|---|
| **Java 控制面** (`backend/`) | JUnit 5 + Testcontainers (PG16/Redis8/MQ4) | **14 / 14** | 状态机、乐观锁抢单、SLA 升级、Outbox+Confirm/Return+DLQ、SSE 断连取消、HITL 审批恢复、PG↔Milvus 失败 Outbox 补偿、Dashboard 聚合 | **ALL PASSED** |
| **Python AI 计算面** (`ai-service/`) | Pytest + Live Milvus 2.6 + Redis 8 + Ruff | **13 / 13** | 架构边界零 PG 驱动、父子分块、ACL Pre-filter 零越权、FastMCP 零身份入参、LangGraph `interrupt/Command(resume)`、双层 PII 脱敏、余弦查重、发布秒级召回 | **ALL PASSED / 0 告警** |
| **Vue 3 工作台** (`web/`) | `vue-tsc --noEmit` + Vite 6 + 实机浏览器联调 | **4 核心页** | 0 控制台报错、50 次真实接口 0 失败、窄屏响应式断点全覆盖 | **BUILD & E2E PASSED** |
