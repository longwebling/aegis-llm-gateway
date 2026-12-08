# Aegis LLM Gateway 压测与量化报告指南

压测前请确保：
1. 已启动 `MockLlmApplication`（端口 `8089`）与 `AegisGatewayApplication`（端口 `8080`）；
2. 在 `gateway-core/src/main/resources/application.yml` 中临时将 `rpm-limit` 调高（如 `60000`），避免压测被租户限流拦截。

---

## 方式一：零依赖一键压测（推荐，仅需 JDK 21+）

在项目根目录执行：
```powershell
java benchmark/AegisLoadTest.java
```

脚本会自动使用 JDK 21 虚拟线程依次跑完 **直连 Mock LLM**、**过网关（无缓存）**、**过网关（开启语义缓存）** 三组对比，并直接打印 Markdown 表格与网关额外延迟开销。

---

## 方式二：使用行业标准 k6 压测

安装 k6 后执行：
```powershell
# 1. 基线（直连 Mock LLM）
k6 run -e MODE=baseline -e VUS=50 -e DURATION=20s benchmark/k6-gateway-load-test.js

# 2. 经网关（关闭语义缓存）
k6 run -e MODE=gateway_nocache -e VUS=50 -e DURATION=20s benchmark/k6-gateway-load-test.js

# 3. 经网关（开启语义缓存）
k6 run -e MODE=gateway_cache -e VUS=50 -e DURATION=20s benchmark/k6-gateway-load-test.js
```

---

## 动态故障注入测试（验证 Failover 容灾）

无需重启 `MockLlmApplication`，直接通过接口动态注入 30% 上游 429 故障率：
```powershell
curl.exe -X POST "http://localhost:8089/v1/mock/config?errorRate=0.3"
```
恢复正常（0% 故障率）：
```powershell
curl.exe -X POST "http://localhost:8089/v1/mock/config?errorRate=0.0"
```
