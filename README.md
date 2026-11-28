# 潮汐 · TideChat

潮汐是一个第三方 Android 客户端，接 DeepSeek 开放平台 API 使用。名字、图标、包名都是独立的，与深度求索（DeepSeek）无隶属关系；应用内不含任何 API Key，需要填你自己的。

## 为什么做它

官方 App 很克制。潮汐把这些"官方没有"的能力补上——全部在本地实现，不依赖 WebView，也不引入第三方库：

| 能力 | 说明 |
| --- | --- |
| **LaTeX 数学公式** | 行内 `$...$`、独立 `$$...$$`、矩阵 / 积分 / 分段函数，自写排版引擎直接绘制 |
| **代码与终端块** | 语法高亮、行号、diff 染色、折叠、一键复制 / 保存为文件 |
| **流程图 / 思维导图** | 模型输出 JSON 或 Mermaid 子集，客户端本地绘制，可存图；巨型导图用单列 tidy-tree 保证连线不交叉 |
| **函数图像 / 散点图** | 表达式编译求值、刻度美化、渐近线处理、图例自动避让（不挡曲线） |
| **一键生成文档** | docx / xlsx / pptx / pdf / md / csv / txt 直接写入「下载/DeepSeek」，可打开、分享 |
| **拍照与图片理解** | 系统相机 / 相册 → EXIF 转正 → 缩放压缩 → 随消息发送 |
| **用量与花费** | 每轮 token 三档（缓存命中 / 未命中 / 输出）、缓存命中率、按官方峰谷价的费用估算、账户余额 |
| **思考与搜索分段** | 按服务端事件真实顺序渲染：思考段 → 搜索步骤 → 思考段 → 正文，而不是把搜索挤在最上面 |
| **导入官方导出** | 直接读 DeepSeek 官方导出的 `deepseek_data-*.zip`（`chat_sessions/*.json`），保留思考与搜索片段 |
| **回收站** | 删除的会话保留 30 天，可恢复、可彻底删除，到期自动清理 |
| **模型与协议** | 一键切换模型、自定义模型 ID、支持 Anthropic Messages 与 OpenAI 兼容两种协议 |
| **平板双栏** | 横屏 / 平板上左侧常驻会话栏、右侧宽回答区 |
| **其他** | 右滑抽屉、深浅色、字体调节、朗读、Markdown 导出 |

---

## 截图

平板 / 横屏：左侧常驻会话栏，右侧是更宽的回答区。

![平板双栏](screenshots/tablet-pane.png)

| 本轮用量：三档 token、缓存命中率、估算费用 | 代码块与用量胶囊 |
| --- | --- |
| ![用量](screenshots/tablet-usage.png) | ![代码](screenshots/demo-code.png) |

> 截图里的对话均为演示内容，不含真实账号数据。

---

## 功能

### 对话

- 流式输出（SSE），边生成边显示，可随时停止。
- **深度思考**：展示可折叠的推理摘要和用时；可设置是否显示思考过程。
- **智能搜索**：使用 DeepSeek 服务端联网工具，展示搜索/阅读步骤、网页来源卡片和正文引用角标。
- **引用跳转**：回答中的 `[1]` 等角标可点击打开来源网页。
- **Markdown**：标题、粗体、斜体、列表、引用、分割线、链接、表格、行内代码。
- **代码块**：按语言语法高亮，语言标签；终端命令（`bash/sh/shell/zsh/powershell/cmd` 等）使用深色终端样式并显示“终端”标签；支持一键复制、保存为文件、长代码折叠、换行/不换行切换、行号；`diff` 片段用绿/红行底色标记增删。
- **自动标题**：首轮回答后生成简短会话标题，可关闭。
- **重新生成 / 复制 / 朗读 / 分享 / 点赞 / 删除**。
- 长按自己的消息可复制、填入输入框或删除。
- 会话按“今天 / 昨天 / 7 天内 / 更早”分组；支持搜索、重命名、删除。

### 数学公式

- 完整渲染 LaTeX：`$...$` 行内、`$$...$$` 独立公式、`\(...\)` / `\[...\]`、以及 ```` ```latex ```` 代码块。
- 支持分数、根号（含 `\sqrt[3]{}`）、上下标、求和/积分/极限、希腊字母、`\left( \right)` 自动括号、矩阵（pmatrix/bmatrix/vmatrix）、`cases` 分段函数、`\text{}`、`\boxed{}`、`\frac` 嵌套、运算符与关系符、`\quad`/`\qquad` 间距等常用子集。
- 独立公式自动居中，超宽时等比缩小；行内公式跟随字号与行高，不破坏排版。
- 同一段落内公式与文字、粗体、链接可混排；无法解析时回退为源码显示。

### 图形

模型按要求输出结构化描述，客户端**本地绘制**（不上传、不依赖网络图片）：

- **流程图**（```` ```flowchart ````）：矩形/圆角/胶囊/菱形/圆形节点、实线/虚线/带标签连线、自环、TD/LR 方向、自动分层与避让，也兼容 Mermaid 子集（`id[文字]`、`{判断}`、`-->`、`-.->`、`|标签|`）。
- **思维导图**（```` ```mindmap ````）：水平放射树、6 色分支配色、贝塞尔连线、自动分栏，也支持缩进文本兜底。
- **函数图像**（```` ```plot ````）：坐标系、网格、刻度（1/2/5 步长美化）、多曲线、图例、轴标签；表达式支持 `+ - * / ^`、括号、`x`、`pi`、`e` 与 `sin cos tan asin acos atan sinh cosh tanh sqrt abs ln log exp floor ceil round sign` 等；自动处理渐近线与断点。
- **散点图**（```` ```scatter ````）：多组数据、点/连线、图例、自动范围。
- 每张图右上角提供「复制源码」和「存图（PNG 导出到下载目录）」。

### 文档生成

模型输出文档结构，客户端**在本地生成真实文件**并保存到 `下载/DeepSeek/`，不上传任何内容：

- **Word（.docx）**：标题/副标题/作者、标题层级、正文、项目符号、编号、表格（表头底色、边框）、代码段、引用、分页。
- **Excel（.xlsx）**：多工作表、表头加粗与底色、列宽自适应、冻结首行、数字识别、自动换行、文本说明页。
- **PowerPoint（.pptx）**：16:9 幻灯片、标题页（标题/副标题/作者）、内容页自动分页、标题+要点版式。
- **PDF**：A4 版式、标题/正文/列表/表格/代码、页码、自动分页（页面为高清位图，中文依赖系统字体）。
- **Markdown / TXT / CSV**：直接输出文本文件。
- 卡片上可「生成并保存」，随后「打开」（调用系统查看器）或「分享」（系统分享面板）。
- 若模型只给了文档 JSON 而没指定格式，卡片会提供 Word / Excel / PPT / PDF 四个按钮任选。

### 图片

- **拍照**：调用系统相机（`ACTION_IMAGE_CAPTURE` + 应用内 FileProvider），无需申请相机权限。
- **相册**：通过系统文件选择器（SAF）选择图片，无需存储权限。
- 图片会自动转正（读取 EXIF）、等比缩放到长边 ≤1568px、压缩为 JPEG（≤2MB），再随消息发送给模型。
- 图片在输入区显示缩略图，在对话中显示圆角卡片，点击可全屏查看。
- 图片理解由 **DeepSeek V4.1 Flash** 完成；若当前模型是 V4 Pro，发送时会自动切换并提示。
- 历史消息中的图片会按需重发（最多最近 3 张），控制 token 消耗。

### 输入

- 多行输入框随内容自动增高。
- 附件：支持 `txt / md / 代码 / csv / json / xml / yaml` 等 UTF-8 文本文件，读取后随消息一起提交（单文件最大约 20 万字符）。
- 图片：拍照或从相册选择，随消息一起发送（见上文“图片”）。
- **模型切换**：输入卡片右上角有模型胶囊（`V4.1 Flash` / `V4 Pro`），点开即弹底部选择框，不用进设置；切换对当前会话立即生效。选择框里还有「其他模型（自定义 ID）」，可以填任意兼容 Anthropic 协议的供应商模型名。
- 朗读：调用系统 TTS，可在设置中查看音色说明。
- 语音输入：使用**输入法自带的麦克风键**（键盘右下角），识别结果直接进入输入框，走国内语音服务，不需要代理。应用内不再内置语音按钮——Google 系识别服务在国内不可用，容易误导。
- 点击输入框以外的区域会自动收起键盘。会话底部只有复制、重新生成、朗读、分享、更多五个操作（点赞/点踩已移除：本应用没有把反馈回传给模型供应商的通道）。
- 粘贴网页链接后，开启“智能搜索”发送，模型会自行阅读网页。

### 用量与费用

- 每条回答底部有一个**「用量」按钮**（圆角胶囊 + 描边 + 箭头，明确可点）：`用量 ↑973 ↓50 · 缓存 76% ⌄`，点击展开「本轮用量」。
- 输入框上方还有一个**「本次」会话统计胶囊**（与模型胶囊同一行、同一高度，右对齐的是模型）：`本次 ¥0.012 · 12.3k tokens ›`，点开是「本次会话总用量」：消息条数、三档 tokens 合计、总 tokens、缓存命中率、预估总花费、余额。
- 金额默认 3 位小数（`¥0.012`），点弹层里的「展开」才显示 4 位小数与每档单价/计算式；再点「收起」恢复。
- 本轮用量包含：模型、时间、高峰/空闲档、`输入·缓存命中` / `输入·未命中` / `输出` 三档 tokens 与单价、总 tokens、缓存命中率、估算费用。
- 估算按官方峰谷价计算（工作日 9:00–12:00、14:00–18:00 为高峰，其余为空闲，空闲价为高峰一半）：Flash 高峰 命中 ¥0.04 / 未命中 ¥2 / 输出 ¥8（元每百万 tokens）；Pro 高峰 命中 ¥0.18 / 未命中 ¥9 / 输出 ¥27。价格写死在 `Pricing.java`，官方调价时改常量即可。
- **账户余额**：从官方 `GET /user/balance` 读取，显示在会话列表底部和用量弹层里，一分钟内缓存；自定义（中转）API 地址不查询余额。
- 每轮 tokens 与缓存字段都会随会话一起持久化，重开应用仍可查看。
- 为提高长对话的缓存命中率，system prompt 里不再包含随时间变化的内容（日期放在末尾），保证多轮对话的前缀尽量稳定。

### 设置

- 账户：API Key（加密保存）、API 地址、**API 格式**（Anthropic Messages / OpenAI 兼容）、模型（DeepSeek V4.1 Flash / DeepSeek V4 Pro）、连接测试。
  - `Anthropic Messages`：默认，走 `POST /anthropic/v1/messages`，支持服务端联网搜索、自动标题、内容安全等级。
  - `OpenAI 兼容`：走 `POST /v1/chat/completions`，适配 OpenAI 协议的服务；思考流走 `reasoning_content`，用量读 `prompt_tokens`/`completion_tokens`（含 `prompt_cache_hit_tokens` 等缓存字段）；不支持服务端搜索与自动标题（这两项在 OpenAI 格式下自动跳过）。
- 对话：深度思考、智能搜索、显示思考过程、自动生成标题、内容安全。
- 应用：语言说明、外观（跟随系统 / 浅色 / 深色）、字体大小、个性化系统提示词。
- 语音：朗读音色说明。
- 数据：导入对话（DeepSeek 导出的 JSON / Markdown）、回收站（30 天保留、可恢复/彻底删除/清空）、导出全部会话为 Markdown、清空全部会话。
- 关于：版本、使用说明、隐私说明、开放平台服务协议。

### 界面

- 纯 Java 自绘 UI，无 XML 布局、无 AndroidX、无第三方依赖。
- 接近官方 App 的首页、底部输入卡片、思考/搜索折叠面板、会话抽屉和分组设置页。
- **右滑打开会话列表**：在对话区任意位置右滑即可拉出抽屉，**抽屉跟手移动、按拖动距离决定展开或收起**（松手时按位置与速度结算，不是播个动画），抽屉内左滑可拖回；落在可横向滚动的代码块上时让给代码块。
- 平板 / 横屏时正文列宽限制在 780dp 并居中，避免单行过长；手机竖屏占满宽度。
- 适配 Android 15+ 的 edge-to-edge 与系统栏 Insets，支持刘海屏、手势导航。
- 深色模式、字体大小、竖屏锁定。
- 会话列表、输入草稿和当前会话在主题/字体切换后保留。

---

## 环境要求

- Android 8.0（API 26）及以上；已在 Android 17 真机测试。
- 一个 DeepSeek 开放平台 API Key（`sk-` 开头）。
- 可访问 `https://api.deepseek.com` 的网络。

> API Key 会产生费用。DeepSeek 按 token 计费，智能搜索还可能产生工具调用费用，请留意开放平台账单。

---

## 安装

直接安装已构建的 APK：

```bash
adb install -r out/TideChat.apk
```

或把 `out/TideChat.apk` 传到手机点击安装（需要允许“安装未知来源应用”）。

安装包信息：

- 包名：`com.deepseek.api`
- 版本：`1.6.0 (8)`
- 最低系统：Android 8.0
- 目标 SDK：35
- 权限：仅 `INTERNET`、`ACCESS_NETWORK_STATE`（拍照走系统相机、选图走 SAF、保存走 MediaStore，都不需要额外权限）
- 签名：本地 debug keystore（见 `keystore/debug.keystore`，口令 `android`）

SHA-256：

```text
3337C713A081888B19FA3D70301C6703A4639CCFAAF90909656F769C07553FB6
```

---

## 首次使用

1. 打开应用，点击首页的“尚未配置 API Key · 点此设置”，或进入 **设置 → 账户 → API Key**。
2. 粘贴你的 Key，保存。
3. 点击 **连接测试**，确认能读取到模型列表。
4. 返回首页，输入问题即可。

建议在设置中确认：

- **模型**：日常使用 `DeepSeek V4.1 Flash`；复杂推理切换到 `DeepSeek V4 Pro`。
- **深度思考**：默认开启；关闭后响应更快。
- **智能搜索**：需要联网信息时开启。
- **外观**：跟随系统，或固定浅色/深色。

---

## 从源码构建

项目不使用 Gradle，直接用 Android SDK 构建工具完成 `aapt2 → javac → d8 → zipalign → apksigner`。

### 依赖

- Windows PowerShell 5.1+
- JDK 17
- Android SDK：
  - `build-tools/35.0.0`
  - `platforms/android-35/android.jar`

### 指定 SDK / JDK

脚本会按这个顺序找工具链，找不到再改 `build.ps1` 顶部：

1. 环境变量：`ANDROID_SDK_ROOT`（或 `ANDROID_HOME`）、`JAVA_HOME`
2. 默认路径：`%LOCALAPPDATA%\Android\Sdk`、`D:\visual studio\Share\Android\android-sdk`（作者的机器）

```powershell
$env:ANDROID_SDK_ROOT = 'C:\Users\you\AppData\Local\Android\Sdk'
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
```

`build-tools` 默认用 `35.0.0`，可用 `ANDROID_BUILD_TOOLS` 覆盖，否则自动取最新版本。

### 构建

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

产物：

```text
out/TideChat.apk
```

构建并安装到已连接设备：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Install
```

增量构建（不清空 `build/`）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -SkipClean -Install
```

### 生成正式签名

当前使用本地 debug keystore，便于侧载。正式分发时请替换 `keystore/debug.keystore`，或修改 `build.ps1` 中的 `$Keystore` 与签名参数，并妥善保管私钥。

---

## 技术实现

### API

客户端使用 DeepSeek 的 **Anthropic 兼容 Messages API**：

```text
POST https://api.deepseek.com/anthropic/v1/messages
x-api-key: <你的 Key>
accept: text/event-stream
content-type: application/json
```

请求核心字段：

```json
{
  "model": "deepseek-flash",
  "max_tokens": 65536,
  "stream": true,
  "thinking": { "type": "enabled" },
  "system": "...",
  "messages": [ ... ],
  "tools": [
    { "type": "deepseek_web_search", "name": "deepseek_web_search" },
    { "type": "deepseek_read_url", "name": "deepseek_read_url" }
  ],
  "title": { "enabled": true },
  "safety_check": { "level": "high" }
}
```

- 模型：`deepseek-flash`（V4.1 Flash）、`deepseek-v4-pro`。
- 支持 `content_block_delta` 的 `thinking_delta` / `text_delta` / `citations_delta` / `input_json_delta`。
- 支持服务端工具事件 `server_tool_use`、`web_search_tool_result`、`web_fetch_tool_result`。
- 自动标题通过 `message_delta.title` 获取。
- 默认最多携带最近 42 条消息，避免上下文无限增长。
- 图片消息使用 Anthropic 的图片内容块（仅 `deepseek-flash` 支持视觉输入）：

```json
{
  "role": "user",
  "content": [
    { "type": "image",
      "source": { "type": "base64", "media_type": "image/jpeg", "data": "<base64>" } },
    { "type": "text", "text": "这张图里有什么？" }
  ]
}
```

- 系统提示词中约定了结构化输出格式（LaTeX 公式、代码围栏、`flowchart/mindmap/plot/scatter` 围栏、`docx/xlsx/pptx/pdf` 围栏），客户端据此本地渲染或生成文件。

### 本地数据

- 会话：`files/conversations.json`（应用私有目录，JSON，原子写入）。
- 偏好：`SharedPreferences("deepseek_api")`。
- API Key：`SharedPreferences("deepseek_secure")`，使用 Android Keystore 的 **AES-256-GCM** 加密后保存；Keystore 不可用时才退化为带标记的明文，并在隐私说明中告知。
- 无网络同步、无账号体系、无统计/广告 SDK。

### 代码结构

```text
AndroidManifest.xml
build.ps1
res/                         资源、主题、颜色、图标
java/com/deepseek/api/
  MainActivity.java          首页、会话、流式渲染、附件、拍照/相册、右滑抽屉、模型弹层、余额刷新
  SettingsActivity.java      分组设置页
  ChatEngine.java            请求构造、SSE 折叠、标题、引用、图片内容块、token/缓存用量
  ApiClient.java             HTTP/SSE、错误解析、连接测试
  Account.java               官方账户余额查询（GET /user/balance，一分钟缓存）
  Pricing.java               峰谷价表与费用估算、金额格式化
  UsageSheet.java            「本轮用量」底部弹层（tokens 组成、缓存命中率、估算费用、余额）
  MarkdownView.java          Markdown 渲染 + 公式/代码/图形/文档块分发
  MathFormula.java           LaTeX → 排版盒模型（解析 + 绘制）
  LatexSpan.java             行内公式 ReplacementSpan
  MathView.java              独立公式视图
  DiagramView.java           流程图 / 思维导图（JSON + Mermaid 子集）
  ExprEvaluator.java         数学表达式编译求值（递归下降）
  PlotView.java              函数图像 / 散点图
  CodeBlockView.java         代码与终端块（语法高亮、复制/保存/折叠/行号）
  DocWriter.java             docx / xlsx / pptx / pdf / md / txt / csv 生成器
  ImagePicker.java           拍照、相册导入、EXIF 转正、缩放压缩、Base64
  LocalFilesProvider.java    应用内 FileProvider（相机写缓存、分享/打开文件）
  FileShare.java             保存到下载目录、打开、分享
  AssistantMessageView.java  思考/搜索面板、正文、引用、操作栏
  ComposerView.java          输入卡片、深度思考/搜索开关、发送/停止
  DrawerPanel.java           会话抽屉、搜索、分组
  Sheets.java                底部操作表、输入框、确认框
  Store.java                  本地会话存储（单例）
  Prefs.java / SecurePrefs.java
  Ui.java / IconView.java / IconButton.java / Palette.java
  ...
```

### 关键设计

- 每个助手消息独立渲染；流式更新按约 70ms 节流，避免频繁重排。
- 思考与搜索面板在流式期间自动展开，结束后自动折叠；用户手动展开后不再自动折叠。
- 搜索面板最多内联展示 3 个来源，其余通过“展开全部”查看。
- 主题/字体切换使用 `recreate()`，并通过 `onSaveInstanceState` 恢复当前会话与草稿。
- 会话存储改为进程内单例，避免设置页清空数据后首页仍读取旧缓存。
- 图形与公式全部本地绘制（Canvas/Path，无 WebView、无第三方渲染库）；文档生成器内置最小 ZIP/XLSX/PPTX 写入器与 PDF 生成器（页面渲染为 JPEG 后封装进 PDF 1.4）。
- 同一条回答里若模型既给了 ```` ```latex ```` 源码块又给了同样的 `$$...$$`，会自动去重，只显示一次。
- 图片导入在后台线程完成（解码 → 旋正 → 缩放 → 压缩），不阻塞 UI。

### 调试

```powershell
# 构建可调试版本（允许 adb run-as 读取私有数据）
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Install -SkipClean -DebugBuild

# 读取应用内日志与崩溃栈
adb shell run-as com.deepseek.api cat files/debug.log
adb shell run-as com.deepseek.api cat files/crash.txt
```

正式分发的 APK 不包含 `debuggable`，`run-as` 不可用。

---

## 已知限制

- 文本附件仅支持 UTF-8 文本类文件；图片支持 jpg/png/webp；PDF/Word 等二进制文件不能作为附件上传（但可以**生成**）。
- 文档目前只支持“生成新文件”，不支持打开已有 docx/xlsx 再编辑回写。
- 图片理解只在 `deepseek-flash` 上可靠；`deepseek-v4-pro` 会把图片当作没看到，客户端会自动切到 Flash。
- 公式渲染是自写子集：`\begin{array}`、`\newcommand`、部分高级排版未实现，遇到不支持的命令会按源码显示。
- 流程图/思维导图/图像只支持约定的 JSON 结构与 Mermaid 子集；模型输出其他图种（类图、时序图、甘特图）会退化为代码块。
- 文档规格上限：sections ≤ 60、表格 ≤ 60 行 × 8 列、内容 ≤ 200KB；PDF 每页为位图（文字不可选中/搜索，中文依赖系统字体）；PPT 表格降级为文本行。
- 语音输入依赖输入法自带的麦克风（应用内不再提供语音按钮）；朗读依赖系统 TTS 中文语音包。
- 费用与余额均为估算/展示用途：单价写死在 `Pricing.java`，官方调价需要手动更新；余额只对官方 `api.deepseek.com` 生效，中转地址不显示。
- 不支持跨设备同步、账号登录、对话分享链接。
- 流式生成过程被系统杀掉后，未完成内容只保留已写入的部分。
- 服务端工具（智能搜索/网页阅读）是否可用取决于你的开放平台权限与账户状态。
- API 地址可自定义，但必须是兼容 Anthropic Messages 协议的服务；否则会提示“接口返回了无法识别的数据”。

---

## 常见问题

**401 / 403**

Key 无效、被禁用或没有对应模型权限。到开放平台检查 Key，重新在设置中保存。

**连接测试失败**

确认手机网络能访问 `api.deepseek.com`；如使用代理，确认代理支持 HTTPS 且未拦截 SSE。

**智能搜索没有来源**

确认发送时“智能搜索”已开启；部分账户或地区可能不返回服务端工具结果。

**朗读没有声音**

系统缺少中文 TTS 语音包。前往系统设置 → 无障碍 → 文字转语音，安装中文语音。

**如何彻底删除数据**

设置 → 数据 → 清空全部对话；或卸载应用。卸载会同时删除会话和加密的 API Key。

---

## 版本

- `2.0.0 (1)` — 2026-11-29
  - 改名并开源：项目更名为 **潮汐 / TideChat**，包名改为 `com.tidechat.app`，图标换成「圆日 + 双浪」的白色图标。
  - 新增：**平板双栏布局**。横屏或平板上左侧常驻会话栏、右侧是更宽的回答区（列宽上限放宽到 860dp），手机竖屏仍是覆盖式抽屉。
  - 新增：**导入官方导出 ZIP**。直接读 DeepSeek 导出的 `deepseek_data-*.zip`（`chat_sessions/*.json`），保留思考分段、搜索步骤与引用；可选最近 20 / 200 / 全部导入；`user.json` 里的身份信息一律不读、不存。
- `1.6.0 (8)` — 2026-11-29
  - 新增：思考与联网搜索**按实际顺序分段展示**。服务端工具调用本身是多段的（思考 → 搜索 → 思考 → 搜索 → 正文），现在按事件流顺序渲染成「已深度思考 → 已搜索 N 个网页 → 已深度思考 → …」的序列，搜索面板出现在决定调用它的那段思考之后，而不是统一挤在最上面。
  - 兼容：老会话没有分段数据时自动回退到原来的「单思考面板 + 单搜索面板」渲染，不丢消息。
- `1.5.0 (7)` — 2026-11-29
  - 新增：**导入对话**（设置 → 数据 → 导入对话）。支持 DeepSeek 导出的 JSON（任意包裹结构：`conversations/chats/data/history/items/sessions` 等键、单会话对象、消息数组）、Markdown（`**User**` / `**DeepSeek**`、`## 我` / `## DeepSeek` 及本 App 自己导出的格式）与纯文本（`You:` / `AI:` / `你：`）三种形态；自动识别标题、时间（秒/毫秒/ISO8601）、`content` 内容块数组、`reasoning_content` 思考；导入前显示「识别到 N 个对话、M 条消息」确认。
  - 新增：**回收站**。删除对话改为移入回收站并保留 30 天（设置 → 数据 → 回收站可查看剩余天数），支持**恢复**、**彻底删除**（二次确认警告）和**清空回收站**（二次确认警告）；到期后自动清理。
- `1.4.1 (6)` — 2026-11-29
  - 修复：思考面板到底后快速上滑时的「阻尼感」和「甩出去回弹」。原因是面板还在对一个已经没有剩余行程的聊天列表调用 `scrollBy`/`fling`，越界值被夹回、惯性冲过界再弹回。现在先算父级剩余行程：为 0 时完全不驱动（0 次 scrollBy、0 次 fling），有剩余时按剩余距离 clamp，抬手只用 `VelocityTracker` 的速度 fling 并在到边那一帧取消惯性。
- `1.4.0 (5)` — 2026-11-29
  - 新增：**OpenAI 兼容协议**（设置 → 账户 → API 格式 → `OpenAI 兼容`），用 `POST /v1/chat/completions` 流式调用；支持 `reasoning_content` 思考流、`prompt_tokens`/`completion_tokens` 与缓存字段、图片 `image_url` 内容块；DeepSeek 官方地址切过去可直接用。
  - 改进：思考面板在顶部/底部继续拖动时**由面板自己驱动聊天页滚动**（快速甩动也 1:1 位移并带惯性），不再依赖父级拦截导致"快滑不动"。
  - 改进：思维导图改为**单列 tidy-tree + gutter 路由连线**，连线只走列间空隙：实测 40 棵 6 层 200 节点树，线与节点相交 0、线与线相交 0、节点互压 0。
  - 改进：`build.ps1` 在连接多台设备时可用 `-Serial <序列号>` 指定安装目标（默认取 `$env:ADB_SERIAL`）。
- `1.3.0 (4)` — 2026-11-29
  - 改进：会话抽屉改为**跟手拖拽**（按拖动距离实时移动、松手按位置+速度结算展开/收起），修复斜向滑动时抽屉与列表同时滚动的冲突。
  - 改进：单轮用量入口改成明确的胶囊按钮；输入框上方新增「本次」会话统计（与模型胶囊同行等高），点开可看整段会话的总 tokens、缓存命中率、预估花费与余额，支持「展开」查看 4 位小数与单价明细。
  - 改进：重新生成图标重绘（原来的箭头方向和圆弧不匹配）；移除点赞/点踩（本应用不会把反馈回传供应商）。
  - 改进：思考面板划到顶/底后可直接继续滑动聊天内容；巨型思维导图（如红楼梦关系图）修复子树重叠与根节点越界。
  - 改进：点击输入框以外区域自动收起键盘。
  - 改进：模型选择里新增「其他模型（自定义 ID）」，可填其他兼容 Anthropic 协议的供应商模型。
  - 改进：system prompt 移除随时间变化的内容（日期移到最后），提升长对话的缓存命中率。
  - 改进：平板/横屏时正文列宽限制 780dp 并居中。
- `1.2.0 (3)` — 2026-11-29
  - 新增：输入卡片右上角模型胶囊 + 底部弹层，一键在 V4.1 Flash / V4 Pro 之间切换（不必进设置）。
  - 新增：每轮 token 用量（输入/输出/缓存命中/未命中）、缓存命中率、按官方峰谷价的费用估算。
  - 新增：账户余额（官方 `GET /user/balance`），显示在会话列表底部与用量弹层。
  - 新增：对话区任意位置**右滑**打开会话列表，抽屉内左滑关闭。
  - 修复：多曲线时图例固定右上遮挡曲线 → 自动选择最空的角，图例不透明；过宽时移到图下方横排。
  - 修复：思维导图/函数图像下方大片留白 → 按可用宽度计算视图高度。
  - 修复：思考过程生成结束后无法滚动；流式时手动上滑会被强制拉回底部 → 手动滚动后停止自动跟随，滑回底部恢复。
  - 变更：移除内置语音按钮（该系统接口在国内被 Google 服务接管，基本不可用），语音输入改用输入法麦克风。
  - 变更：PDF 中文粗体、PPT/Excel 文本里残留的 Markdown 记号（`**`、`- `）已清理。
- `1.1.0 (2)` — 2026-11-28
  - 新增：LaTeX 数学公式（行内/独立/矩阵/积分等）。
  - 新增：代码块重写（语法高亮、终端样式、复制、保存、折叠、行号、diff 染色）。
  - 新增：流程图与思维导图（本地绘制，支持 Mermaid 子集）。
  - 新增：函数图像与散点图（表达式求值、刻度美化、渐近线处理）。
  - 新增：文档生成（docx / xlsx / pptx / pdf / md / txt / csv），保存到 `下载/DeepSeek/`，可打开与分享。
  - 新增：拍照与相册选图（EXIF 转正、缩放压缩），图片理解走 V4.1 Flash。
- `1.0.0 (1)` — 2026-11-28 首个版本
- 真机验证：HONOR DNP-AN00，Android 17（SDK 37），1264 × 2736
- 已验证：流式对话、深度思考、智能搜索与引用、Markdown/表格/代码、V4.1 Flash 与 V4 Pro、深浅色切换、设置、历史会话、连接测试、停止生成、键盘/Insets；v1.1 另验证公式渲染、流程图、思维导图、函数图像、终端块复制、docx/xlsx/pdf 生成与打开、拍照与相册图片识别；v1.2 另验证模型弹层切换、用量/费用/余额弹层、右滑抽屉、图例避让、导图留白、思考过程滚动、发送/停止按钮切换。

---

## 开源

- 许可证：[MIT](LICENSE)。
- 作者：[@not-le](https://github.com/not-le)
- 仓库：https://github.com/not-le/tidechat
- 欢迎 issue / PR。代码是手写纯 Java，没有 Gradle 与第三方依赖，`build.ps1` 一条命令出包，读起来应该不算太费劲。

---

## 免责声明

本项目是个人开发的第三方客户端，不是 DeepSeek 官方产品，与深度求索无隶属关系。使用 DeepSeek API 需遵守[DeepSeek 开放平台服务协议](https://cdn.deepseek.com/policies/zh-CN/deepseek-open-platform-terms-of-service.html)，调用产生的费用由你自己的账号承担。API Key 与会话数据只保存在本机，代码里没有任何遥测或上传逻辑。请勿把 API Key 提交到公开仓库或分享给他人；也请不要把本项目的截图、名称用于任何暗示官方背书的场合。
