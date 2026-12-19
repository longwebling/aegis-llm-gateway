# GitHub README 原生高清演示视频录制与嵌入指南

GitHub Markdown 出于安全策略会过滤 `<video>` 与 `<iframe>` 标签，但原生支持通过 **GitHub User Attachments** 渲染带进度条、可全屏的高清 MP4 播放器。

---

## 一、 45 秒黄金录屏分镜脚本（建议 1920×1080 / 60fps，暗黑全屏）

启动三端服务（`gateway-mock-llm`、`gateway-core`、`gateway-dashboard`）后，使用 **OBS Studio** 或 Windows 自带 **`Win + G`** 录制浏览器窗口（隐藏书签栏效果更佳）：

1. **`00:00 ~ 00:12` — 赛博指挥大屏（`/war-room`）视觉抓手**
   - 点击右上角 **`DEMO TRAFFIC`**，接着点击 **`BURST 429`**；
   - 展示彩色请求光点实时穿过 `Auth → ACL → Guard → Cache → Limit → Router → Upstream`，以及下方审计流与 RPS 脉冲跳动。
2. **`00:12 ~ 00:25` — Playground 流式安全护栏与缓存回放（`/playground`）**
   - 按 `Esc` 切回控制台，进入 **Playground**；
   - 点击预设 **「手机号 / 密钥脱敏」** 发送请求，展示流式输出自动打码为 `138****5678` 与右侧 7 阶治理绿标；
   - 点击预设 **「相似问法测缓存」** 连续发送两次，展示第二次状态瞬间变为 **`Cache HIT`** 毫秒级回放。
3. **`00:25 ~ 00:35` — 通道熔断与路由拓扑（`/channels`）**
   - 切到 **通道与路由** 页面，展示 DeepSeek（Flash / V4-Pro）/ Mock 通道的 Resilience4j 熔断状态与 `COST / WEIGHT` 主备 Failover 拓扑。
4. **`00:35 ~ 00:45` — 总览时序大盘与审计抽屉（`/` & `/audit`）**
   - 切回 **总览** 扫一眼 P50/P95 分位曲线与拦截环形图，再点开 **调用审计** 任意一行弹出完整 JSON 审计抽屉收尾。

> **体积建议**：控制在 **10 MB 以内**（GitHub 免费账号单文件附件上限为 10 MB；若超出可用 HandBrake 或 `ffmpeg -crf 26` 压缩）。

---

## 二、 3 步嵌入 GitHub 原生视频播放器

1. 打开你的仓库页面：`https://github.com/longwebling/aegis-llm-gateway/issues/new`（无需真正提交创建 Issue，仅借用上传框）；
2. 将录好的 `aegis-demo.mp4` 直接拖入正文输入框，等待几秒上传完成后，编辑框会自动生成一串类似下面的链接：
   ```text
   https://github.com/user-attachments/assets/xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx
   ```
3. 复制这行 URL（关闭 Issue 页面无需保存），打开项目根目录 `README.md`，找到首屏 `<!-- [GITHUB_NATIVE_VIDEO_SLOT] ... -->` 注释位置，**将该 URL 独占一行粘贴在那里**（上下各留一个空行），提交推送后 GitHub 主页即可直接播放高清视频！
