# 阅读与听书

Web 使用 Readium TS，Android 使用 Readium Kotlin Toolkit 3.4.0。iOS pins official Readium Swift Toolkit 3.11.1 to revision `9a8c094b72245fd27043c9d298005e5c78b32a01`。用 [verify_readium.py](../apps/mobile/iosApp/verify_readium.py) 核对工程、锁文件和适配器。两端使用原生 Shell 和 SDK 公开接口，KMP 通过应用端口共享规则。

## 打开资源

- EPUB、FB2、TXT、MOBI、AZW、AZW3、PRC 先取得完整原件。原生 `ReaderLaunchCoordinator` 选择已验证本地文件或观察同一下载任务。缺原件时展示排队、下载和解析状态，允许返回。下载完按原章节目标或最新进度打开。
- [离线书库](design/mobile-offline.md)由 KMP 通过服务端 API 增量更新手机 SQLite。正文和音频沿用下载中心的文件。已验证的本机文件可直接打开，无需等待 bootstrap 或进度查询。首选相同身份、资源和已知文件版本的本机副本。
- 可重排资源的 bootstrap 只取元数据与进度。本地解析独立进行，阅读顺序、目录与 positions 均来自本地。FB2 保留混合内容、嵌套、图片和内链。MOBI 家族保留确切格式，使用 `ermao_mobi_*` ABI v1 串行访问，资源按索引定位。
- PDF 与漫画可流式打开，原生 PDF 的切源条件见 [ADR 0027](architecture-decisions.md#pdf-原件物化与串行执行)。下载和安全分别见 [ADR 0025](architecture-decisions.md#reader-原件与章节) 和 [ADR 0026](architecture-decisions.md#reader-安全)。
- 实际解析器判断可读性，不按指纹、页数、NUL 或猜测的文件签名拒绝。保留引擎、I/O、安全和完整性错误的区别，HTTP 映射见[错误契约](../packages/reader-contracts/reader-http-error-statuses.json)。失败不切回旧解析器、转码或绕过防护。

## 统一章节核心

详情与各端 Reader 共用 [C99 核心](../packages/reader-core/native/chapters)。适配器负责归档、解码、安全和渲染。核心决定识别、标题、层级、过滤和先序身份。TXT 识别标题，EPUB 读 NAV/NCX，FB2 读 section/title，MOBI 接收已有导航节点。

- [TXT 解码](../packages/reader-contracts/fixtures/txt-decoding-v2.json)按 BOM 选择 UTF-8 或 UTF-16。无 BOM 先严格 UTF-8，失败后按 GB18030 容错。坏序列输出 � 并继续，保留 NUL 和原文。服务端正文和导入样本共用 Publications 解码器，FB2 维持严格解码。
- `chapter-N` 是资源内从零开始的最终先序键。数据库按 `resourceId:chapter-N` 隔离。分组有标题和子项，无跳转目标且不计章。空目录不补章。TXT 前言可读但不计章，范围按规范 UTF-8 字节。FB2 的 `chapter-node-N` 使用源 XML 起始元素序号，提升具名子项时保留正文位置。
- 详情传 chapterKey，Reader 打开原件后本地解析。未知键或分组不跳往其他章。展示用 `presentation.chapter.navigationKey`，无法区分时保留未知。
- 移动目录用 `resolveCurrentReaderNavigationEntryId` 匹配 href、fragment 和 selector。精确锚点优先，同目标取子项，有歧义不选。每次打开等数据就绪定位一次，手动滚动或调整高度不重复居中。Android 用 LazyColumn，iOS 用 List 和 ScrollViewReader。
- 变更后用 CMake、CTest 和[跨端样例](../packages/reader-contracts/fixtures/chapters-v1/manifest.json)核对标题、键、父级、目标与范围。后端加载 `ERMAO_CHAPTER_CORE_LIBRARY`，Web 用 Emscripten 3.1.74 和 `build:chapters-wasm`、`verify:chapters-wasm`。语义变化同步重建受影响的绑定。

## 位置与书签

[ADR 0028](architecture-decisions.md#reader-v5-进度)定义写入与恢复顺序。`/api/reader/v5/resources/{resourceId}` 下使用 bootstrap、progress、reading-status 和 bookmarks。v5 独立存储，不读写或迁移 v4 数据。

1. SDK 直接序列化完整 Locator，不加平台包装。PDF 和漫画单独上报页码，音频上报文件、章节和毫秒。初始化、偏好重排不产生用户进度。
2. 精确位置按 `serverIdentity + userId + clientId + bookId + resourceId` 隔离。授权版本、asset、解析器、规范化版本及 SDK 指纹不改变位置身份。持续移动按[保存时限](../packages/reader-contracts/reader-progress-timing.json)落盘，不无限推迟。
3. 本地提交后发送 `ReaderProgressPresentationUpdate`。详情仅应用同一身份与资源的展示事件，重新激活时异步刷新，旧响应不覆盖较新的本地值。
4. 同一资源的进度发送期间保留最新待发报告。退出、回前台和网络恢复时尝试同步，待发记录跨进程保留。移动端在 PUT 时用 `If-Match` 核对已确认的进度版本。重放同一操作可取回回执，版本冲突保留双方位置，等用户选择后再处理。
5. 阅读器可用 revision ETag 查询进度，未变化返回 304。书目增量只携带进度展示信息和版本标识。已下载的资源若版本变化，后台同步单独拉取准确位置。写入前在本地事务中复核已确认版本和待发状态。后台更新不改变正在阅读的页面或正在播放的位置。
6. 书签复用完整报告，按服务器、用户、资源、asset 和内容指纹隔离。集合与最新待传快照原子替换，整组串行 PUT。有待传时本地优先，否则按 ID 与创建时间合并。[手动已读或未读](mobile-app-development-global-guidelines.md#手动阅读状态)单独处理。

### 划线与笔记

流式图书和文字版 PDF 中，选中文字后划线会立即保存，并打开颜色和样式选项。每次调整都更新同一条标注。从这里写笔记会保留标注 ID 和选段。直接从选区新建的笔记在点击保存前仍是草稿。

同一账号在本机跨书复用上次保存的颜色和样式，适用于新划线和笔记草稿。仅编辑文字、筛选标注、丢弃草稿和接收同步结果都不改变这项偏好。

移动端流式正文使用 Readium 的 [Android 标注模板](https://github.com/readium/kotlin-toolkit/blob/3.4.0/readium/navigator/src/main/java/org/readium/r2/navigator/html/HtmlDecorationTemplate.kt)和 [iOS 标注分组与模板](https://github.com/readium/swift-toolkit/blob/3.11.1/docs/Guides/Navigator/Decorations.md)。波浪线和删除线由模板提供样式。常驻标注归 `reader-notes`，查看原文的临时聚焦归 `reader-focus`。主题清理出版物背景时保留标注层。Android 按顺序提交笔记变更，避免中途取消 Readium 正在计算的差异。

两个 SDK 的 `boxes` 布局会把完整选中的段落边框计入文字范围。KMP 的 `ReaderDocumentPresentation` 只为这两组跨文本节点的选段提供文字矩形，保留原始 Locator 和 Range，由 Readium 负责定位、绘制、重排和点击。标注脱离页面时按 SDK 仍持有的条目请求重排。升级时复验跨段选区、空白点击和聚焦前后的多条笔记。上游能直接排除段落框后移除对应的矩形适配。

## 阅读设置

[设置契约](../packages/reader-contracts/reader-settings.json)定义顺序、选项、数值和双语文字。V6 偏好按设备、服务器和账号本地保存，独立于 v5 进度。无效记录忽略且不覆盖，保留合法自定义值。先保存，再提交必要的 SDK 偏好。不可用选项保留并标明状态，效果以真实排版为准。

- 「操作设置 → 自定义操作」的预览和分派使用同一套分区。Web 使用 [reader-bindings.ts](../apps/web/features/reader/v3/reader-bindings.ts)，Android 和 iOS 使用 [ReaderComfortPolicy](../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader/domain/ReaderComfortPolicy.kt)，布局矩阵与默认翻页键来自设置契约。
- 通用预设沿用 `interaction.tapZones`。旧 `reversed` 仅交换预设中的上一页与下一页，`disabled` 为仅显示菜单。通用九格和按键沿用 `epub.comfort.zones`、`keys`。旧完整九格逐格保留，空字符串表示继承，`none` 表示无操作。各格式覆盖保存在 `epub.comfort.profiles`，显式选择格式预设时从该预设开始叠加本格式的格子。
- 漫画本书基础分区沿用 `comic.tapLayout`，跟随阅读方式时使用。逐格阅读使用通用预设，忽略自定义格子。按键优先级为格式绑定、通用绑定、已启用的默认键。屏幕唤醒独立于操作同步，按书保存的漫画布局不参与设备间复制。
- 自动阅读仅保存各格式的间隔与速度。导航使用临时布局，暂停时保留，结束时恢复手动布局。手动修改阅读方式结束本次自动阅读。竖排定时前进一屏。文本阅读固定开启的滑动只参与当前呈现，复制操作设置时仍保存漫画和 PDF 的滑动偏好。
- `preservePublisherStyles` 控制出版方字体、间距、缩进和对齐。主题、字号、页面几何和阅读模式仍归 Reader。Android 墨水屏模式只覆盖本地外观和动效，保留主题及翻页偏好。
- 页宽按 CSS px、dp、pt 解释。可用宽度不超过 640 时铺满并停用宽度选择，宽屏只约束居中的内容容器。滚动模式按[导航契约](../packages/reader-contracts/reader-navigation-policy.json)移动可见区域。字体变化由 Readium 重新排版和定位。

## 音频会话

四个 Tab 共用根级 `audio.now-playing`。仅用户明确开始或继续才发声。冷启动、认证和中断恢复保持暂停。收起、返回、切 Tab 不释放引擎。进入 Reader 隐藏迷你播放器。新资源 bootstrap 和播放源均就绪才切换，失败保留原会话。

有声书按音轨播放，内嵌章节独立。缓冲时可暂停，结束可重播。停止先保存再释放，系统 Stop 只暂停并保存。睡眠计时不跨进程恢复。网络失败时只可切到账号、授权版本、书、资源、资产和原始长度均匹配的完整副本。损坏或缺失时提示重试，不擅自重下。

## 本地图书朗读

可重排图书复用原件、正文、章节和设置。从首个可见正文块起听，按句保存完整 Locator。语速、音色和语言随 V6 保存。音色是否联网取决于系统引擎。刷新、恢复阅读和打开分享链接均不自动播放。

| 平台 | 发声与控制 |
| --- | --- |
| Web | Readium 内容迭代器与 Web Speech API。站内导航可用迷你播放器，关闭或刷新结束，继续时可能重读当前句。 |
| iOS | TtsSessionController、PublicationSpeechSynthesizer 与 AVTTSEngine，复用系统媒体命令和底部播放栏。 |
| Android | TtsNavigator 接入 Media3，普通有声书仍用 ExoPlayer。TXT 按模板段落 ID 取文。详情起听等待首次定位完成再播放一次。 |

朗读和暂停期间默认以语音位置为准。暂停后启动自动阅读，浏览位置接管进度，当前会话保留朗读断点。继续朗读时先回到断点，再恢复语音进度。回书可恢复跟随，结束后视觉阅读接管进度，不自动标已读。切换播放源、停止、账号或原件失效时释放相应资源。
