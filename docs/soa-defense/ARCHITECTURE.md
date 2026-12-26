# MusicBridge 系统架构与服务协作图

> 图按当前 HEAD `282fa69` 的实际代码绘制。**这是一个模块化单体（单 Spring Boot 进程）+ 桌面端/扩展多进程组合的本地应用，不是已部署的微服务集群**：没有服务注册中心、API 网关集群、消息队列或远程服务发现。「服务」在本项目中的含义是**按能力抽象、可替换、经统一编排治理的 Provider 组件**，以及桌面端/后端/扩展之间通过本机 REST 与 Electron IPC 完成的服务组合。
> 后端仅监听 `127.0.0.1`（`application.yml`），本地自动登录仅回环地址生效（`security/AuthFilter.java`）。

## 1. 系统架构图

```mermaid
flowchart LR
  subgraph EXT["浏览器扩展（Chrome/Firefox MV3）"]
    COL["collector.ts / popup.ts<br/>网页上下文采集"]
    API["api.ts / background-core.ts<br/>配对令牌 + 扩展 Origin"]
    COL --> API
  end

  subgraph DESK["Electron 桌面端（contextIsolation + sandbox）"]
    RND["React 渲染层<br/>App / PlayerBar / LyricsViewer / SettingsSection"]
    PRE["preload.ts · IPC 边界"]
    MAIN["主进程模块<br/>capture/ · playback.ts · local-music*.ts<br/>downloads.ts · player-store.ts · backend.ts"]
    PANEL["悬浮面板 PanelApp"]
    LOCAL["本机数据（不上传）<br/>local-music.json · app-config.json<br/>capture-consent.json · 音频文件"]
    RND <--> PRE
    PRE <--> MAIN
    MAIN --> PANEL
    MAIN <--> LOCAL
  end

  subgraph BACK["Spring Boot 后端（单进程 · 127.0.0.1:18080）"]
    WEB["26 个控制器（web/ 下 20 个）<br/>webcontext/ExtensionApiController 等"]
    FILT["AuthFilter / CORS / TraceFilter<br/>回环本地模式 · 扩展令牌校验"]
    DOMAIN["业务服务层<br/>recognition · library · lyrics · lyricsdraft<br/>metadata/fusion · download · preview<br/>playlist · settings · webcontext"]
    GOV["服务抽象与治理层<br/>MusicProvider + 8 能力接口<br/>ProviderRegistry · ProviderManager<br/>限流/熔断/缓存/预算/调用日志"]
    IMPL["14 个 Provider 实现<br/>统一 DTO + 归一错误码"]
    FILT --> WEB --> DOMAIN --> GOV --> IMPL
    DOMAIN --> OBS[("provider_call_log<br/>成本/重试/切换原因")]
    GOV --> OBS
  end

  DB[("MySQL 8.4 本地库<br/>Flyway V1–V12<br/>曲库/歌词/任务/设置")]

  subgraph CLOUD["外部 Provider（按能力，状态见分析文档）"]
    AUDD["AudD · 识别<br/>待真实凭据"]
    ITUNES["iTunes · 元数据/试听<br/>真实服务已验证"]
    MB["MusicBrainz · 元数据<br/>默认关闭"]
    LRCLIB["LRCLIB · 歌词<br/>真实服务已验证"]
    TRANS["Argos / DeepL · 翻译<br/>模型或凭据待验证"]
    ARCHIVE["Internet Archive · 下载<br/>真实来源待验证"]
    AIDRAFT["OpenAI-compatible · AI 草稿<br/>待真实凭据"]
  end

  LOCALCAP["本机 ICU4J / Kuromoji 音译<br/>本地真实能力"]

  API -- "HTTPS/本机 REST<br/>X-MusicBridge-Extension-Token" --> FILT
  PRE -- "REST API（本机）" --> FILT
  IMPL --> ITUNES
  IMPL --> LRCLIB
  IMPL --> LOCALCAP
  IMPL -. "默认关闭 / 未取得凭据" .-> AUDD
  IMPL -.-> MB
  IMPL -.-> TRANS
  IMPL -.-> ARCHIVE
  IMPL -.-> AIDRAFT
  DOMAIN <--> DB
  MAIN -- "启动/回收后端进程树" --> BACK
```

**读图要点**

- 桌面端的**系统音频采集、本地文件操作、播放与进度**由 Electron 负责；后端不接触本机文件路径与音频内容。
- 后端通过 `MusicProvider` + 能力接口把 14 个 Provider 收敛到 `ProviderManager` 一个统一入口；业务服务不直接调用各 `RestClient*ApiClient`。
- 扩展只能访问 `/api/v1/extension/**`，且必须带配对令牌与扩展 Origin；网页来源一律 403。
- 虚线表示「配置/代码已就绪但本阶段未做真实服务验证」的 Provider，避免把设计画成已落地验收。

## 2. 服务协作流程图

```mermaid
flowchart TB
  START["用户操作 / 网页视频场景"] --> ROUTE{"能力类型？"}

  ROUTE -->|"识曲 A"| A1["扩展提交网页上下文<br/>WebContextService.create() 幂等"]
  A1 --> A2["桌面 capture/controller.ts<br/>desktopCapturer audio:loopback → WAV"]
  A2 --> A3["ClipController → RecognitionTaskService<br/>RecognitionQueue / RecognitionWorker"]
  A3 --> PM

  ROUTE -->|"资料补全 B / 歌词 C / 下载 D / AI 草稿 E"| SVC["业务服务层<br/>CandidateEnrichService / LyricsService<br/>LyricsVariantService / RecordingSourceService<br/>DownloadTaskService / LyricsDraftService"]
  SVC --> PM

  PM["ProviderManager.execute(ProviderTask, RequestContext)"]
  PM --> CACHE{"缓存命中？"}
  CACHE -->|"是"| HIT["返回缓存 / STALE_CACHE 兜底"]
  CACHE -->|"否"| SELECT["selectCandidates()<br/>能力 → 启用+优先级 → 运行时停用/冷却<br/>→ 熔断 OPEN → checkConfig()"]
  SELECT --> BUDGET["熔断 tryAcquire → 预算 tryConsumeCall<br/>→ 令牌桶 tryAcquire"]
  BUDGET --> CALL["ProviderCallExecutor.call(timeout)<br/>经能力接口调用 Provider 实现"]
  CALL --> RESULT{"matchPredicate 有结果？"}
  RESULT -->|"是"| LOG["recordCallLog / 成本估算 / usageStats<br/>写入 provider_call_log"]
  RESULT -->|"否 / 异常"| FAIL["handleFailure 分类<br/>停用 / 冷却 / 熔断"]
  FAIL --> SWITCH{"shouldSwitch 允许降级？"}
  SWITCH -->|"是（消耗 switch 预算）"| SELECT
  SWITCH -->|"否"| ERR["ProviderException 归一<br/>→ ErrorCatalog / ApiError<br/>→ 桌面端可重试提示"]

  LOG --> BUS["业务结果处理"]
  HIT --> BUS
  BUS --> B1["B: MetadataFusionService.fuse()<br/>S1/S2/S3 + 字段级仲裁"]
  BUS --> C1["C: LrcParser.parse() + LyricsConsistencyService<br/>变体按 lineNo/startMs 关联"]
  BUS --> D1["D: licenseLabel 许可校验 → DownloadTaskService<br/>→ 桌面端文件校验与本机索引"]
  BUS --> E1["E: AI_DRAFT 独立草稿<br/>不写 lyrics/lyric_line"]
  BUS --> A4["A: CandidateEnrichService → RecognitionConfirmService<br/>拒绝 Mock 候选 → user_library / external_ref"]
  BUS --> DB[("MySQL 曲库/歌词/历史/设置")]
  BUS --> PLAY["播放器真实进度（player-store）<br/>歌词时间轴 / 翻译 / 音译同步"]
```

**流程与验证状态对照**（详见 `SOA_TECHNICAL_ANALYSIS.md` §3）

| 流程 | 图中链路 | 已验证到哪一步 |
|---|---|---|
| A 识曲确认 | 扩展上下文 → Loopback → 任务/Worker → Manager → 候选 → 确认入库 | 扩展上下文、后端任务状态机、候选与确认入库有自动化测试/真实接口证据；**Loopback 真机 + 真实 AudD 未端到端验证** |
| B 资料补全 | Manager 两路 `lookupMetadataFrom` → 融合仲裁 | 规则纯函数测试 + 真实 iTunes / MusicBrainz 接口样本；真实 AudD 候选触发的融合未验证 |
| C 歌词 | LRCLIB → 候选评分 → LRC → 变体 → 播放器同步 | **端到端真机已验证**（20 行英文歌词 + 39 行中文拼音 + seek/拖动/暂停继续）；跨语言翻译待模型/凭据 |
| D 下载 | 来源查询 → 许可/格式 → 任务 → 本机文件 | 桌面下载/文件校验与任务状态在桩来源下真实验证；真实 archive.org 查询超时 |
| E AI 草稿 | 本地兼容服务 → AI_DRAFT → 编辑/删除 | 桩模型服务 + 配置持久化验证；真实云端模型待凭据 |

## 3. 组件关系一句话总结

桌面端与扩展是**能力的消费者与本机能力的提供者**，Spring Boot 后端是**服务抽象、编排治理与数据一致性的中心**，MySQL 是**本地持久化**，外部 Provider 是**可替换的能力来源**；`ProviderManager` 是全部外部调用的唯一治理入口，这也是本项目 SOA 特征的核心落点。
