# ResolveFlow 真实踩坑与排障记录

> 按时间顺序记录开发、联调、压测与部署过程中真实遇到的问题、根因分析、修复方案与验证结果。

---

## PITFALL-001：本机默认 PATH 为 JDK 25 与系统 Python 3.14，存在生态兼容隐患

- **阶段**：Phase 0（环境检查）
- **现象**：执行 `java -version` 输出 `25.0.5`，执行 `python --version` 输出 `3.14.5`，且 `uv` 未安装。
- **根因**：Spring Boot 3.5.x + MyBatis-Plus/Lombok 在 JDK 25 上容易触发注解处理器与字节码兼容问题；Python 3.14 上 `pymilvus` / `grpcio` 等 C 扩展 wheel 生态不如 3.12 稳定。
- **修复方案**：
  1. Java 构建与运行显式指定本机已安装的 JDK 21（`E:\Study\java\java21\java21`），并在 `pom.xml` 中锁死 `<release>21</release>`；
  2. 安装 `uv` 并在 `ai-service/` 中用 `.python-version` 锁定 `3.12`，由 `uv` 独立托管 Python 3.12 运行时，不污染系统 Python 3.14。
- **验证方式**：`& 'E:\Study\java\java21\java21\bin\java.exe' -version` 确认输出 `21.0.10 LTS`。

---

## PITFALL-002：LangGraph Redis Checkpointer 在普通 Redis 7 镜像上会报错

- **阶段**：Phase 0（中间件选型前排雷）
- **现象**：查阅 `langgraph-checkpoint-redis` 依赖要求发现，其初始化索引依赖 `FT.CREATE`（RediSearch）与 `JSON.SET`（RedisJSON）。
- **根因**：普通 `redis:7-alpine` 镜像不含 RediSearch 与 RedisJSON 模块，Phase 3 调用 `AsyncRedisSaver.setup()` 时会直接报命令不存在。
- **修复方案**：在 `deploy/compose/docker-compose.yml` 中直接锁定 `redis:8.10.2`（Redis 8 原生内置 RedisJSON 与 RediSearch）。
- **验证方式**：容器启动后通过 `redis-cli MODULE LIST` 确认 `search` 与 `ReJSON` 模块已加载。

---

## PITFALL-003：同机其他项目容器占用默认端口导致绑定冲突风险

- **阶段**：Phase 0（Docker 环境探测）
- **现象**：`docker ps` 发现同机 `lotflow-*` 容器占用了 `5432`、`6379`、`5672`、`15672`、`19530`、`9091`、`9000-9001` 等标准默认端口。
- **根因**：两套独立项目均使用默认宿主机端口，不能同时运行在同一宿主机默认端口上。
- **修复方案**：明确两项目不并发运行；启动 ResolveFlow 前先 `docker stop` 停止 `lotflow-*` 容器（仅停止不删卷，保留原项目数据），ResolveFlow 继续使用简洁的标准默认端口并在 `.env` 中保留端口可配置能力。
- **验证方式**：停止占用容器后启动 ResolveFlow 全套中间件，确认全部端口正常绑定且 `healthy`。

---

## PITFALL-004：PostgreSQL 首次初始化期间 `pg_isready` 误报就绪导致 Langfuse Prisma 报 P1001

- **阶段**：Phase 0（中间件一键拉起验收）
- **现象**：首次执行 `docker compose up -d` 时，`postgres` 已标记为 `healthy`，但 `langfuse` 紧接着执行 Prisma 迁移时报错 `Error: P1001: Can't reach database server at postgres:5432` 并退出。
- **根因**：官方 PostgreSQL 镜像在空数据目录首次启动时，会先拉起一个仅监听本地 Unix Socket 的临时实例执行 `/docker-entrypoint-initdb.d/*.sql`，完成后重启并开放 TCP `5432`。如果 healthcheck 仅写 `pg_isready -U ...` 而未指定 `-h 127.0.0.1`，`pg_isready` 会连上临时 Unix Socket 提前返回 `healthy`，下游容器在 PG 重启切换 TCP 的瞬间发起连接即失败。
- **修复方案**：
  1. 将 `postgres` 健康检查改为显式 TCP 探活：`pg_isready -h 127.0.0.1 -p 5432 -U ... -d ...`；
  2. 为 `langfuse` 增加 `restart: on-failure:5` 应对冷启动瞬态抖动。
- **验证方式**：重新拉起后，Langfuse Prisma 迁移顺利完成，`/api/public/health` 返回 `200 OK`，全部 7 个中间件容器均为 `healthy`。

---

## PITFALL-005：Langfuse v2（Next.js）默认绑定容器 HOSTNAME 网卡导致 `127.0.0.1` 健康检查失败

- **阶段**：Phase 0（Langfuse 健康检查验收）
- **现象**：Langfuse 日志显示 `All migrations have been successfully applied` 且 `Ready in 1683ms`，但容器持续处于 `starting`，健康检查 `fetch('http://127.0.0.1:3000/api/public/health')` 返回非零退出码。
- **根因**：Next.js standalone 服务默认读取容器环境变量 `HOSTNAME`（容器短 ID，解析为桥接网卡 IP 如 `172.25.0.8`），并未监听 `127.0.0.1` 或 `0.0.0.0`。
- **修复方案**：在 `deploy/compose/docker-compose.yml` 的 `langfuse.environment` 中显式设置 `HOSTNAME: "0.0.0.0"`。
- **验证方式**：重建 `resolveflow-langfuse-1` 后，`docker inspect` 迅速变为 `healthy`，宿主机访问 `http://127.0.0.1:3000/api/public/health` 返回 `200 {"status":"OK"}`。

---

## PITFALL-006：Redisson 在 `spring.data.redis.password=""` 时仍发送 `AUTH` 导致 Testcontainers 握手失败

- **阶段**：Phase 1（Testcontainers 集成测试）
- **现象**：Redis 测试容器未设置密码，测试类通过 `@DynamicPropertySource` 将 `spring.data.redis.password` 覆盖为空字符串 `""`，结果 Redisson 启动报错 `ERR AUTH <password> called without any password configured for the default user`。
- **根因**：`redisson-spring-boot-starter` 对非 `null` 的空字符串密码仍会发起 `AUTH` 命令，而 Redis 8 默认无密码时会直接拒绝 `AUTH`。
- **修复方案**：在 Testcontainers 启动 Redis 8 时显式传入 `redis-server --requirepass test_redis_pwd` 并与配置对齐，既消除空串认证坑，也让集成测试完整覆盖带密码鉴权的 Redis 链路。
- **验证方式**：`mvn test` 全部单测与集成测试全绿通过。

---

## PITFALL-007：Milvus 2.6 单篇发布路径频繁调用 `flush()` 导致 40 篇入库耗时超 70 秒并产生碎片 Segment

- **阶段**：Phase 2（Milvus 2.6 ACL-RAG 实时入库集成测试）
- **现象**：将 40 条种子语料逐篇调用 `publish_article_version()` 写入 Milvus 2.6 时，集成测试阻塞超过 70 秒未返回。
- **根因**：原实现在每次 `upsert` 后显式调用 `client.flush()`，强制 Milvus 同步封存当前 Growing Segment 并刷写 MinIO；连续 40 次 `flush()` 不仅造成秒级累积延迟，还会制造大量碎片小段影响后续 HNSW 检索效率。
- **修复方案**：移除单篇发布路径中的手动 `flush()`，改为在建集合、旧版本查询与 `hybrid_search` 中显式声明 `consistency_level="Strong"`，既保证知识库发布后强一致立即可查，又避免频繁封段。
- **验证方式**：修复后重跑 `pytest -v`，40 条语料入库 + 全量跨部门/角色/租户零越权 + 原子版本切活在数秒内全绿通过。

---

## PITFALL-008：`openai 3.x` 底层迁移至 `httpx2` 导致传入 `httpx.Timeout` 抛 `TypeError`

- **阶段**：Phase 2（FastAPI 启动与单测）
- **现象**：初始化 `AsyncOpenAI(timeout=httpx.Timeout(...))` 报错 `TypeError: Invalid timeout: expected a number, None, a tuple or httpx2.Timeout, got <class 'httpx.Timeout'>`。
- **根因**：`openai==3.66.0` 内部 HTTP 传输层切换至 `httpx2`，不再接受 `httpx.Timeout` 实例。
- **修复方案**：`AsyncOpenAI` 的 `timeout` 参数统一传入 `float` 秒数（`settings.llm_timeout_seconds`），解耦底层 `httpx` / `httpx2` 类型绑定。
- **验证方式**：`ruff check` 与 `pytest -v` 全部 7 项测试零告警全绿通过。

---

## PITFALL-009：Spring Security 6 无状态 JWT 下 `SseEmitter` 结束时触发 `ASYNC` 二次分发报 `Access Denied`

- **阶段**：Phase 3（Java SSE 流式网关集成测试）
- **现象**：`/api/v1/copilot/tickets/{id}/diagnose/stream` 在流式事件推送完成后，Tomcat `CoyoteAdapter.asyncDispatch` 抛出 `AuthorizationDeniedException: Access Denied`，客户端连接被异常截断报 `PrematureCloseException`。
- **根因**：Spring Security 6 默认会对 `DispatcherType.ASYNC` 二次分发再次鉴权；由于系统采用 `SessionCreationPolicy.STATELESS` 且 `JwtAuthenticationFilter` 继承 `OncePerRequestFilter`（默认跳过异步分发），二次分发时 `SecurityContext` 为空被当成匿名请求拒绝。
- **修复方案**：在 `SecurityConfig` 的 `authorizeHttpRequests` 中显式配置 `.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()`，仅放行已通过初始 `REQUEST` 鉴权的异步收尾分发，保持所有外部请求 100% 受 JWT 与 `@PreAuthorize` 保护。
- **验证方式**：`Phase3SseHitlMcpIntegrationTest` 全绿通过，SSE 正常流、HITL 审批恢复与客户端断连止损全部验收通过。

---

## PITFALL-010：Python `agent/evolve_graph.py` 反向导入路由层触发循环依赖导致 Pytest 收集失败

- **阶段**：Phase 4（Python 验收测试）
- **现象**：运行 `pytest` 时收集阶段报错 `ImportError: cannot import name 'AppContainer' from partially initialized module 'ai_service.core.container'`。
- **根因**：`core/container.py` 装配 `agent/evolve_graph.py`，而 `evolve_graph.py` 为复用正则报错码提取函数反向导入了 `api/v1/triage.py`，`triage.py` 又导入 `core/container.py`，形成 `container → evolve_graph → triage → container` 环路。
- **修复方案**：将纯函数 `extract_error_codes` 下沉至无内部依赖的 `ai_service/core/text_utils.py`，`evolve_graph.py` 与 `api/v1/triage.py` 均改为单向引用 `core/text_utils.py`（`triage.py` 保留符号导出兼容历史测试）。
- **验证方式**：`ruff check src tests` 零告警，全量 13 项 `pytest`（含真实 Milvus 2.6 与 Redis 8 集成测试）全部通过。

---

## PITFALL-011：Vue 页面外层 CSS `transform` 动画导致内部 `position: fixed` 抽屉相对长页面偏移

- **阶段**：Phase 5（真实 SaaS 前端实机浏览器 E2E 验收）
- **现象**：在工单详情页滚动到下方点击「参考依据」打开右侧抽屉时，抽屉高度被拉长至 1793px 且头部偏移到 `y = -556px` 视口之外。
- **根因**：页面根节点 `.animate-in` 使用了 `animation-fill-mode: both` 保持终态 `transform: translateY(0)`，按 CSS 规范任意非 `none` 的 `transform` 都会创建新的 containing block，使内部 `position: fixed` 退化为相对页面容器而非浏览器视口定位。
- **修复方案**：将阅读抽屉包裹进 Vue 3 `<Teleport to="body">` 直接挂载至 `<body>`，并将动画终态改为 `transform: none` 取消 `both` 残留。
- **验证方式**：浏览器重新回归 `/tickets/1` 点击参考依据 `①`，抽屉精准贴齐视口顶部（`y=0, height=680.8px`），标题、部门标签、文档内容与关闭按钮完整可见且可一键关闭。






