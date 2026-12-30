# Aegis LLM Gateway 逻辑缺陷与回归测试报告

> 本文保留早期审查结果。当前行为和验证结果见[修复记录](BUG_FIXES.md)。

审查基线为 `main@2251e7e` 加本地工作区。前端按当前文件读取，保留了已有改动。仅增加本报告，未改功能源码。测试环境为 Windows、JDK 23.0.2、Maven 3.9.4、Node 26.13.0。

**优先处理 S3 和 C3。** 两者都能让不完整的回答被当作完整结果复用。S3 是上游未发送结束标志就关闭流，C3 是上游明确标记因长度上限停止。修复其中一个不会自动解决另一个。

| 优先级 | 编号 | 实测现象 | 主要影响 |
|---|---|---|---|
| 高 | S3 | 上游只发 abc 就正常关闭，客户端零帧，回填回调收到 abc | 同一请求在客户端、日志和缓存呈现不同结果 |
| 高 | C3 | 长度截断的回答在放宽限制后命中，结束原因变成 stop | 截断被掩盖 |
| 高 | C1 | 改成法语指令仍返回英文 Hello | 系统指令失效 |
| 高 | C2 | 2-3 命中 2+3 的结果 5 | 确定性错答 |
| 高 | S2 | 只发角色帧就超时，未切换备用通道 | 首字前容灾与 README 描述不符 |
| 中 | S1 | 内容和 stop 同帧时，过滤后 stop 消失 | 客户端无法获知结束原因 |
| 中 | F1 | 正常结束和流中错误均返回 200、abc、无错误码 | Playground 不能从聊天结果判断中断 |
| 中 | R1 | 内存模式校准 TPM 后丢失应恢复的 RPM | 请求被误限流 |
| 中 | P1 | DTO 序列化多出 streamEnabled | 严格校验字段的上游存在兼容风险 |

优先级依据是错误结果能否被复用、对核心演示的影响以及触发条件。缓存用例需要全局及路由开启缓存，未设置禁缓存请求头。S1 和 S3 的输出缓冲现象需要启用流式输出脱敏。R1 仅验证内存实现。本文不推断线上发生频率。

## 1. 先判断回答是否完整

### S3 · 无结束帧的正常 EOF 被记为成功

**复现**　模拟上游发送一帧 `delta.content="abc"` 后直接发出 Reactor 的 `onComplete`，没有 `finish_reason` 或 `[DONE]`，也没有抛异常。将编排器接到默认 24 字符窗口的脱敏器，并记录完成回调。

**实测**　日志为 `Stream succeeded`，输出 `visible=[] writes=[abc]`。这里的 writes 是回调实参。测试没有启动 HTTP 服务，真实控制器在缓存允许时才将回调文本写入缓存。

**定位**　`ResilientLlmOrchestrator.java:218–233` 在流完成时直接回调并构造 200 事件。`StreamingPiiRedactor.java:52–67,120–122` 只处理收到的帧，短文本尚在缓冲区时遇到 EOF 没有收尾动作。`ChatCompletionController.java:116–134` 先注册回填，再包裹脱敏器。

**修复与验收**　按供应商约定判断业务完成。缺少必要终止标志时禁止回填，记录异常，并让客户端收到可识别的中断信号。对允许无 DONE 但有有效结束原因的协议单独测试。正常短回复应完整输出一次。

### C3 · 截断回答被回放为正常完成

**复现**　设置 `max_tokens=1`，模拟正文 abc、`finish_reason=length` 和 DONE。按控制器的回调方式写缓存，再改为 100 并请求非流式回答。预期重新生成，实际命中并得到 `stop`。

**定位**　`ResilientLlmOrchestrator.java:218–226,294–324` 仅累计正文和用量。`SemanticCacheService.java:75–88,112–118,130,173` 没有保存原始结束原因，回放固定写 stop。非流式回填入口也应一起检查，当前用例只覆盖流式写入。

**修复与验收**　仅把明确完整的普通文本回答写入此类缓存，限制不同的请求应检查回答能否满足新限制。增加同样长度上限但正常 stop 的对照，防止误禁所有短回答。

## 2. 缓存是否回答了同一个问题

### C1 · 系统指令没有参与匹配

**复现**　同一模型、温度 0.1、用户消息 `Greet me`。先以 `Reply in English` 缓存 Hello，再换成 `Reply in French`。两次都符合缓存规则。预期第二次 MISS，实际相似度 1.0000，返回 Hello。原请求重查的对照 C0 通过。

**定位**　`SemanticCacheService.java:41–60,63–88,191–198` 允许 system + user，但只提取最后一条 user 内容，先按模型过滤再比较向量。

**修复与验收**　系统指令及影响输出的约束先精确匹配，再比较用户问题。验证同指令可命中、不同指令必须分开。

### C2 · 数学运算符被归一化删除

**复现**　清空缓存，固定系统指令 Calculate。写入 `2+3 → 5`，查询 `2-3`。预期 MISS，实际返回 5，相似度 1.0000。用例直接调用项目的本地向量实现。

**定位**　`LocalHashEmbeddingService.java:25–33` 删除标点和符号，两个问题都变成 `23`。调高相似度阈值无法区分相同的向量。

**修复与验收**　对算式、代码等符号敏感输入采用保留运算符的精确匹配，或禁用近似缓存。补测小数点、正负号及同题重复查询。

## 3. 流式传输与前端

### S2 · 角色帧过早关闭故障转移

**复现**　主通道仅发 `role=assistant` 后超时，备用通道可返回 backup。实测记录 `MID_STREAM_ERROR` 且没有 backup。去掉角色帧后，同样的超时成功切换，S0 通过。

**定位**　README 第 184 行以首字为边界。`ResilientLlmOrchestrator.java:210–216,237–254` 在检查数据前就把任意事件记作首字，并开始计算 TTFT。若团队选择首帧作为承诺边界，需同步调整文档和指标定义。

**修复与验收**　先暂存纯角色等元数据，确定有效输出后再提交。工具调用等有业务含义的增量也应关闭重试。验证切换后不会混入主通道的角色帧或响应 ID，已有正文后仍禁止重试。

### S1 · 正文与结束原因同帧时丢失结束原因

**复现**　发送正文 abc 和 stop 同帧，随后 DONE。预期 stop 出现一次，实际只剩 `{"choices":[{"index":0,"delta":{"content":"abc"}}]}` 和 DONE。

**定位**　`StreamingPiiRedactor.java:114–118,136–149` 刷新正文时移除了结束原因，该分支没有另发结束帧。无正文的结束帧走另一分支。

**修复与验收**　刷新后单独发出保留原始结束原因的尾帧，避免重复正文或用量。覆盖 stop、length、空字符串与独立尾帧。

### F1 · 前端丢弃流中错误

**复现**　Node 中用模拟 fetch 调用真实 `chat()`，两组 HTTP 200 都先发 abc，分别接 DONE 和 `event: error`。两组输出均为 `200 abc undefined`。第二组预期保留部分正文并报告 `MID_STREAM_ERROR`。

**定位**　后端 `ResilientLlmOrchestrator.java:251–254` 产生错误事件。`gateway-dashboard/src/lib/api.ts:91–119` 只提取 content，忽略 error。`Playground.tsx:66,148–162` 使用返回结果。独立审计事件仍可能显示失败，本测试没有渲染浏览器页面。

**修复与验收**　区分 HTTP 状态和流的最终状态。解析错误载荷，显示中断提示，同时保留已收到的文本。正常 DONE 对照应继续通过。

## 4. 限流与请求协议

### R1 · 校准 TPM 时丢失 RPM 的补充时间

**复现**　两个独立内存桶均为 60 RPM，各用完 60 次。等待 1.2 秒，只有实验组执行预扣 10、实际 5 的校准。预期两组都能再请求一次。实测对照 R0 为 OK，实验组为 RPM_LIMIT_EXCEEDED。

**定位**　`DualRateLimiter.java:179–191` 的 reconcile 只补 TPM，却推进了共用的 lastRefillMs。下一次申请 RPM 时看不到刚过去的 1.2 秒。

**修复与验收**　校准前统一补充两个桶，或分别记录时间。建议注入可控时钟做长期回归，当前实测依赖真实时间，调试暂停超过一秒可能改变结果。未对 Redis Lua 路径作同样推断。

### P1 · 内部布尔方法进入上游 JSON

**复现**　调用真实适配器构造请求，用默认 Jackson 序列化。实测同时出现 `"stream":true` 和 `"streamEnabled":true`。只验证了多出的字段，未向真实供应商发送请求，也未确认任何厂商会拒绝它。

**定位**　`ChatCompletionRequest.java:51–53` 的 `isStreamEnabled()` 被识别为 JavaBean 属性。`OpenAiCompatibleAdapter.java:83,129–147` 使用该 DTO 构造请求体。

**修复与验收**　让辅助方法不参与序列化，或使用独立上游 DTO。流式和非流式均检查输出字段集合，并保留 stream_options。

## 5. 验证范围及复跑

选跑原有 DashboardObservabilityTest、ProtocolAndLatencyRouteTest、Week2GovernanceTest、Week3FeaturesTest 共 **30 通过，0 失败，0 跳过**。例如已有容灾测试覆盖首帧前失败和正文后失败，S2 补充角色帧已到、正文未到的状态。新增 Java 检查 3 个对照通过、8 个缺陷断言失败，Node 正常对照通过、错误断言失败。断言按修复后的期望编写，当前版本返回非零符合复现预期。

本次为定向代码审查和组件测试。未启动真实模型、数据库、Redis、Kafka 或浏览器，未做全量集成和压测。测试代码使用真实缓存、编排、过滤、内存限流和前端解析逻辑，模拟路由候选、上游事件与 fetch。原测试首次运行遇到 Mockito 动态加载等待，改用显式 Java agent 后通过。新增测试无需 Mockito。

### 一键提取与执行

在仓库根目录使用 PowerShell 7，保留本报告文件名。需本机已有 Maven 依赖、JDK 23 和支持直接加载 TypeScript 的 Node（实测 26）。先运行原有测试之一生成当前机器的类路径。若本地未缓存依赖，可在联网环境去掉 Maven 的 `-o`。脚本在临时目录生成 Java 文件，不写入 src。

```powershell
$ErrorActionPreference = 'Stop'
mvn -o -pl gateway-core -am test "-Dtest=DashboardObservabilityTest" "-Dsurefire.failIfNoSpecifiedTests=false"
if ($LASTEXITCODE) { throw "Maven failed" }
$doc = Get-Content docs/BUG_REVIEW.md -Raw -Encoding utf8
$java = [regex]::Match($doc, '(?s)```java\r?\n(.*?)\r?\n```').Groups[1].Value
$js = [regex]::Match($doc, '(?s)```javascript\r?\n(.*?)\r?\n```').Groups[1].Value
if (!$java -or !$js) { throw "Missing test code" }
$temp = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
$file = Join-Path $temp.FullName GatewayReview.java
Set-Content -LiteralPath $file -Value $java -Encoding utf8NoBOM
$report=Get-ChildItem gateway-core/target/surefire-reports/TEST-*DashboardObservabilityTest.xml | Select-Object -First 1
$cp=([xml](Get-Content $report.FullName -Raw -Encoding utf8)).testsuite.properties.property | Where-Object name -eq 'java.class.path' | Select-Object -ExpandProperty value
java "-Dfile.encoding=UTF-8" -cp "$cp" "$file"
$backend = $LASTEXITCODE
$js | node --input-type=module
$frontend = $LASTEXITCODE
"Java exit=$backend  Node exit=$frontend"
```

### Java 用例

```java
import com.aegis.gateway.common.dto.*;
import com.aegis.gateway.core.cache.*;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.guardrail.*;
import com.aegis.gateway.core.router.*;
import com.aegis.gateway.core.ratelimit.*;
import com.aegis.gateway.provider.adapter.*;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import java.util.*;
import java.util.concurrent.TimeoutException;
import reactor.core.publisher.Mono;

public class GatewayReview {
  static final ObjectMapper json = new ObjectMapper();
  static final GatewayProperties cfg = new GatewayProperties();
  static int failures;
  static void check(String id, Object expected, Object actual) {
    boolean ok = Objects.equals(expected, actual);
    if (!ok) failures++;
    System.out.println(id+" "+(ok?"PASS":"FAIL")+" expected="+expected+" actual="+actual);
  }
  static ChatCompletionRequest req(String system,String user) {
    return ChatCompletionRequest.builder().model("m").temperature(0.1).messages(List.of(
      ChatMessage.builder().role("system").content(system).build(),
      ChatMessage.builder().role("user").content(user).build())).build();
  }
  static ServerSentEvent<String> frame(String fields,String end) {
    return ServerSentEvent.<String>builder().data(
      "{\"choices\":[{\"index\":0,\"delta\":{"+fields+"},\"finish_reason\":"+end+"}]}").build();
  }
  static SemanticCacheService cache() {
    return new SemanticCacheService(cfg,new LocalHashEmbeddingService(),json);
  }
  static StreamingPiiRedactor filter() {
    return new StreamingPiiRedactor(new GuardrailService(),json);
  }
  public static void main(String[] args) throws Exception {
    var c=cache();
    var a=req("Reply in English","Greet me");
    var b=req("Reply in French","Greet me");
    if (!c.isEligible(a,true,false)||!c.isEligible(b,true,false)) throw new AssertionError();
    c.put(a,"Hello");
    check("C0","Hello",c.lookup(a).orElseThrow().replyContent());
    check("C1","MISS",c.lookup(b).map(SemanticCacheService.CacheHit::replyContent).orElse("MISS"));
    c.clear();
    c.put(req("Calculate","2+3"),"5");
    check("C2","MISS",c.lookup(req("Calculate","2-3")).map(SemanticCacheService.CacheHit::replyContent).orElse("MISS"));
    var done=ServerSentEvent.<String>builder().data("[DONE]").build();
    var shortText=frame("\"content\":\"abc\"","null");
    var last=frame("\"content\":\"abc\"","\"stop\"");
    var out=filter().apply(Flux.just(last,done)).collectList().block();
    System.out.println("frames="+out.stream().map(e->e.data()).toList());
    check("S1",1L,out.stream().filter(e->e.data().contains("\"stop\"")).count());

    var p=ProviderChannelConfig.builder().channelName("p").providerType("mock").build();
    var q=ProviderChannelConfig.builder().channelName("q").providerType("mock").build();
    var router=new DynamicRouter(cfg) {
      public List<ProviderChannelConfig> resolveCandidateChannels(String m){return List.of(p,q);}
    };
    var adapter=new LlmProviderAdapter() {
      Flux<ServerSentEvent<String>> primary,backup;
      public boolean supports(String type){return true;}
      public Mono<ChatCompletionResponse> chatCompletion(ProviderChannelConfig ch,ChatCompletionRequest r){
        throw new UnsupportedOperationException();
      }
      public Flux<ServerSentEvent<String>> chatCompletionStream(ProviderChannelConfig ch,ChatCompletionRequest r){
        return ch==p?primary:backup;
      }
    };
    var service=new ResilientLlmOrchestrator(router,new ProviderRegistry(List.of(adapter)),
        CircuitBreakerRegistry.ofDefaults(),json,null);
    a.setStream(true);
    var upstream=new OpenAiCompatibleAdapter(
        org.springframework.web.reactive.function.client.WebClient.builder())
        .buildUpstreamChatRequest(a,"real-model",true);
    var wire=json.readTree(json.writeValueAsBytes(upstream));
    System.out.println(wire);
    check("P1",false,wire.has("streamEnabled"));
    var role=frame("\"role\":\"assistant\"","null");
    adapter.backup=Flux.just(frame("\"content\":\"backup\"","\"stop\""),done);
    adapter.primary=Flux.just(role).concatWith(Flux.error(new TimeoutException()));
    var result=service.executeChatStream("role",a,n->{}).collectList().block();
    check("S2",true,result.stream().anyMatch(e->e.data().contains("backup")));
    adapter.primary=Flux.error(new TimeoutException());
    check("S0",true,service.executeChatStream("empty",a,n->{}).collectList().block()
        .stream().anyMatch(e->e.data().contains("backup")));
    adapter.primary=Flux.just(shortText);
    var writes=new ArrayList<String>();
    var visible=filter().apply(service.executeChatStream("eof",1L,a,n->{},writes::add))
        .collectList().block();
    System.out.println("EOF visible="+visible+" writes="+writes);
    check("S3",0,writes.size());
    a.setMaxTokens(1);
    var truncated=frame("\"content\":\"abc\"","\"length\"");
    adapter.primary=Flux.just(truncated,done);
    c.clear();
    service.executeChatStream("length",1L,a,n->{},s->c.put(a,s)).blockLast();
    a.setMaxTokens(100); a.setStream(false);
    var hit=c.lookup(a);
    check("C3","MISS",hit.map(h->c.buildNonStreamResponse("m",h.replyContent())
        .getChoices().get(0).getFinishReason()).orElse("MISS"));

    cfg.getRateLimit().setMode("memory");
    var limiter=new DualRateLimiter(cfg,new StaticListableBeanFactory()
        .getBeanProvider(ReactiveStringRedisTemplate.class));
    var t=new GatewayProperties.TenantConfig();
    t.setTenantId(1L); t.setRpmLimit(60); t.setTpmLimit(100000);
    for(int i=0;i<60;i++)
      if (!limiter.tryAcquire(t,10).block().allowed()) throw new AssertionError();
    var control=new GatewayProperties.TenantConfig();
    control.setTenantId(2L); control.setRpmLimit(60); control.setTpmLimit(100000);
    for(int i=0;i<60;i++)
      if (!limiter.tryAcquire(control,10).block().allowed()) throw new AssertionError();
    Thread.sleep(1200);
    limiter.reconcileTpm(t,10,5).block();
    var next=limiter.tryAcquire(t,10).block();
    check("R0","OK",limiter.tryAcquire(control,10).block().reason());
    check("R1","OK",next.reason());
    if(failures>0) throw new AssertionError(failures+" regression checks failed");
  }
}
```

### Node 用例 F1

```javascript
import {chat} from './gateway-dashboard/src/lib/api.ts'
import assert from 'node:assert/strict'
const data='data: {"choices":[{"delta":{"content":"abc"}}]}\n\n'
const error='event: error\ndata: {"error":{"code":"MID_STREAM_ERROR","message":"Upstream interrupted mid-stream"}}\n\n'
for(const tail of ['data: [DONE]\n\n',error]){
  globalThis.fetch=async()=>new Response(data+tail,{headers:{'Content-Type':'text/event-stream'}})
  const r=await chat({model:'m',apiKey:'mock',prompt:'test',stream:true})
  console.log(r.status,r.content,r.error)
  assert.equal(r.error,tail===error?'MID_STREAM_ERROR':undefined)
}
```
