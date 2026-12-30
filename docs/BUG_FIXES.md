# 网关边界问题修复记录

[修复前复现报告](../gateway-core/src/test/BOUNDARY_REVIEW.md) · [面试讲解与追问](INTERVIEW_CASES.md)

基线 `05323e7` 上，三个复现类共 29 个测试，9 个对照通过，20 个失败。流式和非流式截断对应同一个问题，合计 **19 个故障场景**。另有 3 项由代码审查发现的风险，单独列出。编号沿用原报告的行序，便于逐条核对。

**升级已有 MySQL 库时，先选中网关库并执行 [upgrade-call-log.sql](../deploy/sql/upgrade-call-log.sql)，再部署应用。** 新库直接使用 [init.sql](../deploy/sql/init.sql)。新增三列均允许 NULL，旧记录沿用兼容推断。建议先备份并评估大表执行 DDL 的锁等待。控制台调用方还应分别检查 `saved` 和 `applied`。

## 01–05　缓存命中与回答完整性

[请求入口](../gateway-core/src/main/java/com/aegis/gateway/core/controller/ChatCompletionController.java) · [语义缓存](../gateway-core/src/main/java/com/aegis/gateway/core/cache/SemanticCacheService.java) · [网关回归测试](../gateway-core/src/test/java/com/aegis/gateway/core/GatewayBoundaryReproduction.java)

| 编号 | 修复前和错因 | 修复后与验证结果 |
|---|---|---|
| 01 | 只按模型筛选，租户 2 得到租户 1 的 Hello | 租户 ID 参与精确匹配。跨租户 MISS，同一租户重复请求仍可 HIT |
| 02 | 只抽取最后一条用户消息，指令改为法语仍拿到英语 | 只允许单条 user 或 system 加 user 的简单文本。精确比较系统指令、用户标识与输出约束，多轮及工具请求跳过缓存 |
| 03 | 写入时丢了结束原因，length 的半句回放成 stop | 主通道明确 stop 的完整普通文本才可写入。流式和非流式截断均跳过，同预算重试也重新生成 |
| 04 | 向量化去掉运算符，2+3 和 2-3 相似度达到 1 | 数字、运算符等命中精确规则时还要比较原文。减法请求不再拿到 5 |
| 05 | 每 8 个 UTF-16 单元切片，代理对被拆开 | 缓存回放和 Mock 按码点切分。逐帧编码再拼接保留 `1234567😀end` |

温度高于 0.3 时跳过缓存。自然语言仍可能误命中，事实敏感请求可用 `X-Aegis-No-Cache: true`。码点切片能保留编码，组合表情仍可能跨帧。

## 06–08　流式脱敏

[流式处理](../gateway-core/src/main/java/com/aegis/gateway/core/guardrail/StreamingPiiRedactor.java) · [原始复现](../gateway-core/src/test/java/com/aegis/gateway/core/StreamBoundaryReproduction.java) · [追加边界](../gateway-core/src/test/java/com/aegis/gateway/core/StreamingPiiRedactorTest.java)

| 编号 | 修复前和错因 | 修复后与验证结果 |
|---|---|---|
| 06 | 模拟密钥超过 128 字符时强制推进，后续 12 字符失去前缀保护 | 已识别的超长密钥只输出一次占位符，持续跳过续段，到分隔符恢复。覆盖极小窗口、疑似手机号前缀与尾帧 |
| 07 | 暂扣整帧，下一帧覆盖模板，工具调用丢失 | 只缓冲正文，混合帧中的工具增量按顺序透传一次 |
| 08 | 刷尾时复制整帧，推理增量重复 | 用标识、选择索引和正文构造尾帧。推理、usage、logprobs 均无重复 |

当前流式正文脱敏范围是 `choices[0].delta.content`。多候选、工具参数及推理字段需要独立的检查策略。

## 09–14　路由、流结束与计量

[编排器](../gateway-core/src/main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java) · [路由和计量测试](../gateway-core/src/test/java/com/aegis/gateway/core/OrchestratorBoundaryTest.java) · [网关复现](../gateway-core/src/test/java/com/aegis/gateway/core/GatewayBoundaryReproduction.java)

| 编号 | 修复前和错因 | 修复后与验证结果 |
|---|---|---|
| 09 | 先预扣再发现没有路由，404 用掉后续请求的 TPM | 聊天和向量请求在预扣前解析并复用候选列表。300 TPM 场景下合法请求成功 |
| 10 | 只在成功时校准，已收到 15 Token 后断流却无回调 | 最终失败也用已知 usage 校准一次，同时保留 502 审计 |
| 11 | 等连接关闭才完成，DONE 之后又发错误 | 读到 `[DONE]` 即结束。连接保持打开也能正常结算一次 |
| 12 | HTTP 200 空体被当作成功 | 聊天和向量空响应进入失败处理。有备用则重试，全空返回 502 |
| 13 | 只有通道超时生效，路由设置 100 ms 仍等到 500 ms | 每次尝试独立限制首个有效增量，角色帧和心跳无法续期。首字到达后解除该期限 |
| 14 | 只有 total_tokens 时限流记 15，审计合计为 0 | 共用用量计算。聊天以输入估计数为基础，限制在总数内，余额归输出。向量请求全算输入。合计为 15，分项费用仍是估计值 |

## 15–19　协议、管理与监控

[管理接口](../gateway-admin/src/main/java/com/aegis/gateway/admin/controller/AdminManagementController.java) · [向量响应](../gateway-common/src/main/java/com/aegis/gateway/common/dto/EmbeddingResponse.java) · [监控复现](../gateway-core/src/test/java/com/aegis/gateway/core/OperationsBoundaryReproduction.java) · [管理与回放回归](../gateway-core/src/test/java/com/aegis/gateway/core/OperationsRegressionTest.java)

| 编号 | 修复前和错因 | 修复后与验证结果 |
|---|---|---|
| 15 | 刷新异常被吞掉，手动刷新仍报成功 | 刷新失败返回 503 和 `CONFIG_RELOAD_FAILED`。写库成功但未应用时返回 saved=true、applied=false。保管首次签发的密钥，恢复后重试刷新，避免重复签发 |
| 16 | 向量只接受浮点数组，Base64 响应在两个通道解码失败 | 同一 embedding 字段支持两种 JSON 形态，浮点数组和 Base64 字符串均能往返 |
| 17 | 仅校验消息容器，`[null]` 进入护栏触发 500 | 增加元素级非空约束，非法请求返回 400 |
| 18 | 回放靠状态码和通道 ID 猜阶段，YAML 通道的上游 400 被标成注入 | 写入并优先读取 actual_channel_name、event_stage、error_code。原始通道、UPSTREAM 阶段及错误码保留 |
| 19 | 60 秒窗口配 300 秒步长时曲线越界，曲线 2 次、摘要 1 次 | 步长限制在窗口内，共享 10 秒基础桶。曲线和摘要均为 1 次，不能整除时按最早一段的实际时长计算速率 |

## 三项额外加固

| 风险 | 改动与验证 | 仍需留意 |
|---|---|---|
| [路由变更](../gateway-core/src/main/java/com/aegis/gateway/core/config/DynamicConfigSyncService.java) | 查询绑定主通道、实际模型及本地配置版本。读取与写回检查版本，备用结果跳过写入。验证主通道恢复、目标变化及查询准备后刷新 | 版本更新会使本节点旧缓存失效，短期命中率可能降低 |
| [日志批写](../gateway-observability/src/main/java/com/aegis/gateway/observability/sink/CallLogBatchWriter.java) | 写入期间保留批次，失败最多重试两次，关停限时等待。[测试](../gateway-core/src/test/java/com/aegis/gateway/core/CallLogDeliveryTest.java)覆盖事务失败、永久失败和关停排空 | 内存队列满、重试耗尽或强杀仍可能丢失。提交结果不明时重试可能重复 |
| [Playground 提交](../gateway-dashboard/src/lib/chat-submission.ts) | 按钮和快捷键共用同步占用检查。[测试](../gateway-core/src/test/js/PlaygroundSubmission.test.mjs)验证空白、重复提交、异常释放和卸载取消 | 属于单页面保护，跨标签页请求各自独立 |

## 如何复验

从仓库根目录执行。Surefire 已将 `*Reproduction` 纳入默认测试。模拟故障时日志会出现 ERROR，判断结果看测试汇总和退出码。

```powershell
mvn test
node --test gateway-core/src/test/js/*.mjs
Push-Location gateway-dashboard
npm.cmd run typecheck
npm.cmd run lint
npm.cmd run build
Pop-Location
```

本地使用 JDK 23.0.2、Java 21 编译目标、Maven 3.9.4 和 Node 26.13.0。Maven 离线运行 **110 个通过，失败、错误、跳过均为 0**，Node **6 个通过**，前端类型检查、lint、构建均通过。

独立 MySQL 8.0.34 实例验证了新建库、旧表插入历史行、连续升级两次和写入新行。旧行保留且新增列为 NULL，新行能保存三个字段。未修改现有数据库。SQL 验证与模拟仓库的故障测试分别进行，未覆盖真实数据库断线、Redis、Kafka、外部模型或浏览器端到端流程。
