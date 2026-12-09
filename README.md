# Aegis LLM Gateway — 企业级多模型 AI 网关与可观测治理平台

> 架设在「业务应用 / AI Agent」与「各大模型厂商」之间的统一流量调度、成本控制、安全护栏与可观测基础设施。
>
> **项目定位**：面向高并发、长连接 SSE 流式场景的 Java 响应式 AI 基础设施（可作为后续 `nexus-aiops-agent` 多智能体排障助手的底层统一模型网关）。

---

## 一、 项目背景与核心痛点

传统微服务 API 网关（如 Nginx、常规 Spring Cloud Gateway）面向短连接、固定报文与 QPS 限流，无法直接满足大模型生产落地的 4 大痛点：

1. **长连接流式响应（SSE）**：单次大模型调用可持续 5~30 秒，传统 Servlet 阻塞线程模型在高并发下极易耗尽线程池。
2. **Token 维度成本失控**：单次请求消耗的 Token 差异可达百倍，仅靠 QPS 限流无法控制成本，急需 RPM + TPM 双维度治理。
3. **上游厂商割裂与不稳定**：DeepSeek、通义千问（Qwen）、OpenAI 等接口细节、限流策略、超时概率各不相同，单点故障直接导致业务不可用。
4. **安全合规与重复成本**：企业内部调用外部大模型存在 PII（手机号、身份证、AK/SK）泄露风险；高频相似问答反复请求上游会造成严重的延迟与费用浪费。

---

## 二、 系统核心架构

一次 `POST /v1/chat/completions` 请求在网关内的完整响应式处理链路如下：

```mermaid
flowchart TD
    Client["客户端 (OpenAI SDK / Agent)"] --> F1["1. 鉴权与租户上下文 Filter<br/>校验平台 Key / 注入 TraceId"]
    F1 --> F2["2. 输入安全护栏 Filter<br/>Prompt 注入检测 / PII 脱敏"]
    F2 --> F3{"3. 语义缓存 Filter<br/>单轮 & 低温度 & 相似度 ≥ 0.95?"}
    F3 -- "命中" --> CacheHit["模拟 SSE 流式回放返回<br/>毫秒级 TTFT / 0 Token 成本"]
    F3 -- "未命中" --> F4["4. 双维度限流 Filter<br/>Redis + Lua 校验 RPM & 预扣 TPM"]
    F4 --> F5["5. 动态路由与容灾 Router<br/>逻辑模型映射 / Resilience4j 首字前 Failover"]
    F5 --> F6["6. WebClient 流式透传<br/>非阻塞 Flux / 滑动窗口脱敏 / doOnCancel 断连止损"]
    F6 --> Async["7. 异步后置处理 (不阻塞主链路)<br/>TPM 校准 / 写入语义缓存 / MQ 异步落盘日志与计费"]
    CacheHit --> Async
```

---

## 三、 技术栈选型

| 层次 | 技术选型 | 选型考量 |
| :--- | :--- | :--- |
| **运行环境与框架** | JDK 21 + Spring Boot 3.4+ + **Spring WebFlux (Reactor / Netty)** | 大模型 SSE 属于典型 IO 密集型长连接，响应式非阻塞模型可大幅降低线程切换与内存开销 |
| **存储与缓存** | MySQL 8 + Redis 7（Lua 脚本）+ **Redis Stack / PGVector** | MySQL 存配置与明细；Redis + Lua 保证原子限流；向量存储支撑语义缓存 ANN 检索 |
| **高可用治理** | Resilience4j（CircuitBreaker / Retry / TimeLimiter） | 支持 Reactive 响应式编排，实现上游超时/429 自动熔断与备用通道切换 |
| **异步与可观测** | Kafka / RocketMQ（二选一）+ Micrometer + Prometheus | 主链路零阻塞，异步批量落盘调用指标、TTFT、Token 消耗与成本统计 |
| **压测与工具** | 自研 Mock LLM Server + k6 / JMeter + `jtokkit` | 离线低成本压测网关吞吐与额外延迟，避免压测消耗真实 API 额度 |
| **管理控制台** | **React 18 + Vite + TypeScript + Tailwind CSS + Recharts** | Linear 极简暗黑 Bento 控制台 + 赛博指挥大屏，基于 SSE 实时驱动请求链路拓扑动画、分桶延迟 P50/P95 与调用审计 |

---

## 四、 核心功能清单

| 模块 | 优先级 | 功能描述 |
| :--- | :---: | :--- |
| **多模型统一代理** | P0 | 兼容 OpenAI `/v1/chat/completions`、`/v1/embeddings` 协议；Adapter 模式适配 DeepSeek、Qwen、OpenAI 兼容接口；支持非流式与 SSE 流式透传 |
| **租户与凭证管理** | P0 | 签发平台专属 API Key（屏蔽上游真实密钥）、租户配额配置、密钥哈希存储与权限校验 |
| **动态路由与容灾** | P0 | 支持逻辑模型别名路由（权重 / 成本优先 / 延迟优先）；上游超时、429、5xx 触发首字前自动熔断与备用通道 Failover |
| **RPM + TPM 双维限流** | P0 | Redis + Lua 令牌桶限流；采用「请求前预估预扣 + 结束后真实校准（多退少补）」解决流式输出 Token 未知问题 |
| **异步可观测与计费** | P0 | MQ 异步落盘 TraceId、TTFT（首字延迟）、总耗时、Prompt/Completion Token、费用与错误归因 |
| **语义缓存** | P1 | 文本 Embedding + 向量相似度检索，命中后按固定节奏切片模拟 SSE 流式回放；内置防误命中跳过规则 |
| **流式安全护栏** | P1 | 输入侧 Prompt 注入检测与 PII 脱敏；输出侧基于**滑动字符窗口**解决敏感词跨 SSE Chunk 截断漏检问题 |
| **压测工具链** | P0 | 自研可配置延迟、吐字速率与故障率的 `gateway-mock-llm`，配合 k6 输出完整压测报告 |

---

## 五、 5 大核心技术难点设计

### 1. SSE 流式非阻塞透传与断连止损
* 全程基于 Reactor `Flux<ServerSentEvent<String>>` 非阻塞透传，严禁在 Netty EventLoop 线程中执行阻塞 IO（如同步 JDBC/Redis 调用）。
* 通过 `doOnCancel()` 监听客户端提前断开（如用户点击“停止生成”），立刻向上游发送 `cancel` 信号关闭上游连接，防止继续消耗 Token。

### 2. 流式场景下的 TPM 限流（预扣 + 异步校准）
* **请求前预扣**：通过本地分词库（`jtokkit`）计算 `Prompt Token`，叠加 `max_tokens`（或默认预估值），由 Redis + Lua 脚本原子校验并扣减 RPM 与预估 TPM。
* **结束后校准**：从流式末尾 `usage` 字段获取真实消耗 Token（上游缺失时本地补算），计算差值并异步归还或补扣至 Redis 令牌桶。

### 3. “首字前” Failover 容灾边界
* 仅在**建立连接阶段或首字（TTFT）输出之前**发生超时、429、5xx 时，触发 Resilience4j 熔断并无感切换至备用模型池。
* 若已向客户端输出部分内容后中途断流，不再重新切换模型从头生成（避免前端拼接乱码），而是返回标准流式错误事件并记录异常 Trace。

### 4. 语义缓存防误命中策略
* 仅在满足以下全部条件时才触发语义缓存查询与写入：
  * 单轮对话（`messages.size() <= 2`）；
  * 低随机性（`temperature <= 0.3`）；
  * 未携带 Tool Calling / Function Calling 定义，且请求头未声明 `X-Aegis-No-Cache: true`。

### 5. 跨 Chunk 敏感词滑动窗口脱敏
* 针对手机号、身份证号、密钥在流式吐字时被拆分到多个 Chunk 导致正则漏检的问题，在输出流中维护一个固定长度（如 20 字符）的滑动缓冲区，对窗口拼接后的文本做 PII 检测与掩码替换，再将安全前缀推送给客户端，流结束时 flush 剩余缓冲。

---

## 六、 规划目录结构（Maven 多模块）

```text
aegis-llm-gateway/
├── README.md                        # 本项目设计说明与开发清单
├── pom.xml                          # 父 POM（统一依赖与版本管理）
├── deploy/                          # Docker Compose（MySQL/Redis/MQ/Prometheus）与初始化 SQL
├── gateway-common/                  # OpenAI 兼容协议 DTO、统一异常与错误码、Trace 上下文
├── gateway-provider/                # 多厂商模型适配器（Adapter 模式：OpenAI / DeepSeek / Qwen / Mock）
├── gateway-core/                    # 网关核心服务（Spring WebFlux）
│   ├── filter/                      # 鉴权、安全护栏、语义缓存、限流、审计采集过滤器链
│   ├── router/                      # 动态路由策略与首字前 Failover 容灾调度
│   ├── ratelimit/                   # Redis + Lua RPM/TPM 双维度令牌桶实现
│   ├── cache/                       # Semantic Cache 向量检索与模拟流式回放
│   └── guardrail/                   # 输入检测与输出滑动窗口 PII 脱敏器
├── gateway-observability/           # MQ 消费者：异步批量落盘调用日志、Token 计费与指标聚合
├── gateway-admin/                   # 管理端 REST API（租户/Key、模型通道、路由规则、监控大盘）
├── gateway-mock-llm/                # 压测专用 Mock 大模型服务（支持 SSE 流速与故障注入）
├── gateway-dashboard/               # 独立部署前端监控与治理控制台（React + Vite + TS + Nginx）
└── benchmark/                       # k6 / Java 21 压测脚本与压测对比报告
```

---

## 七、 核心数据库表设计（5 张核心表）

1. **`tenant`（租户表）**：`id`、`name`、`status`、`rpm_limit`、`tpm_limit`、`monthly_budget`、`created_at`
2. **`api_key`（平台凭证表）**：`id`、`tenant_id`、`key_hash`、`key_prefix`、`allowed_models`（JSON）、`expire_at`、`status`
3. **`model_channel`（上游模型通道表）**：`id`、`provider_type`（deepseek/qwen/openai/mock）、`base_url`、`encrypted_api_key`、`actual_model`、`weight`、`input_price_per_1k`、`output_price_per_1k`、`status`
4. **`route_rule`（动态路由规则表）**：`id`、`logical_model`（如 `fast-chat` / `reasoning-pro`）、`strategy`（WEIGHT / COST / LATENCY）、`primary_channel_ids`、`fallback_channel_ids`、`timeout_ms`、`enable_cache`
5. **`llm_call_log`（异步调用明细表）**：`id`、`trace_id`、`tenant_id`、`logical_model`、`actual_channel_id`、`http_status`、`ttft_ms`、`total_latency_ms`、`prompt_tokens`、`completion_tokens`、`cost_amount`、`cache_hit`、`error_msg`、`created_at`

---

## 八、 4 周开发清单（Checklist）

### Week 1：骨架搭建、核心代理与 SSE 流式透传
- [ ] 初始化 Maven 多模块工程与 `deploy/docker-compose.yml`（MySQL 8 + Redis 7 + Kafka/RocketMQ）
- [ ] 定义 OpenAI 兼容协议请求/响应 DTO（`gateway-common`）
- [ ] 实现多厂商 Adapter 接口，接入 2~3 个上游模型（DeepSeek / Qwen / Mock）
- [ ] 打通 WebFlux 非阻塞 SSE 流式透传，验证 `doOnCancel()` 客户端断连及时取消上游订阅

### Week 2：鉴权、动态路由、双维限流与熔断容灾
- [ ] 完成 5 张核心表建表 SQL 及租户/API Key 鉴权 Filter
- [ ] 编写 Redis + Lua 脚本，实现租户级 RPM + TPM（预扣 + 结束异步校准）限流
- [ ] 实现权重/成本动态路由与 Resilience4j 首字前熔断 + 备用通道 Failover

### Week 3：语义缓存、流式安全护栏与异步可观测
- [ ] 集成 Embedding + Redis Stack（或 PGVector）实现语义缓存及防误命中规则
- [ ] 实现输入 PII 脱敏与输出**滑动窗口**跨 Chunk 敏感词脱敏 Filter
- [ ] 接入 MQ 异步发送调用指标（TraceId、TTFT、总耗时、Token、费用）并完成消费落盘

### Week 4：Mock 压测、调优与可视化看板
- [ ] 完成 `gateway-mock-llm`（支持配置首字延迟、吐字速率、随机 429/超时故障率）
- [ ] 编写 k6 压测脚本，记录并整理三组对比数据：
  - 高并发 SSE 长连接下网关自身引入的平均/P99 额外延迟与 GC 表现；
  - 开启语义缓存前后的命中率、TTFT 降幅与 Token 成本降幅；
  - 模拟上游 30% 故障率下，开启 Failover 前后的整体请求成功率对比。
- [x] 完成前后端分离管理控制台（`gateway-dashboard`），支持实时链路数据包动画、时间序列监控、在线流式 Playground、调用审计与赛博作战大屏

---

## 九、 快速启动与可观测控制台

### 1. 启动后端与本地 Mock 大模型
```bash
# 终端 1：启动 Mock LLM 服务（默认端口 8089）
mvn -pl gateway-mock-llm -am spring-boot:run

# 终端 2：启动 Aegis 核心网关（默认端口 8080，未启动 Redis 时自动降级为内存限流）
mvn -pl gateway-core -am spring-boot:run
```

### 2. 启动前端控制台（`gateway-dashboard`）

**方式 A：本地开发模式（Vite Dev Server 反代至 `localhost:8080`）**
```bash
cd gateway-dashboard
npm install
npm run dev
# 浏览器访问 http://localhost:5173
```

**方式 B：Docker Compose 容器化部署（Nginx 同源反代 + SSE 无缓冲透传）**
```bash
cd deploy
docker compose up -d --build dashboard
# 浏览器访问 http://localhost:5173
```

### 3. 控制台核心页面
- **总览 (`/`)**：Linear 极简暗黑 Bento 布局，展示吞吐堆叠面积图、P50/P95/TTFT 延迟曲线（10s 环形分桶）、按治理层统计的拦截环形图，以及由 `/admin/events/stream` SSE 实时驱动的**网关请求链路数据包动画**（鉴权 → ACL → 护栏 → 语义缓存 → 限流 → 路由/熔断 → 上游通道）。
- **Playground (`/playground`)**：在线流式对话测试台，内置正常对话、PII 脱敏、Prompt 注入拦截、语义缓存命中预设，右侧实时回放单次请求经过的治理层轨迹，并支持一键发送混合/突发（429）演示流量。
- **通道与路由 (`/channels`)**：上游通道卡片（Resilience4j 熔断器状态、滑动窗口失败率、单价与耗时）及逻辑模型动态路由/Failover 拓扑。
- **调用审计 (`/audit`)**：SSE 实时滚动审计表，支持按链路阶段（Stage）、HTTP 状态码与关键字过滤，点击任意行可展开侧边抽屉查看完整原始事件。
- **赛博大屏 (`/war-room`，快捷键 `F`)**：全屏指挥中心模式，支持一键触发实时演示流量投屏展示。

---

## 十、 验收标准（简历可用标准）

- [ ] 任意兼容 OpenAI SDK 的客户端（如 Python `openai`、Spring AI、ChatBox）替换 `base_url` 与 `api_key` 后可无缝流式对话。
- [ ] 能通过压测与故障注入现场演示：**熔断自动切换备模型**、**语义缓存毫秒级命中回放**、**TPM 限流触发**、**PII 自动脱敏**与**异步监控大盘实时刷新**。
- [ ] 为后续项目三（`nexus-aiops-agent`）提供稳定的 `fast-chat`（路由小模型）与 `reasoning-pro`（根因大模型）统一入口。
