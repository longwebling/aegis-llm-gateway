# 网关边界修复计划

目标是按 [19 个复现场景和 3 个风险](../../../gateway-core/src/test/BOUNDARY_REVIEW.md) 逐项修复。保持 Java 21、WebFlux、JUnit 5、React 和已有 API。先保留失败断言，再通过真实代码验证。生产库升级只交付脚本，不执行。

## 分工与验收

- [x] 在 gateway-core 的 GatewayBoundaryReproduction 加入同预算截断、切换通道、主通道恢复、无路由请求测试。先运行 `mvn -pl gateway-core -am test '-Dtest=*BoundaryReproduction' '-Dsurefire.failIfNoSpecifiedTests=false'`，核对失败项。
- [x] 由 ChatCompletionController 在预扣前调用 ResilientLlmOrchestrator.resolveCandidates，传递同一候选列表。SemanticCacheService 在查找与写回时复用固定的租户、指令、模型、配置版本、输出约束和实际主通道。数字及算式精确比较，SSE 按码点切分。
- [x] 编排器通过候选列表重载接收缓存回调，拒绝截断、降级、工具结果。分别验证首个有效增量前的超时、空响应、DONE 后连接未关闭、已知 usage 后异常、取消的结算次数和审计值。
- [x] StreamingPiiRedactor 单独处理非正文增量与缓冲正文，验证跨块长密钥、相邻分隔符、尾帧和 Unicode。ChatCompletionRequest 验证消息元素，EmbeddingResponse 和 Mock 支持两种向量格式。
- [x] AdminManagementController 报告刷新失败，TimeSeriesBuckets 约束步长，CallLogBatchWriter 与 ObservabilityHydrationService 保留审计字段并覆盖异步失败与关停。提供新旧库脚本。
- [x] Playground 将按钮和快捷键交给同一发送入口，验证空白、同一时刻重复提交、异常后恢复。
- [x] 默认 Maven 测试加入复现类，执行完整测试、Node 测试、类型检查、lint 与构建。以实际结果撰写 docs/BUG_FIXES.md 和 docs/INTERVIEW_CASES.md。
