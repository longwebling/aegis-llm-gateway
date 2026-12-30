# Aegis 网关边界用例与排查记录

> **修复前快照**。下文的失败结果、行号及默认测试范围均对应当时的版本。当前默认构建已包含复现类，详见[修复与验证结果](../../../docs/BUG_FIXES.md)和[面试案例](../../../docs/INTERVIEW_CASES.md)。

基线为 `main@05323e7`。本次只增加测试和说明。**建议先处理跨租户缓存复用、长密钥尾部未脱敏、截断回答被当作完整回答复用**。前两项影响数据隔离和隐私，第三项会让一次截断持续影响后续请求。

## 验证范围

| 检查 | 结果 |
| --- | --- |
| Maven 默认测试 | 43 通过 |
| 仓库已有的 [GatewayBugReproduction](java/com/aegis/gateway/core/GatewayBugReproduction.java) | 10 通过 |
| 本次显式运行的三个复现类 | 29 个用例，9 个对照通过，20 个用例断言失败，0 个运行错误，0 个跳过 |
| 控制台 | `npm run typecheck`、`npm run lint` 通过。Node 模拟流验证正常结束、错误事件和无结束标志的 EOF，三种结果均符合预期 |

20 个失败用例对应下表 19 个场景。流式与非流式截断各失败一次，合在一行。多个场景可能共享同一根因。缓存 C1、C2、C3 在[旧报告](../../../docs/BUG_REVIEW.md)中已有记录，这次重新验证了当前代码，并增加非流式回填覆盖。旧报告中的首字切换、缺少结束帧、结束原因、转发字段、RPM 补充及前端错误提示问题在相应用例中未再复现。

优先级按影响和触发条件评估。跨租户用例按默认隔离的预期编写。路由超时和上游空响应的用例采用切换备用通道作为验收条件。已确认的现象分别是路由时间预算未生效、空响应被判成功，修复时也可按产品约定返回明确的错误。

测试使用 JDK 23.0.2、Maven 3.9.4 和 Node 26.13.0。网关用例用 WebTestClient 绑定真实控制器，在过滤器中注入模拟租户，用 WebClient 的 ExchangeFunction 提供上游响应。使用真实缓存、内存限流器、路由和编排器。超时用 Reactor 虚拟时间推进。部分测试直接调用编排器、脱敏器和审计转换函数。未对真实模型、Redis、MySQL、Kafka 或浏览器做端到端验证，无法据此估计线上发生频率。

## 复现方法

在仓库根目录用 PowerShell 运行。修复前最后一条命令返回非零退出码，修复后三条命令均应通过。

```powershell
mvn test
mvn -pl gateway-core -am test '-Dtest=GatewayBugReproduction' '-Dsurefire.failIfNoSpecifiedTests=false'
mvn -pl gateway-core -am test '-Dtest=*BoundaryReproduction' '-Dsurefire.failIfNoSpecifiedTests=false'
```

每次显式运行后，详细结果位于 `gateway-core/target/surefire-reports/`。表格中的用例链接分别指向 [GatewayBoundaryReproduction](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java)、[StreamBoundaryReproduction](java/com/aegis/gateway/core/StreamBoundaryReproduction.java) 和 [OperationsBoundaryReproduction](java/com/aegis/gateway/core/OperationsBoundaryReproduction.java)。修复后建议把通过的用例纳入默认回归集。

## 一、缓存隔离与回答完整性

下列场景使用同一逻辑模型、低温度及允许缓存的路由。对照显示同租户重复提问可命中，显式设置 `X-Aegis-No-Cache: true` 可得到新的上游回答。

| 优先级 | 观察到的结果 | 根因与建议 | 复现用例 |
| --- | --- | --- | --- |
| 高 | 租户 1 预热后，租户 2 对同一问题收到 `HIT` 和租户 1 的 `Hello` | [控制器](../main/java/com/aegis/gateway/core/controller/ChatCompletionController.java#L81)没有传入租户，[缓存](../main/java/com/aegis/gateway/core/cache/SemanticCacheService.java#L75)仅按模型筛选再比较向量。先按租户和模型分区，再做相似检索 | [Gateway L159](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L159 "anotherTenantShouldNotReuseTheFirstReply") |
| 高 | C1 系统指令从英语改成法语，结果仍为 `Hello` | [提示词提取](../main/java/com/aegis/gateway/core/cache/SemanticCacheService.java#L191)只取最后一条 user 内容。系统指令及前置上下文应精确匹配，无法确定上下文等价时跳过缓存 | [Gateway L167](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L167 "newSystemInstructionShouldNotReuseTheOldAnswer") |
| 高 | C3 上游以 `length` 结束，放宽输出限制后重试仍得到截断的 `abc`，结束原因变成 `stop`。流式和非流式写入均复现 | [非流式回调](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L163)和[流式回调](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L219)只传正文，[回放](../main/java/com/aegis/gateway/core/cache/SemanticCacheService.java#L130)固定写 stop。只缓存明确完成且满足输出约束的普通文本 | [Gateway L187](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L187 "truncatedAnswerShouldNotBecomeCompleteOnReplay") 两种模式 |
| 中 | C2 问 `2-3` 命中 `2+3` 的结果 5，相似度 1.0000 | [本地向量化](../main/java/com/aegis/gateway/core/cache/LocalHashEmbeddingService.java#L24)删除运算符，两者都变成 `23`。算式、代码等宜保留符号并精确匹配，单独调高阈值无效 | [Gateway L178](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L178 "subtractionShouldNotHitAddition") |
| 中 | 非流式原文 `1234567😀end` 经缓存 SSE 回放后变为 `1234567??end` | [切片](../main/java/com/aegis/gateway/core/cache/SemanticCacheService.java#L145)按 8 个 UTF-16 单元截取，割开代理对。按 Unicode 码点选择边界，同时检查在线流式切片 | [Gateway L204](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L204 "cachedStreamShouldPreserveEmojiAtSliceBoundary") |

## 二、流式脱敏与增量透传

普通跨块手机号对照通过。下列结果来自脱敏器输出的 SSE 帧，使用合成数据。工具和推理字段的两个用例覆盖与正文同帧的情况。

| 优先级 | 观察到的结果 | 根因与建议 | 复现用例 |
| --- | --- | --- | --- |
| 高 | 连续的模拟密钥跨过默认 128 字符滞留上限后，后续 12 个字符仍出现在输出中 | [强制推进](../main/java/com/aegis/gateway/core/guardrail/StreamingPiiRedactor.java#L113)先替换已收到的前缀，后续内容失去关联。保留“仍在同一敏感词内”的状态，直到边界出现，避免仅扩大缓冲区 | [Stream L47](java/com/aegis/gateway/core/StreamBoundaryReproduction.java#L47 "longSyntheticKeyShouldStayRedactedPastTheHoldLimit") |
| 高 | 短正文与 `tool_calls` 同帧，下一帧只有正文，客户端收到完整正文但丢失工具调用 | [缓冲分支](../main/java/com/aegis/gateway/core/guardrail/StreamingPiiRedactor.java#L101)暂扣整帧，下一帧覆盖模板。仅缓冲正文，对非正文增量单独保序转发一次 | [Stream L53](java/com/aegis/gateway/core/StreamBoundaryReproduction.java#L53 "aShortMixedDeltaShouldKeepItsToolCallWhenTheNextFrameReplacesTheTemplate") |
| 中 | 正文与 `reasoning_content` 同帧，单次推理增量在输出中出现两次 | [尾部刷新](../main/java/com/aegis/gateway/core/guardrail/StreamingPiiRedactor.java#L143)复制了已转发过的完整模板。补发正文时只保留必要的标识和正文 | [Stream L62](java/com/aegis/gateway/core/StreamBoundaryReproduction.java#L62 "flushingTheTailShouldNotRepeatReasoning") |

## 三、路由、限流与终止条件

| 优先级 | 观察到的结果 | 根因与建议 | 复现用例 |
| --- | --- | --- | --- |
| 高 | 300 TPM 下，请求未配置模型先得到 404，随后的合法请求被 `TPM_LIMIT_EXCEEDED` 拒绝。相同预算直接发合法请求成功 | [控制器](../main/java/com/aegis/gateway/core/controller/ChatCompletionController.java#L141)先预扣，[编排器](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L67)随后才解析路由。解析失败未执行校准，且[限流器](../main/java/com/aegis/gateway/core/ratelimit/DualRateLimiter.java#L87)忽略实际用量 0。可提前校验路由，或对明确未调用上游的请求释放 TPM 预扣。RPM 策略可独立决定 | [Gateway L235](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L235 "localRouteMissShouldNotConsumeTheNextCallsTokenBudget") |
| 高 | 已收到上游报告的 15 个 Token 后意外 EOF，审计 502 正确，但校准回调为 0 次。正常结束对照回调一次 | [异常分支](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L243)标记已结算后直接记录失败。最终通道失败时也应按已知 usage 结算一次，同时禁止回填缓存 | [Gateway L314](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L314 "interruptedStreamWithKnownUsageShouldSettleExactlyOnce") |
| 高 | 上游已发 `[DONE]`，响应体保持打开。推进虚拟时间超过通道超时后，编排器在 DONE 后又发 `MID_STREAM_ERROR`，审计为 502，已知 15 个 Token 没有触发校准 | [状态机](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L342)只标记终止，[成功回调](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L212)还在等传输层结束。转发 DONE 后完成当前流，保留 DONE 之前的 usage 帧 | [Gateway L286](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L286 "doneShouldCompleteAndSettleEvenIfTheConnectionStaysOpen") |
| 高 | 非流式主通道返回 HTTP 200 空响应体，客户端也收到空 200，日志记录成功。主通道返回 503 时能正常切备 | [适配器](../../../gateway-provider/src/main/java/com/aegis/gateway/provider/adapter/OpenAiCompatibleAdapter.java#L69)产生空 Mono，[成功回调](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L151)接受 null。建议在记录成功前把空响应转成可重试的上游错误 | [Gateway L244](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L244 "emptySuccessResponseShouldFailOverInsteadOfReturningAnEmpty200") |
| 中 | 路由首字阈值 100 ms，主通道延迟 500 ms、通道超时 30 s，仍用了主通道。同样将通道超时改成 100 ms 后走备用 | [路由表](../../../deploy/sql/init.sql#L60)定义了首字超时，[适配器](../../../gateway-provider/src/main/java/com/aegis/gateway/provider/adapter/OpenAiCompatibleAdapter.java#L93)只读通道超时。应对收到首个有效增量前的等待单独计时 | [Gateway L339](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L339 "firstTokenShouldRespectTheRouteTimeoutEvenIfChannelTimeoutIsLonger") |
| 中 | 正常流只有 `total_tokens=15`，校准回调收到 15，但审计中输入与输出之和为 0 | [成功路径](../main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java#L216)分别使用总数与明细。持久化时保留已知总数，缺少分项时标明未知或估算 | [Gateway L324](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L324 "totalOnlyUsageShouldAgreeWithTheAuditRecord") |

## 四、协议、管理和监控

| 优先级 | 观察到的结果 | 根因与建议 | 复现用例 |
| --- | --- | --- | --- |
| 高 | 手动热刷新收到模拟数据库错误，接口仍返回 `status=ok`，声称已经重新加载 | [管理控制器](../../../gateway-admin/src/main/java/com/aegis/gateway/admin/controller/AdminManagementController.java#L219)把刷新异常转成空完成。手动刷新应返回失败，更新配置时应分别反馈保存和生效状态 | [Operations L29](java/com/aegis/gateway/core/OperationsBoundaryReproduction.java#L29 "failedManualRefreshShouldNotReportSuccess") |
| 中 | Embeddings 的 float 数组对照成功，Base64 字符串在两个通道都解码失败，最终返回 502 | [请求适配器](../../../gateway-provider/src/main/java/com/aegis/gateway/provider/adapter/OpenAiCompatibleAdapter.java#L101)转发 encoding_format，[响应 DTO](../../../gateway-common/src/main/java/com/aegis/gateway/common/dto/EmbeddingResponse.java#L34)只接收数字列表。支持两种返回类型，或在入口明确拒绝未支持的格式 | [Gateway L269](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L269 "base64EmbeddingShouldSurviveTheResponseDecoder") |
| 中 | `messages=[null]` 被接受后在护栏触发空指针，返回 500 | [请求 DTO](../../../gateway-common/src/main/java/com/aegis/gateway/common/dto/ChatCompletionRequest.java#L28)只校验容器非空，[护栏](../main/java/com/aegis/gateway/core/guardrail/GuardrailService.java#L81)直接解引用。验证消息元素非空并返回 400 | [Gateway L221](java/com/aegis/gateway/core/GatewayBoundaryReproduction.java#L221 "nullMessageShouldBeRejectedAsBadInput") |
| 中 | 仅在 YAML 定义的通道返回 400，经过日志实体转换与回放后从 `UPSTREAM` 变为 `GUARDRAIL / PROMPT_INJECTION_DETECTED` | [写入转换](../../../gateway-observability/src/main/java/com/aegis/gateway/observability/sink/CallLogBatchWriter.java#L115)丢失阶段和错误码，[回放逻辑](../main/java/com/aegis/gateway/core/observability/ObservabilityHydrationService.java#L113)在缺失通道 ID 时依状态码推测。建议保存原始阶段与错误码，历史记录无法识别时标示未知 | [Operations L42](java/com/aegis/gateway/core/OperationsBoundaryReproduction.java#L42 "replayShouldNotTurnAnUpstream400IntoALocalGuardrailBlock") |
| 低 | 取最近 60 秒，步长 300 秒时曲线统计 2 次，摘要只有 1 次。步长 60 秒时一致 | [分桶计算](../../../gateway-observability/src/main/java/com/aegis/gateway/observability/store/TimeSeriesBuckets.java#L86)强制至少取一整步，把窗口外的请求算进去。限制步长不超过窗口，或明确拒绝该组合。控制台默认两个时间范围未触发该条件 | [Operations L62](java/com/aegis/gateway/core/OperationsBoundaryReproduction.java#L62 "timeSeriesShouldExcludeRequestsOlderThanTheWindowEvenForLargeSteps") |

## 仅从代码观察到的其他风险

以下未计入上述失败数，值得补充集成验证。

- [缓存回填](../main/java/com/aegis/gateway/core/controller/ChatCompletionController.java#L148)未记录实际通道或配置版本。路由切换、主通道恢复后，旧通道返回的结果可能继续命中。可在配置生效时更新缓存版本，明确降级回答是否允许缓存。
- [批量写入](../../../gateway-observability/src/main/java/com/aegis/gateway/observability/sink/CallLogBatchWriter.java#L87)在写库前已将记录移出队列，写入失败只记日志。停机时触发异步写入后也没有等待完成。建议用临时数据库验证写入中断、恢复和停机时的记录数。
- [Playground 快捷键](../../../gateway-dashboard/src/pages/Playground.tsx#L130)直接调用 `send()`，按钮上的等待和非空校验未覆盖快捷键。请求未结束时再次发送，两个回调可能追加到同一输出区域。可在发送函数入口统一校验，并按请求标识隔离增量。
