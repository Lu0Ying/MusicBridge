# MusicBridge 产品方向校准与后续路线重规划

> 文档性质：**只做调研、分析与规划**。本批不修改业务代码、不改数据库、不改已冻结契约、不注册任何第三方服务、不发起真实 API 调用。
> 撰写日期：2026-12-21
> 代码基线：`master` @ `1275434`（`feat(phase2.1): 桌面端曲库展示专辑与曲目详情视图`），与 `origin/master` 一致（0 领先 / 0 落后）。
> 工作区状态：仅有历史 `evidence/` 观测记录与截图未跟踪（按既有约定不入库），无未提交的代码改动。
> 配套子文档：
> - [API_CAPABILITY_SURVEY.md](API_CAPABILITY_SURVEY.md)——第三方 API 与 Provider 真实能力逐项调研
> - [AUDIO_CAPTURE_SURVEY.md](AUDIO_CAPTURE_SURVEY.md)——视频/系统音频采集方案比较

---

## 0. 结论摘要

1. **新定位成立，但与现有实现存在一个根本错位**：现有产品是"用户手动选一个本地音频文件 → 上传 → 识别 → 确认入库"的**文件识别工具**；新定位要求"用户在看视频 → 呼出 → 自动拿到当前声音 → 识别 → 试听/收藏/歌词"。差别不在识别环节（那部分可完全复用），而在**音频来源**与**识别之后的一切**。
2. **现有资产 90% 可保留**：认证、`/clips` 片段接收与校验、`/recognitions` 异步任务与预算/熔断/日志、ProviderManager 选路、确认入库、曲库读模型、四层数据模型全部继续用，**不需要推倒任何已完成成果**。
3. **真正的缺口只有三处**：① 客户端没有音频采集能力（全仓 `getDisplayMedia`/`desktopCapturer`/`loopback` 零命中）② 识别结果之后没有任何"消费"路径（无试听、无歌词、无封面、`music_resource` 表零写入）③ 没有"识别会话/时间线"概念，无法表达"我在看这个视频时听到这首歌"。
4. **试听/下载/歌词的能力边界比预期窄**：Spotify 的 30 秒试听对新应用已不可用且条款禁止做成独立服务；iTunes 试听有严格的"仅推广、仅流式、不得缓存"条款；Deezer 是当前唯一"无鉴权 + 30 秒试听"的大目录；合法完整下载只能来自 CC/公有领域目录（Jamendo、Internet Archive）。**"识别得到歌名"到"能听到完整歌"之间没有合法捷径，产品叙事不能承诺这一点。**
5. **原 Phase 2.2–2.5 的"曲库补全"路线需要重新编排**：MusicBrainz 补全与 CAA 封面仍然要做，但从"主线"降级为"试听阶段的前置件"；原 Phase 3/4 的"系统音频采集留到 Phase 4"这一决策被新定位直接推翻。
6. **第一项建议立即实施的任务**：桌面端"Windows 系统音频采集最小验证"（C1-A），它不改后端、不改契约、不加表，是对新定位可行性的根节点验证（见第 9 节）。

---

## 1. 新产品定位与核心场景

### 1.1 一句话定位

> MusicBridge 是**面向视频观看场景**的跨平台音乐发现与管理工具：看视频时呼出桌面端或插件，识别当前视频里的背景音乐，并围绕这条结果完成**试听、合法获取、收藏与歌词（原文 / 翻译 / 音译）**处理。

它不是纯识别工具（识别只是入口），也不是本地播放器（不追求成为播放器），而是**连接"视频播放场景 → 识别服务 → 音乐资源 API → 歌词服务 → 本地音乐库"的整合层**。

### 1.2 与旧定位的差别（必须写清楚，避免后续批次走回头路）

| 维度 | 旧定位（本地曲库管理倾向） | 新定位（视频场景音乐发现） |
| --- | --- | --- |
| 入口 | 用户手动选择本地音频文件 | 视频正在播放时**呼出**，自动取得当前声音 |
| 核心价值 | 把识别结果存进本地曲库 | 让用户**在观看当下**知道这是什么歌，并能立刻听到/收藏/看歌词 |
| 时间性 | 无（一次性操作） | 强（同一首歌在视频里出现多次要合并，切换歌曲要及时发现） |
| 音频来源 | 本地文件（已有） | 系统音频 / 浏览器标签页音频（**全新**） |
| 识别之后 | 确认入库即结束 | 试听 → 资源映射 → 收藏/获取 → 歌词 → 翻译/音译（**全新**） |
| 失败形态 | "识别失败，请重试" | "这段是人声对话/环境音，识别率低"、"同一首歌刚识别过"（**需要新的状态语义**） |

### 1.3 目标用户与典型场景

- **主场景**：看 B 站/YouTube/Netflix/本地视频时听到 BGM，想知道歌名并立刻收藏。
- **次场景**：看外语影视/音乐节目，需要歌词原文 + 中文翻译 + 罗马音/拼音跟读。
- **三场景**：跨平台找歌——识别出来后想在不订阅多个平台的前提下听到 30 秒片段确认是不是记忆里那首。
- **明确排除**：不做完整曲库播放器、不做盗版下载工具、不做视频下载/转码、不做直播流监控（AudD 的 stream monitoring 是另一条产品线，不采用）。

### 1.4 产品边界（写进后续所有批次的约束）

1. **不做**"识别即得完整音频"的承诺。识别给出元数据，试听只给服务商允许的片段，下载只给明确许可的资源。
2. **不做**任何绕过平台条款的抓取（含 `yt-dlp`、非官方网易云/QQ 音乐接口、逆向签名）。
3. **不把**单一供应商深度耦合进业务：所有外部能力仍走 Provider 抽象（这是项目已冻结的原则）。
4. **不默认后台常驻录音**：采集必须由用户显式发起、有可见指示、可一键停止、片段只本地短暂留存。

---

## 2. 完整用户工作流（逐条可行性与实现方式）

### W1 视频背景音乐识别

| 子问题 | 结论 | 实现方式 | 证据 |
| --- | --- | --- | --- |
| 如何取得当前视频音频 | **可行**，但分三条互不相同的通道 | ① 浏览器内视频 → 桌面端系统环路采集（覆盖最广）或浏览器扩展 `tabCapture`（精确到标签页）② 桌面播放器 → 系统环路采集 ③ 其他输出系统音频的应用 → 系统环路采集 | Electron 33 已具备系统音频 loopback 能力（官方文档）；当前代码零采集能力（仓库检索） |
| 三类视频来源能否统一 | **不能统一接入方式**，只能统一"片段"产物 | 三者最终都产出同一个 `WAV 片段 → /clips`。接入手段按平台分别实现，**不得假设浏览器插件能覆盖本地播放器** | [AUDIO_CAPTURE_SURVEY.md](AUDIO_CAPTURE_SURVEY.md) |
| 人声、环境音、多声源 | **部分可行**，v1 不做音源分离 | v1：用能量/VAD 判断"这段有没有音乐"，用 8–12 秒片段提高命中率；对话密集段落识别率天然偏低，用文案告知而非假装成功。源分离（demucs 等）列为可选后期能力 | 模型体积与实时性代价过高，且本项目后端不做音频处理 |
| 歌曲切换 | **可行**，靠"结果变化 + 去重窗口" | 每次识别得到的 `MBID/ISRC/标题+艺人` 作为"是否换歌"的判据；相同则合并为同一条"出现记录"，不同则新建 | 现有 `recognition_task` 无会话概念（代码核对） |
| 区分视频音频与其他应用声音 | **v1 不可行（系统混音层无法归因）** | 系统环路拿到的是"所有应用混音后的声音"。要归因到具体进程需 WASAPI per-process loopback（Windows 10 2004+）或 macOS ScreenCaptureKit，属后期增强 | [AUDIO_CAPTURE_SURVEY.md](AUDIO_CAPTURE_SURVEY.md) 第 3 节 |
| 手动 / 自动 / 定时 | **手动 v1 最稳，自动需附加节流** | 手动：用户点"开始聆听"或按热键，采 10 秒。定时：每 N 秒一次（最简但费钱）。自动：VAD 触发 + 节流 + 指纹去重 | 真实识别按次计费（AudD 300 次免费额度） |
| 避免重复与无意义高频调用 | **可行，需三层防护** | ① 客户端节流：最小间隔 ≥15 s、无音频（能量低于阈值）不上传 ② 服务端已有：recognition 缓存 24 h（缓存键为 `clipId` 的 SHA-256 前缀，同一片段重复提交不会再次外部调用）+ `no-match-reuse-window: 10m` ③ 后期：Chromaprint 指纹 24 h 内同指纹不重复识别 | `ProviderManager.recognize()` 缓存键与 `application.yml` 缓存矩阵（代码核对） |
| 让用户知道正在监听 | **可行，且必须做** | 常驻悬浮指示器（"正在采集系统声音 · 00:28"）+ 托盘状态变色 + 一键停止 + 采集开始时的一次性授权确认。`upload_consent.scope` 为无 CHECK 约束的 `VARCHAR(32)`，可直接用新值 `CAPTURE_LOOPBACK`，**零迁移** | `V1__core_schema.sql:161-175`（代码核对） |

**关键取舍**：v1 只做 **Windows + 系统环路 + 手动触发 + 10 秒片段**。理由：覆盖率最高（浏览器、本地播放器、会议软件全覆盖），代码量最小（Electron 原生能力，无需 C++ 插件、无需上架扩展），且不触碰任何后端契约。

### W2 识别结果与试听

| 子问题 | 结论 | 实现方式 |
| --- | --- | --- |
| 展示歌名/艺人/专辑/封面/发行信息/置信度/来源 | **可行** | 候选已有 `title/artists/album/durationMs`，任务上带 `providerId`；补全后可得专辑与发行日期；封面走 Cover Art Archive；**置信度当前未在 API 与 UI 中暴露**，需显式补出 |
| 哪些平台有试听 API | **Deezer（无鉴权、30 秒）为唯一低成本选择；iTunes 有严格条款；Spotify 对新应用已不可用** | 详见 [API_CAPABILITY_SURVEY.md](API_CAPABILITY_SURVEY.md) 第 3 节 |
| 时长与地区限制 | **真实存在，必须表达给用户** | 30 秒片段、部分曲目地区不可用、`previewUrl` 可能为 `null`。UI 必须显示"30 秒试听 · 来源 Deezer"而不是假装是完整曲目 |
| 是否需登录授权 | Deezer/iTunes/Jamendo/Internet Archive 不需要；Apple Music / Spotify / SoundCloud 需要 | v1 只接**不需要用户登录**的源，避免引入 OAuth 与账号体系 |
| 如何统一 | 新增 `PREVIEW` 能力 + 统一 `PreviewDescriptor`，但不抹平差异 | 见第 3 节 A4 |
| 同曲不同平台版本差异 | **可行但要"多资源并存"而非"选一个"** | 一个 `Recording` 对应多条 `music_resource`（不同 provider / 地区 / 版本），UI 让用户切换来源；不自动合并为"同一首歌" |

### W3 音乐获取与本地收藏

必须严格区分四类，并分别落地：

| 类别 | 允许做什么 | 落地方式 | 结论 |
| --- | --- | --- | --- |
| 平台试听（preview） | 仅流式播放片段 | `music_resource(resource_type='PREVIEW')`，前端直接播放 CDN URL | **可行**，`music_resource` 表已存在且字段够用（`provider`/`resource_type`/`external_id`/`url`/`region`/`quality`/`source_license`），**零迁移** |
| 平台合法下载 | 只在服务商明确授权下载时提供 | 需要 `AcquisitionProvider` + 必须携带许可字段 | **仅 CC/公有领域目录可行**（Jamendo、Internet Archive）；商业平台一律不提供 |
| 用户已有本地文件 | 索引、读标签、关联 Recording | `local_media` 表已存在（零写入） | **可行**，属后期（P5 之后） |
| 用户授权导入 | 用户自己提供文件/链接，本地处理 | 复用现有文件导入链路 + `local_media` | **可行**，本质是"用户自己的内容"，不涉及服务商授权 |

**红线**：不得因为 Deezer/iTunes 提供试听 API 就推断可下载完整音频。试听授权与下载授权是两件独立的事，代码结构上也必须分开（两个能力、两套配置、两条计量口径）。

### W4 歌词

| 子问题 | 结论 | 实现方式 |
| --- | --- | --- |
| 自动获取歌词 | **可行** | LRCLIB（无 Key、无注册、支持同步歌词、`User-Agent` 标识、429 时按 `Retry-After`）已有配置项 `lrclib` 但无适配器；`lyrics`/`lyric_line` 表已支持 `kind/language/provider_id/start_ms/end_ms` |
| 找不到时的兜底 | **"生成歌词"只有有限可行路径** | ① 明确提示"未找到歌词"（最诚实）② 本地 Whisper 类模型转写生成**时间轴草稿**，标注"机器生成、可能有错"——注意唱歌转写错误率高，且歌词文本本身受词作者著作权保护，生成与再分发有法律风险，需单独决策 |
| 原文 / 时间轴同步 | **可行** | LRCLIB 的 `syncedLyrics` 直接映射 `lyric_line.start_ms` |
| 来源与可信度标记 | **可行** | 复用 `lyrics.provider_id` + `source_url` + `license_note`；UI 显示"来源：LRCLIB（用户贡献）" |
| 本地歌词文件管理 | **可行且最稳** | 用户导入 `.lrc` / `.txt`，存本地并解析行时间；不依赖任何外部服务 |
| 版权与条款 | **需要单独处理** | 歌词文本是受保护作品；LRCLIB 内容是用户贡献，使用需注明来源、不宣称授权。Musixmatch 需付费授权且条款严格；Genius 不提供歌词正文 API |

### W5 歌词翻译与音译（特色能力）

| 子问题 | 结论 | 实现方式 |
| --- | --- | --- |
| 多语言翻译 | **可行** | 三条路线并行可选：DeepL API（质量最好，需 Key，Free 500k 字符/月）、自托管 Argos Translate（离线免费，质量中等，配置项 `argos` 已占位）、LLM API（质量最好但成本与一致性不可控） |
| 拼音 / 罗马音等音译 | **可行，但不同语言必须用不同方案** | 中文：`pypinyin`（MIT，配置项已占位）或 Java 侧 ICU4J `Han-Latin`；日文：ICU4J `Hiragana-Latin`/`Katakana-Latin` 或 kuroshiro/Cutlet（MIT），**避免 pykakasi（GPL-3.0 传染性）**；韩文：ICU4J `Hangul-Latin`；俄/希腊/阿拉伯：ICU4J 对应拉丁转写 |
| 原文 / 译本 / 音译对照 | **可行** | 以 `lyric_line.line_no` 为对齐锚点，三套 lyrics 记录（`kind=ORIGINAL/TRANSLATION/TRANSLITERATION`），UI 三栏同滚动 |
| 按行同步 | **可行** | 翻译与音译**继承原文行的时间轴**，不重新对齐音频；只在行数不匹配时按行号映射并标注"对齐可能不准" |
| 语言与方案切换 | **可行** | `TransliterationScheme` 枚举已存在；方案与语言组合由 Provider 声明能力，业务层按能力过滤 |
| 质量、成本、延迟、隐私 | **需明确取舍** | 在线翻译：质量高、每次调用有费用与隐私外发（歌词文本出境）；离线 Argos：零成本、可离线、质量一般，适合课程项目主路径 |

**结论**：翻译与音译在架构上是"同一能力族的两个 Provider"，**不应该合并成一个接口**（翻译是语言间语义转换，音译是同一语言的字形→拉丁字母映射，输入输出语义完全不同）。

---

## 3. 架构审视：九个问题的回答

### A1 现有架构能否支撑视频场景的持续音频采集？

**不能，也不需要后端支撑。**
- 后端是"请求 → 任务 → 轮询"模型（`RecognitionTaskService` + 60 s 总时限 + 进程内队列），没有任何流式音频入口，也不该有。
- 持续采集依赖操作系统权限、设备枚举与用户交互，**只能在桌面端主进程完成**。
- 后端保持现状：接收**短片段**（`/clips` 已支持 500 ms–5 min），一次采集会话在客户端切成多个片段，逐片提交。**v1 不引入 WebSocket 音频流**。

### A2 是否需要独立音频采集模块？

**需要，且应作为桌面端的独立模块，而不是塞进现有 `clips.ts`。**
- 建议结构：主进程 `electron/capture/`（会话生命周期、MediaStream 获取、AudioWorklet PCM 缓冲、WAV 编码、切片、节流、失败降级），渲染进程只负责"开始/停止/状态显示"。
- 理由：现有 `electron/clips.ts` 是"用户选中的文件"语义（读文件、探时长、上传），而采集是"持续流 + 定时切片 + 运行时设备错误"，混在一起会让两条路径互相牵制。

### A3 如何把采集、切片、识别、匹配、确认解耦？

**按"会话 → 片段 → 任务 → 候选 → 记录"五段解耦，每段可独立失败：**

```
CaptureSession(客户端, 本地持久化)
   └─ Segment(WAV, 8–12s)  ──POST /clips──▶  clipId                [契约不变]
                                    ──POST /recognitions──▶ taskId [契约不变]
                                    ◀──轮询 SUCCEEDED/NO_MATCH───
   └─ Occurrence(客户端: sessionId + taskId + 候选 + 时间点)
                                    ──POST /recognitions/{id}/confirm──▶ recordingId [契约不变]
                                    ──(新增) 补全/试听/歌词──▶ 资源与歌词
```

- **会话与"出现记录"第一版只存客户端本地**（`app.getPath('userData')` 下的 JSON/IndexedDB），**不新增后端表**。理由：新定位的会话数据高度依赖客户端状态（哪个窗口、什么时间、是否还在播），过早入库会绑定一个尚未稳定的模型。
- 后端唯一需要新增的是"识别之外的消费端点"（试听/歌词/翻译），与会话无关。

### A4 如何统一各平台试听资源？

**统一"描述符"，不统一"播放通道"。**
- 新增能力 `PREVIEW`，Provider 返回 `PreviewDescriptor{provider, url, mimeType, durationMs, region, licenseNote, expiresAt, attribution}`。
- 前端直接播放 CDN URL，**后端不代理音频流**（不在本机做流媒体中转，避免带宽与条款问题）。
- 落库到 `music_resource(resource_type='PREVIEW')`，天然支持"同曲多平台并存"。
- 抹平差异的代价必须显式暴露：`durationMs`、`region`、`attribution` 是**必填字段**，UI 必须展示，不允许把 30 秒片段伪装成完整曲目。

### A5 如何设计下载 Provider 并区分下载授权与试听授权？

**两个能力、两套许可字段、两条计量：**
- `ProviderCapability` 增加 `ACQUISITION`，其 Provider 必须声明 `licenseType`（如 `CC-BY`、`CC0`、`PUBLIC_DOMAIN`）与 `licenseUrl`。
- **没有 `licenseType` 的资源不得进入下载流程**（代码级硬约束，而不是 UI 提示）。
- 下载产物写 `local_media`，资源元数据写 `music_resource(resource_type='DOWNLOAD')`。
- 试听 Provider 与获取 Provider **不得是同一个类**：试听失败降级到别的试听源是安全的；下载失败绝不能"顺手"退回到试听源去抓完整音频。

### A6 歌词/翻译/音译是否应成为独立服务模块？

**在模块化单体内独立成包与独立端点，不拆微服务。**
- 现状：`provider/lyrics`、`provider/translation`、`provider/transliteration` 接口与 `ProviderManager` 调用方法都已存在，唯一实现是 Mock，且**没有任何生产调用方**。
- 因此需要的是"业务门面 + 端点 + 一个真实 Provider"，而不是新架构：新增 `lyrics` 包（已有 `LyricsConsistencyService`）下的应用服务，新增 `GET/POST /api/v1/recordings/{id}/lyrics` 类端点，内部统一走 `ProviderManager.fetchLyrics/translate/transliterate`。

### A7 本地曲库与歌单、文件管理能否承载该工作流？

- **能承载"收藏"**：`user_library`（唯一键 `user_id + recording_id`）就是收藏表，语义正确。
- **不能承载"视频上下文"**：没有"我在哪个视频、第几分钟听到"的位置。第一版放客户端本地；若后续要做服务端时间线，再加 `capture_session` 表。
- **歌单（`playlist`/`playlist_item`）第一版不启用**：新定位的核心用户旅程里没有"整理歌单"，过早启用会分散精力且这两张表零写入、字段不完整（`playlist` 只有 `title`）。

### A8 是否需要统一歌曲实体与跨平台资源映射？

**需要，且现有模型已经具备 80% 的能力，只需小步扩展：**
- 统一实体 = `recording`（优先 `mb_recording_id`），四层 Work/Recording/Release/ReleaseTrack 保持不变。
- 跨平台映射 = `music_resource`（平台 + 资源类型 + 外部 ID + URL）+ `external_ref`（`MBID/ISRC/ITUNES_ID/SPOTIFY_ID/ACOUSTID`）。
- **需要一次迁移**（V8）：`external_ref.id_type` 的 CHECK 只允许 5 个值，若要存 `DEEZER_ID`/`JAMENDO_ID` 必须放宽；同理 `music_event.event_type` 只允许 3 类，若要记录"试听/歌词"事件也需放宽。**建议 v1 两处都不扩，用 `music_resource` 承载平台 ID，等真实需要再迁移**。

### A9 Provider 可替换性是否覆盖识别、试听、下载、歌词、翻译全部能力？

**当前覆盖识别/元数据/歌词/翻译/音译 5 类；补 2 类（PREVIEW、ACQUISITION）后全覆盖。**
- 复用已有基建：优先级选路、单任务预算、重试与切换、熔断、限流（`requests-per-second`/`burst-capacity`）、缓存 TTL 矩阵、`provider_call_log` 计量。
- **不要为统一接口抹平服务商差异**：让 Provider 暴露"能力描述"（可选时长、地区、是否需要登录、许可类型、是否可缓存），业务层按描述过滤与降级，而不是写 `if (provider == "deezer")`。
- 配置层已有 `musicbrainz`/`itunes`/`lrclib`/`argos`/`pypinyin` 五条**悬空配置**（有配置项、无适配器），可直接落实现，不必新增配置体系。

### A10（附加）API Key、用户授权、额度、缓存与失败降级如何管理？

- **Key**：唯一来源环境变量（`AUDD_API_KEY`、`ACOUSTID_API_KEY`、`ACRCLOUD_*`、`MUSICBRAINZ_BASE_URL`、`LRCLIB_BASE_URL` 已就位）；不写仓库、不进日志、不进管理端 DTO（Phase 1.7/1.9 已验证）。
- **用户授权**：v1 只接无需登录的源，因此**不引入第三方 OAuth**，避免账号体系与令牌保管复杂度。这是刻意的产品取舍。
- **额度**：沿用 `max-external-calls-per-task: 5`、`max-switches-per-task: 2`、单 Provider 4 次尝试、429 仅重试 1 次、熔断 3 次/60 s。试听与歌词调用同样走预算，防止"自动识别开一晚上把额度用光"。
- **缓存**：TTL 矩阵已定义（metadata 7d / cover 30d / lyrics-plain 30d / lyrics-synced 90d / translation 90d / transliteration 180d / recognition 24h / negative 20m），新能力直接复用，不新建缓存体系。
- **降级**：识别失败的降级已有；试听失败的降级必须是"换源/显示无试听"，**绝不能**降级到下载。

---

## 4. 现有模块保留 / 扩展 / 调整建议

| 模块 | 结论 | 说明 |
| --- | --- | --- |
| Phase 0 工程底座（迁移、健康检查、错误模型、Trace、测试基线 271 项） | **完全保留** | 新能力只是加端点与 Provider，不动底座 |
| 认证与单机单账号（Token 只在主进程 + `safeStorage`） | **保留** | 不引入 OAuth；采集授权复用本地 consent 概念 |
| `/clips` 契约与实现（25 MB / 5 min / 格式三校验 / 清理） | **保留，不改契约** | 采集切片完全落在既有约束内（8–12 s WAV/OGG） |
| `/recognitions` 异步任务（六状态、预算、日志、幂等） | **保留，不改契约** | 采集场景只是"更频繁地提交任务"，需要客户端节流而不是后端改协议 |
| Mock 服务端入库拦截（403 `MOCK_RESULT_NOT_CONFIRMABLE`） | **保留并强化用途** | 采集联调阶段正好用它防止演示数据污染曲库 |
| ProviderManager（选路/重试/熔断/限流/缓存/计量） | **扩展** | 新增 `PREVIEW`、`ACQUISITION` 两类能力入口；其余不动 |
| AudD 适配器（12 s 上限、RAW_AUDIO only） | **保留** | 采集切片按 ≤10 s 设计以适配该约束；真实调用仍未发生 |
| 确认入库 + 占位发行（Phase 2.1） | **保留** | 仍要"先能存住"，但新定位下它从"终点"变成"中间站" |
| 曲库列表/详情读模型 | **扩展** | 需增加：封面、试听资源、歌词摘要。当前 `LibraryRecordingItem`/`RecordingView` 无这些字段 |
| `music_resource` / `lyrics` / `lyric_line` / `local_media` / `field_provenance` | **首次启用** | 表结构与字段够用，唯一实现缺口是"没有生产写入路径" |
| `playlist` / `playlist_item` | **继续挂起** | 不属于新定位核心旅程 |
| 桌面端 `App.tsx`（64 KB 单文件） | **调整（拆分）** | 加入采集面板、歌词面板、播放器后必须拆成多个组件；这是必要结构调整，不是重构 |
| `PROJECT_PROGRESS.md` 中"系统音频采集留到 Phase 4"的决策 | **推翻并记录** | 新定位把采集提到第一阶段；本报告即为决策依据 |
| 旧库 `musicbridge` / 演示库 `musicbridge_phase15` | **保持现状** | 旧库只读；演示库中的「晴天」「稻香」是 SQL 测试夹具 |

---

## 5. 核心数据模型与模块边界建议

### 5.1 数据模型（只加不改，且尽量不加）

| 需求 | 现有表能否承载 | 建议 |
| --- | --- | --- |
| 收藏 | `user_library` ✅ | 直接用 |
| 试听/下载资源 | `music_resource` ✅（`resource_type` 为自由字符串） | 直接用，约定 `PREVIEW` / `DOWNLOAD` |
| 歌词原文/翻译/音译 + 行同步 | `lyrics` + `lyric_line` ✅（`kind` 已含三种，`language`/`provider_id`/`start_ms` 齐备） | 直接用 |
| 本地文件 | `local_media` ✅ | 直接用 |
| 字段级来源与可信度 | `field_provenance` ✅ | 首次启用 |
| 识别会话与"出现记录" | ❌ | **v1 存客户端本地**；确认要服务端时间线时再加 `capture_session` + `music_event` 扩展（需 V8+） |
| 平台外部 ID（Deezer/Jamendo） | ⚠️ `external_ref.id_type` CHECK 只允许 5 类 | **v1 用 `music_resource.external_id` 承载**；确需进 `external_ref` 时再放宽 CHECK |
| 封面 | ❌ 四层无封面列 | 暂不建 `release_cover`，封面 URL 先存 `music_resource(resource_type='COVER')`；若要做多尺寸/缓存再单独建表 |

**结论**：新定位**第一版不需要任何数据库迁移**。这一点很重要——意味着 C1 阶段可以完全不动后端，风险最低。

### 5.2 模块边界

```
musicbridge-desktop
  electron/capture/     ← 新增：会话、设备、AudioWorklet、WAV 编码、切片、节流
  electron/clips.ts     ← 保留：文件导入路径
  electron/recognitions.ts ← 保留：任务提交与轮询
  src/CapturePanel.tsx  ← 新增：开始/停止、计时、来源提示
  src/LyricsPanel.tsx   ← 新增：原文/译文/音译三栏 + 方案切换
  src/PreviewPlayer.tsx ← 新增：30 秒片段播放 + 来源标注

musicbridge-backend
  com.musicbridge.capture        ← 不新增（采集不进后端）
  com.musicbridge.preview        ← 新增：试听资源查询与落库（调用 ProviderManager）
  com.musicbridge.lyrics         ← 扩展现有包：歌词应用服务 + 端点（已有 LyricsConsistencyService）
  com.musicbridge.provider.preview      ← 新增能力接口 + Deezer/iTunes 适配器
  com.musicbridge.provider.acquisition  ← 新增能力接口 + Jamendo/IA 适配器（后期）
  com.musicbridge.provider.metadata     ← 新增 MusicBrainz 适配器（原 Phase 2.2）
```

---

## 6. 新的阶段划分（打破原 Phase 编号）

### 6.1 为什么打破

原编号里 Phase 2.2–2.5 是一条"把曲库补全做好"的路线，Phase 3/4 才考虑采集与播放。新定位下**采集是入口**，如果继续按旧顺序走，会出现"曲库字段很完整，但用户根本走不到那里"的尴尬。因此重排为 C 系列（Calibration），并明确：

- **不废弃** Phase 0 / Phase 1 / Phase 2.1 的任何已完成成果；
- 原 Phase 2.2（MusicBrainz 补全）**并入 C2**，作为试听的前置件；
- 原 Phase 2.5（桌面端收口）**拆散**进 C1–C4，各自随功能交付；
- 原"系统音频采集留到 Phase 4"的决策**作废**，采集成为 C1。

### 6.2 阶段表

| 阶段 | 主题 | 核心内容 | 前置 |
| --- | --- | --- | --- |
| **C0** | 校准（本次） | 定位、工作流、差距、API 调研、路线与验收 | — |
| **C1** | 采集闭环 | Windows 系统音频采集 → 10 s 切片 → `/clips` → `/recognitions` → 会话记录（本地）；可见监听指示与一键停止 | C0 |
| **C2** | 资源映射与试听 | MusicBrainz 补全（MBID/专辑/发行）+ CAA 封面 + Deezer 试听 + `music_resource` 落库 + 详情页播放器 | C1（可并行做后端部分） |
| **C3** | 歌词 | LRCLIB 原文/同步歌词 + 本地 `.lrc` 导入 + 歌词面板 + 来源与可信度展示 | C2（需 Recording 稳定） |
| **C4** | 翻译与音译 | 按行翻译与音译、三栏对照、方案切换、离线优先 | C3 |
| **C5** | 合法获取与收藏 | Jamendo / Internet Archive 下载（CC/PD）+ `local_media` + 许可展示；收藏与筛选 | C2 |
| **C6** | 平台与自动化 | 浏览器扩展 `tabCapture`、macOS 采集、自动/定时识别、指纹去重、per-process 归因 | C1 |

**顺序理由**：C1 决定产品是否成立（拿不到音频，后面全是空谈）；C2 让"识别结果"第一次变得有用（能听、有封面）；C3/C4 是差异化特色；C5 才谈"获取"，避免过早陷入版权；C6 是扩展而非前提。

---

## 7. 每阶段交付物与验收标准

### C0（本批，已完成）

- 交付物：本报告 + [API_CAPABILITY_SURVEY.md](API_CAPABILITY_SURVEY.md) + [AUDIO_CAPTURE_SURVEY.md](AUDIO_CAPTURE_SURVEY.md)。
- 验收：报告路径可访问；每条外部能力标注证据等级；明确写出与现有实现的冲突；无密钥与个人绝对路径；不产生任何代码/数据库改动。

### C1 采集闭环

交付物：
1. 桌面端 `electron/capture/` 模块（会话生命周期、源选择、PCM 缓冲、WAV 编码、10 s 切片、节流）。
2. UI：开始/停止、采集计时、来源说明、错误提示（无设备/权限被拒/设备被占用）。
3. 会话本地记录（JSON）：`{sessionId, startedAt, segments:[{clipId, taskId, status, candidate, occurredAt}]}`。
4. 采集授权：consent `scope=CAPTURE_LOOPBACK`，撤销即停止并清理片段。

验收（逐条可复现）：
- Windows 11 上点击"开始聆听"→ 选择系统声音 → 播放任一视频 → 首次片段在 15 s 内产生并提交任务；轮询得到 `SUCCEEDED` 或 `NO_MATCH`。
- 采集期间悬浮窗持续显示"正在采集 · 计时"；点击停止后立即无活动 `MediaStream`（可用 `--enable-logging` 观察轨道 stop）。
- 同一会话内，`NO_MATCH` 后 30 s 内不对同一内容重复提交（节流生效有日志证据）。
- 撤销 consent 后再点"开始聆听"被拒绝并给出明确文案。
- **后端零改动**：`/clips`、`/recognitions` 契约未变；271 项测试仍全过；旧库与演示库无写入。
- 采集到的片段仅本地短暂留存，停止后按既有清理策略删除（不新增云端存储）。

### C2 资源映射与试听

交付物：MusicBrainz 适配器（串行、1 req/s、含 `User-Agent`）、CAA 封面、Deezer 试听适配器（`PREVIEW` 能力）、`music_resource` 写入、详情页播放器（30 s + 来源标注）、无试听时的空态。

验收：
- 对一条已确认的 Recording，补全后详情返回 `mbid`、专辑、发行日期与封面 URL，且 `field_provenance` 有对应记录。
- 有试听资源时可在详情页播放 30 s 片段；UI 明确显示"30 秒试听 · Deezer"。
- 无试听资源时显示空态，**不报错、不回退到下载、不伪造 URL**。
- 同一 Recording 存在多平台资源时并列展示，可切换来源。
- MusicBrainz 请求速率被限流器约束（连续补全 5 条不触发 503），有调用日志佐证。
- 补全失败不影响已入库数据（降级为"仅本地占位"）。

### C3 歌词

交付物：LRCLIB 适配器（`User-Agent`、`Retry-After`）、歌词端点、歌词面板（原文 + 同步高亮）、本地 `.lrc` 导入、来源与可信度展示。

验收：
- 命中 LRCLIB 时返回带时间轴的行级歌词，播放时可高亮当前行（若同时在放试听片段则按片段偏移对齐并标注）。
- 未命中时显示"未找到歌词 · 可导入本地 .lrc"，导入后正常显示。
- 歌词面板显示来源（providerId + 链接）与许可说明字段。
- 429 时按 `Retry-After` 退避，不重试风暴（有日志证据）。

### C4 翻译与音译

交付物：`translation`/`transliteration` 真实 Provider（离线 Argos + pypinyin/ICU4J 为主，在线为可选）、三栏对照视图、方案切换、行对齐策略。

验收：
- 中文、日文、韩文、英文各一条样例曲目，三栏（原文/译文/音译）行数一致、滚动同步。
- 日文音译使用假名→罗马字或汉字→罗马字方案，**与中文拼音方案不同实现**（可从结果形态区分）。
- 行数不一致时显式标注"对齐可能不准"，不静默错位。
- 在线方案未配置 Key 时不报错，直接降到离线方案并提示。

### C5 合法获取与收藏

交付物：`ACQUISITION` 能力、Jamendo/IA 适配器（强制许可字段）、下载到 `local_media`、许可与署名展示、收藏列表筛选。

验收：
- 无 `licenseType` 的资源在 UI 与 API 层都无法进入下载流程（双重拦截，服务端为准）。
- 下载成功后 `local_media` 有记录、文件可播放、许可与署名可见。
- 商业平台曲目在 UI 上只有"去平台听"链接，**没有下载按钮**。

### C6 平台与自动化

交付物：浏览器扩展（MV3 `tabCapture` + offscreen 文档）、macOS 采集、自动/定时识别与指纹去重、per-process 归因（可选）。

验收：
- 扩展内点击后能捕获指定标签页音频并复用同一后端链路（片段契约不变）。
- macOS 14.2+ 在打包应用中获得系统音频权限并成功采集（Info.plist key 就位）。
- 自动模式下 10 分钟视频产生 ≤ 20 次识别调用，且同曲重复提交被抑制。
- 关闭"自动"后无任何后台采集。

---

## 8. 技术、成本与版权授权风险

### 8.1 技术风险

| 风险 | 影响 | 应对 |
| --- | --- | --- |
| Electron 系统音频 loopback 在设备切换（耳机插拔/蓝牙）后静音 | 采集中断且用户不知情 | 监听 `track.onended`/`devicechange`，自动重建或明确提示；C1 必须有该用例 |
| 系统混音无法归因到具体应用 | "只识别这个视频"做不到 | v1 明确告知"采集系统全部声音"；per-process 留 C6 |
| 无音源分离，对话/环境音导致误识别 | 用户信任下降 | 文案直说"对话段落识别率低"，不做虚假成功 |
| 唱歌场景 Whisper 转写质量差 | 生成的"歌词"不可用 | 默认不生成；若做必须标注机器生成 |
| 采样率/声道与 Provider 期望不一致 | 识别失败 | 统一 44.1 kHz 单声道 16-bit WAV；AudD 适配器 12 s 上限 → 切片 ≤10 s |
| 采集片段占用磁盘 | 磁盘增长 | 复用既有清理策略；会话结束即删 |

### 8.2 成本风险

| 项 | 事实 | 影响 |
| --- | --- | --- |
| AudD | 新账号 300 次免费（14 天内有效），之后约 $5/1000 次起 | **300 次约等于一次演示**；自动识别一晚上就会耗尽，必须节流 + 预算 |
| ACRCloud | 14 天免费试用，价格登录后可见 | 备选，不依赖 |
| AccustID | 非商业免费，≤3 req/s；商业需付费 | 课程项目可用，但**不能直接商用** |
| Deezer | 无鉴权，约 50 req/5 s | 免费，但条款与稳定性需实测 |
| MusicBrainz | 免费，1 req/s，超限 503 全量拒绝 | 补全必须串行，禁止后台批量 |
| LRCLIB | 免费无 Key，有速率限制 | 批量补歌词会 429 |
| DeepL | Free 500k 字符/月（另有一次性 1M 的 Developer 计划） | 一首歌几百字符，够用但需计数 |
| Jamendo | 非商业免费 | 商用需授权报价 |

### 8.3 版权与授权风险（必须写进产品文案）

1. **试听片段**：iTunes `previewUrl` 条款要求"仅推广用途、仅流式、不得下载/缓存/与视频同步、需标注 courtesy of iTunes、需邻近商店链接"。本项目是课程/个人工具，仍应遵守：**不缓存预览音频、UI 标注来源**。Spotify 明确"音频预览不能作为独立服务"，且新应用已无法获取 → 不采用。
2. **歌词**：歌词文本受词作者著作权保护；LRCLIB 为用户贡献内容，使用时须注明来源，不得宣称"已授权"。商业歌词 API（Musixmatch）需付费授权。
3. **翻译/音译**：翻译歌词属于演绎作品，公开发布有风险；个人本地使用风险较低。产品默认**不导出、不分享**译文。
4. **下载**：仅 CC/公有领域；必须展示许可与署名；商业平台一律不提供下载。禁止 `yt-dlp` 等提取工具。
5. **隐私**：采集系统音频会录到会议、通知音等第三方内容。必须显式授权、可见指示、本地即时删除、不上传云端长期保存（既有 consent 与片段清理机制可复用）。
6. **第三方条款变更**：Deezer/MusicBrainz/LRCLIB 均可能调整政策（Spotify 2024-11 的先例），因此**任何单一源都不得是唯一路径**——这正是 Provider 抽象的价值所在。

---

## 9. 第一项建议立即实施的任务

### C1-A：Windows 系统音频采集最小验证（spike）

**为什么是它**：新定位的根节点是"能不能在用户看视频时拿到这段声音"。如果拿不到，试听、歌词、翻译全部无意义；如果能拿到，后面每一阶段都可以独立交付。它同时满足"零后端改动、零契约改动、零数据库改动"，风险最低。

**范围（严格限定）**
1. 桌面端主进程新增 `electron/capture/` 骨架：用 `session.setDisplayMediaRequestHandler` 授予 `audio: 'loopback'`，在渲染进程用 `getDisplayMedia({audio:true})` 取流，经 `AudioWorklet` 累积 PCM，10 秒后编码为 WAV 落临时目录。
2. 调试入口：一个"录制 10 秒系统声音"按钮 + 采集计时 + 停止按钮。
3. 录制完成后**复用现有链路**上传到 `/clips` 并提交 `/recognitions`（Mock Provider），展示任务状态。
4. 明确**不包含**：不做自动识别、不做会话持久化、不做 UI 美化、不改 `App.tsx` 既有功能、不动后端与数据库。

**完成标准**
- 在装有 Electron 33 的 Windows 11 上，点击一次按钮即可产出 10 秒 WAV，且服务端返回 `201` 与实测 `durationMs`（偏差 ≤2 s）。
- 提交识别任务后能拿到 `SUCCEEDED` 与候选（Mock），且确认入库被服务端 403 拦住（证明 Mock 防护仍生效）。
- 停止采集后无残留 `MediaStream`，临时文件按清理策略删除。
- 后端 271 项测试全过；`git diff` 仅涉及桌面端新增文件与必要的入口挂载。
- 若 loopback 在目标机器上不可用（例如系统版本/驱动限制），**如实记录失败现象与日志**，并转入 `tabCapture` 扩展方案评估——不允许用虚拟声卡方案掩盖。

**预期产出**：一份包含成功/失败证据的短报告 + 可复用的采集模块骨架，作为 C1 正式开发的基础。

---

## 10. 与现有实现的冲突、不一致与待决策事项

### 10.1 明确冲突（需在后续批次处理）

| # | 冲突 | 证据 | 建议处理 |
| --- | --- | --- | --- |
| 1 | 原决策"系统音频采集留到 Phase 4"与新定位冲突 | `PROJECT_PROGRESS.md` 二·原则段 | 本报告即决策变更依据；C1 即开始采集 |
| 2 | `external_ref.id_type` CHECK 仅允许 5 类 | `V1__core_schema.sql:157-158` | v1 用 `music_resource.external_id`；确需扩展时单独迁移 |
| 3 | `music_event.event_type` CHECK 仅 3 类 | `V1__core_schema.sql:309-310` | v1 不写新事件类型；需要时再迁移 |
| 4 | `ProviderCapability` 无试听/获取 | `provider/ProviderCapability.java:6-12` | 增量新增两个枚举值 + 两个能力接口，不动既有语义 |
| 5 | 桌面端 `App.tsx` 为 64 KB 单文件 | `musicbridge-desktop/src/App.tsx` | C1 加入采集面板前先拆分为组件 |
| 6 | 曲库读模型无封面/试听/歌词 | `web/library/LibraryRecordingItem.java`、`RecordingView.java` | C2 扩展读模型（只加字段，兼容既有响应） |
| 7 | AudD 适配器 12 s 上限 | `provider/audd/AuddRecognitionProvider.java` | 采集切片按 ≤10 s 设计，天然满足，无需改适配器 |
| 8 | 五条 Provider 配置悬空（musicbrainz/itunes/lrclib/argos/pypinyin） | `application.yml:152-185` | C2/C3/C4 逐个补适配器，配置无需新增体系 |

### 10.2 事实边界（报告中已如实标注，后续不得改写）

- Phase 2.1 的"真实识别 → 用户确认 → 自动创建占位发行"**仍无端到端证据**；现有截图数据来自 SQL 测试夹具，不是真实识别结果。
- 演示库 `musicbridge_phase15` 中的「晴天」「稻香」是**测试夹具**，不得描述为业务闭环。
- 旧库 `musicbridge` 中 `44c57fd8-edf0-4f0f-913c-f80abe1f144f` 等记录**只读**，不得修改或清理。
- **真实 AudD 调用从未发生**（未注册、未付费）；本轮调研 **0 次真实外部 API 调用**，全部结论来自官方文档与仓库代码核对。
- Mock 在演示环境默认开启，真实联调前必须显式关闭，否则 `NO_MATCH` 会静默回落 Mock。

### 10.3 待用户决策

1. **C1 是否只做 Windows**，macOS 采集推到 C6？（建议：是）
2. **翻译主路径选离线还是在线**：离线 Argos（免费、可离线、质量中）还是 DeepL/LLM（质量高、需 Key 与计费）？（建议：离线为主、在线可选）
3. **是否接受"不提供下载"作为第一版产品边界**？（建议：接受，C5 只做 CC/PD）
4. **是否允许在 C1 使用真实识别 Key**：若不注册 AudD，C1 只能验证到 Mock 级，产品价值验证会打折。（建议：C1-A 先用 Mock 验证采集链路，再单独决策是否申请 300 次免费额度）
5. **"识别会话"是否需要服务端持久化**：会影响是否需要 `capture_session` 表。（建议：v1 客户端本地）

---

## 附录 A：文档索引

| 文档 | 内容 |
| --- | --- |
| 本文件 | 定位、工作流、差距、模块、阶段、验收、风险、首项任务 |
| [API_CAPABILITY_SURVEY.md](API_CAPABILITY_SURVEY.md) | 识别/元数据/试听/下载/歌词/翻译/音译 七类 API 逐项调研与证据等级 |
| [AUDIO_CAPTURE_SURVEY.md](AUDIO_CAPTURE_SURVEY.md) | 浏览器内视频 / 桌面播放器 / 其他系统音频 三类来源的采集方案比较 |
| [../musicbridge-phase1/MusicBridge-第一阶段调研报告.md](../musicbridge-phase1/MusicBridge-第一阶段调研报告.md) | 原始技术调研（架构、Provider、数据模型） |
| [../musicbridge-phase2/PHASE2_PLAN.md](../musicbridge-phase2/PHASE2_PLAN.md) | Phase 2 现状盘点与旧路线（本报告对其 C2 之后的部分做了重排） |
| [../../PROJECT_PROGRESS.md](../../PROJECT_PROGRESS.md) | 项目进度与冻结口径 |

## 附录 B：证据等级口径

| 标签 | 含义 |
| --- | --- |
| 【代码核对】 | 本轮直接读取仓库源码/迁移脚本确认 |
| 【官方文档确认】 | 本轮检索到官方文档/官方页面并据此记录，**未实测** |
| 【第三方资料】 | 仅检索到第三方文章/聚合站，可信度较低，需官方复核 |
| 【待申请】 | 需注册/申请 Key 或账号后才能验证 |
| 【待实测】 | 需真实调用或真机运行才能确认 |
| 【不可行】 | 官方条款或技术条件明确排除 |
| 【本项目实测】 | 已在本仓库产生过可复现运行证据（本轮为 0 项） |
