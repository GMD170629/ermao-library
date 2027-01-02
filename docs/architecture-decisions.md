# 现行架构决策

[代码入口](business-code-layering-and-refactoring.md) · [工程规范](engineering-standards.md) · [测试策略](testing/test-execution-policy.md) · [发布与版本](#发布与版本)

## 数据库与能力边界

ADR 0001、0005、0023

- `app/db/sqlite.py` 管连接与 PRAGMA，`app/db/runner.py` 在启动时校验并升级。空库初始化到 head，已知祖先沿版本链升级。未知版本或无版本的非空库拒绝启动。
- 运行连接锁等待上限 30 秒。每条 SQL 的等锁、执行和取结果共用 30 秒活动数据库时间，executemany 的全部绑定共用一次预算。语句间停顿不计。写入分批每批至多 900 个绑定参数，写事务超过 100ms 记录完整耗时和 SQL。事务边界见[工程规范](engineering-standards.md#数据库与受控遗留-sql)。
- 认证 GET 只读。`/api/auth/me` 只提示续期，由 `POST /api/auth/session/refresh` 执行。Reader bootstrap 不修复导航。元数据修改在事务中显式登记 OPF 写回意图，通过独立租约和 CAS 执行，不靠 ORM observer 触发。

## 书库身份与有声书

ADR 0003、0018–0020、0022

`Library → SourceNode → Book → ReadableResource → ResourceAsset`。SourceNode 是相对路径快照，只用来管理物理路径。Book 管可见性、授权与元数据，Resource 管阅读与进度，Asset 管真实文件、顺序和传输。`Asset.path` 可空，不用下载 URL 补齐。路径逐段精确比较，不放宽大小写或 Unicode 差异，不跟随符号链接。

[平铺和卷册](library-root-layout.md)决定归属。有声目录只聚合直属及经过透明碟目录的音轨，只有普通子目录音轨的父级保留为导航节点。独立音频不按名称分组。按消费者适用的机器契约处理音轨数。只统计 READY TRACK，任一时长未知则总时长未知。优先展示唯一且有意义的内嵌音轨名，否则用文件名。

## 图书获取与传输

- `sources` 给出远程身份，`download` 获取并发布成品，`imports` 扫描入库。Web、WiFi 和 HTTP 复用发布与局部扫描。文件完整落盘后，扫描请求与成品关联一起提交。批次部分失败只登记已发布项。`PUBLISHED` 表示文件已保存，另查 scanStatus、importStatus 和 bookIds。登记失败或解析失败保留原件，重新扫描不重复下载。
- HTTP 下载复用 DownloadQueueWorker，每次跳转按代理配置选路。暂停或取消中断活动请求。用实际暂存长度和强 ETag 或 Last-Modified 发 If-Range。206 核对范围与版本，200 从头写。重启按设备号、文件号、大小及修改时间核实发布，无法确认则保留现场并报 `PUBLICATION_UNCERTAIN`。
- WiFi 传书由上传中心绑定已授权目录，`/t` 发送页只看本标签页的批次。授权串在 URL 片段，服务端只存摘要。读取请求体前登记任务，接收后以实际字节计量。切目录原子替换授权，撤销阻止新请求，已接收批次继续。传书与[登录配对](design/mobile-login.md)独立。

## 扫描与导入

ADR 0018、0021、0029、0030

### 触发与执行

1. `RequestLibraryScan` 统一接收扫描。文件事件按 5 秒静默窗合并，持久入队后按事件版本确认。普通文件查父目录直属项，新目录递归，聚合资源提升到资源目录。监听启动不枚举全树，监听故障不阻止 Worker。
2. 启动及周期全库对账默认开启，每 24 小时一次。`libraryScan.intervalMinutes` 取 1440 或 0。发现同库正在排队或运行的扫描或导入时跳过本次，对账周期照常推进。关闭不影响手动、上传或监听入口。
3. `LibraryImportTask` 单消费者按创建时间和 ID 领取 SCAN_LIBRARY、CONTINUE_SOURCE、IMPORT_BOOK。每次请求独立，同一传输 request_id 可去重。任务只从 QUEUED 到 RUNNING，再到 SUCCEEDED 或 FAILED。运行中新事件、再次导入都建新任务，不扩大旧任务、自动重排或补写成功。
4. 成功收尾失败时仅在干净上下文尝试一次 FAILED 收尾。仍失败则记录基础设施错误。重启把孤立 RUNNING 标成 WORKER_INTERRUPTED，不重放。旧任务失败或扫描缺口不阻塞独立任务。

### 发现与清理

- 每批至多 200 个目录项，事务外枚举，短事务提交。`scanSeenGeneration` 表示本轮观察，`observedAt` 只随属性改变。完整枚举后才按页清理未见项。访问、探测或迭代失败保留对应目录并报告失败，已登记的独立 Book 可继续。
- 已有索引的根目录意外为空时，默认保留并报 `EMPTY_LIBRARY_PROTECTED`。每库 `allowEmptyLibraryCleanup` 只放行确认读空的情况。局部扫描也要检查根目录。新建空库正常完成。
- 同一轮每本书只登记一次。单文件、图片目录、音频目录共用 Book 内资源步骤，超过 128 个按 ID 分页，保持同一运行任务。必要的成员集合由本次执行完整枚举。隔离坏资源后继续，其余有效结果保留。本次必要步骤失败则任务失败，其他卷的历史失败不计入本次结果。

### 读取与识别

- `scanContextVersion` 跟踪 sidecar、指定封面与配置。`Asset.processedSourceVersion` 记录实际读取的大小、纳秒 mtime、适配器身份、版本和格式，与资源结果一起提交。文件前后变化拒绝过期结果。新任务复用版本匹配的成功产物，缺失或失败时重做，登记强制重导不清除旧成功结果。
- 导入只探测属性、元数据、目录、封面和必要页码。每文件结构累计 8 MiB、元数据文档 2 MiB、指定封面 20 MiB、编码样本 4 MiB 加 3 字节。预算用完保留已知值，不拒绝整本书。禁止全文扫描、全页预检、逐包计数或失败后全文修复。READY 仅表示可尝试打开。
- PDF 不恢复损坏索引或猜页数，TXT 不查尾部 NUL，FB2 读到 description 结束，MOBI 按记录表取信息。ZIP/CBZ 读中央目录，RAR 不提取成员。音频不执行 ffprobe，信息未知记 null。真实成员在读取时校验，坏页保留位置。
- Book 按用户配置逐字段合并 OPF、内嵌数据与路径。仅单个启用资源时继承其候选，保护手工编辑及主动清空。名称从自身提取，不猜父目录。提交时复核文件版本、修订、编辑时间和来源优先级。本地识别、联网整理和任务状态分开，元数据修订不参与任务调度。
- 联网识别确认的主条目及关联条目按顺序保存到对应 Book 或 Resource 的 `externalEntries`。每项以 `providerId` 和原始字符串 `externalId` 标识，搜索预览和 AI 推断不建立关联。手动搜索沿用用户输入，应用时可只保存关联。
- 后台设置决定哪些书入队。已关联的书再次整理或重试时，只补缺失且未受保护的字段。本地识别保留已有值和可用封面。联网补全按来源优先级和字段能力读取已关联的条目，写入前复核关联是否改变。显式“重新识别”可重新搜索。封面下载失败时保留确认的条目和已写入字段，整理任务记为失败。
- 新来源（含有声书）可以实现 `lookup(external_id, *, config, automatic_request_gate)`，按 ID 返回包含同一 `id` 的标准候选字段。插件在发起自动请求前沿用来源的请求间隔。清单的 `fields` 声明可补全字段，`entry_url_template` 可提供带 `{id}` 的公开条目地址。详情页按站点显示名称和 ID，没有公开地址时只显示文本。
- 图片目录与 PDF 缺封面时只尝试首图或物理首页，失败不阻止导入。Book 无自有封面时只检查按路径排序的首个可读资源，无效用占位。导入与重生成共用规则，GET 不写。新封面先发布版本再提交引用，失败保留旧版。页面预览生成 7 天后失效，命中不续期，启动后及每 24 小时清理自身过期文件。

## 自动化 MCP 接入

ADR 0031 · [客户端配置](../examples/mcp/README.md) · [附件调用](../examples/mcp/attachment-uploads.md)

### 授权

- 服务默认关闭。官方 SDK 在实际部署前缀下提供 `/api/mcp`，支持 HTTP 和 HTTPS。公开地址用于生成配置，不校验 SDK Host/Origin。自动化 Bearer 仅用于 MCP，授权管理使用本人 Cookie 会话。每次调用和后台发布前重新核对用户、服务、有效期、撤销、能力和书库范围。
- 能力为 `system:read`、`system:manage`、`books:write`、`shelves:write`、`files:upload`、`files:modify`。基础查询必选，全局配置、队列和日志仅系统管理员可见。界面默认勾选可授权项，API 省略 scopes 仍只读。新建默认 all 动态取当前可访问书库，历史及省略范围的旧请求保持 selected。跨库核对两端，不扩大冻结方案。
- 只可修改本人有效授权，保留 ID 和令牌。默认 90 天，PATCH 省略 lifetimeDays 保持原期限，null 表示长期，指定天数从保存时算。关闭服务后仍可编辑或取回有效配置。新增能力须当前开放，历史授权不自动扩权。
- 新令牌保存认证摘要及与用户和授权绑定的 AES-GCM 密文。独立持久化和备份 `storage/secrets/automation-token.key`。密钥为 32 字节普通文件，原子创建并核实文件身份，已有密文时不得补造丢失的密钥。仅本人有效会话可 reveal，响应 no-store，列表和审计不含明文。面板关闭或切换即丢弃。撤销清密文，历史摘要不能还原。

### 上传与原文件操作

- 系统元数据更新只改数据库，格式写回单独授权。覆盖受保护字段要指明字段和修订。写回复核内容保真、来源身份、授权与路径，尽力保留文件属性，更新修改时间使缓存失效。
- `begin_upload → upload_chunk → complete_upload` 传原始附件字节，Base64 分块，单块 256 KiB。每授权最多 20 个未完成上传，最后有效传输后 24 小时过期。落盘并提交后才确认偏移。书籍用 files:upload，展示封面用 books:write，完整替换用 files:modify。独立封面上限 12 MiB。清理只删自身暂存，取消只影响未开始发布的项。
- 网页与 MCP 共用 imports 保存、library 移动删除和扫描收尾。MCP 新增拒绝同名覆盖，网页沿用默认行为，完整替换沿用上传校验。系统命令执行移动，检查源已离开且目标存在。永久删除用 unlink 或 rmtree，目录包含执行时全部内容。卷册删除无需确认名称，整书删除保留 `DELETE_SOURCE_FILES`。
- 仅移动整书或完整卷册。整书移动后仍独立成书时更新路径、父节点及归属，保留身份、进度和关联。卷册或结构变化时清旧索引并扫描源和目标，重建身份。预览冻结策略和结构版本，执行前结构已变需重新预览。旧计划不套新语义。
- 文件任务逐项领取、互斥和提交，保留幂等键与实际阶段。失败、中断或待恢复项不阻塞其他项，不自动重放或回滚。移动成功但索引失败须核对，扫描失败不重做文件操作。保存、扫描、入库分别报告。

## 原生客户端与会话

ADR 0006、0015、0020 · [登录与切网](design/mobile-login.md) · [移动界面](mobile-app-development-global-guidelines.md)

- 后端 compatibility 提供 serverIdentity，协议及最低客户端为 3，Reader schema 为 5，Library schema 为 1。能力标记不替代授权。KMP 持有服务器、Cookie 和验证记录。Android 用 Keystore/AES-GCM，iOS 用 Keychain AfterFirstUnlockThisDeviceOnly。普通快照不存密码或 Cookie。系统 TLS 默认开启，仅原生端用户确认风险后可对单一 profile 例外处理。
- 成功 /me 后原子保存 profileId、serverIdentity、用户、授权快照及版本、lastValidatedAt。首次无记录需在线验证。冷启动匹配时先恢复 Shell 再后台核验，不另设离线期限。网络、超时、TLS、5xx 或解析失败保留已恢复界面。401、账号停用或确认实例变更清除对应 Cookie、验证记录和私有界面。退出、删除服务器、改地址、恢复系统 TLS 清验证记录。
- 私有数据按 serverIdentity、userId、authzVersion 隔离。[移动端离线阅读](design/mobile-offline.md)在 KMP 持久化授权实体，从本地书目、有效下载和阅读进度生成首页、书库、筛选、书架与详情，不持久化整页 GET 响应。精确阅读位置另按 Reader v5 隔离。

## 服务端账户头像

`avatarImageUrl` 用于展示，`avatarUrl` 仅标记自定义上传。认证 GET `/api/auth/avatar` 只读，返回上传图片或内置无损 WebP，缓存策略 private, no-cache。旧服务端缺字段时只用已有自定义 URL，加载失败留空。

## Reader 原件与章节

ADR 0009、0012、0014、0016、0025

- 可重排资源用 DOWNLOAD_ORIGINAL。完整下载已授权资产，校验身份、版本及长度，原子发布后本地打开。只持久化原件，派生 Publication 仅在内存中。漫画按 manifest/page 交付，音频走播放器。
- 原生 `DownloadResourceRuntime` 负责去重、续传、校验和登记，按授权、资源、资产、版本、长度隔离。Web 用账号隔离的 IndexedDB，每块至多 1 MiB，发布事务核对授权代次。取消、截断或旧账号写入不得发布。HTTP 与 HTTPS 均校验章节和 MOBI WASM 的 SHA-256。
- 详情的 reading-units 按 assetId 缓存。`EnsurePublicationNavigation` 解析当前已授权原件，原子写入导航和成功标记，空目录也标记成功，资产变动或删除使其失效。Reader 自行从原件获取阅读顺序，双方共用[章节核心](mobile-reader-architecture.md#统一章节核心)。

## Reader 安全

ADR 0026

[reader-safety-policy.json](../packages/reader-contracts/reader-safety-policy.json) 独占格式、预算、规则、动作、错误及消费者范围。适配器只检测事实并执行生成决策，不添加私有门槛。TS、Kotlin、Python 和 C 使用生成绑定，iOS 通过 KMP 使用。

- 默认 ALLOW。明确危险的主动内容在内存 SANITIZE，局部损坏用 BLOCK_RESOURCE，整书拒绝按 REJECT_PUBLICATION。未知声明不自动判危险。禁外部实体解析，内部文本按预算转义展开，其余引用保留字面。阻止越根。原生 ContainerAsset 在打开前和懒读时执行同一防护，重开重新检查。
- Web 与后端仅在新导入时按 `IMPORT.SOURCE_MAX_BYTES` 对每个源文件复核实际字节，2 GiB 含等值，不累加目录或批次，不追溯旧书。阅读不新增容量、数量或展开比准入。原生沿用对应消费者额度。快照预算只管闲置缓存，大快照在最后租约结束后释放。保留真实引擎、资源和完整性错误。
- 语义变化更新策略版本和受影响的 normalization 标识，重生成绑定，运行 [生成检查与边界检查](../packages/reader-contracts/package.json)及受影响消费者的[一致性验证](../packages/reader-contracts/README.md)。核对动作、终态、语义投影、无危险副作用及原件不变。诊断变化不重置进度。

## PDF 原件物化与串行执行

ADR 0027

- Web pdf.js 在线 Range 首屏无需整书。原生 PDFium 使用 KMP 校验文件内正 Long 区间，拒绝溢出和越界。每段 HTTP 至多 1 MiB，要求 206 和强版本校验，易失缓存至多 8 MiB。
- 请求整书、工作集超缓存或会话所需区间覆盖全文件时，PdfRangeLoader 返回 `CompleteOriginalRequired`。离开执行器后加入同账号同版本唯一下载，校验完成后在原 document handle 原子切换本地源，关 loader、清缓存、重试原步骤。保留页面，丢弃旧响应。关闭只取消自己的等待与渲染。
- 物化失败、版本或账号改变、本地读取失败即终止本次操作，同一会话不重复物化或退回 Range。所有 PDFium 调用含初始化及关闭按进程串行。网络、准备文件和等待在执行器外，同步回调只登记范围或读缓存，不重入。主线程只更新状态和图像。

## Reader v5 进度

ADR 0028 · [客户端位置与书签](mobile-reader-architecture.md#位置与书签)

1. `ReaderPositionReport` 分开保存引擎 Locator 和 presentation。前者是完整不透明 JSON 对象，紧凑 UTF-8 至多 64 KiB，保留空值、未知字段。后者独立提供百分比、章节、页和播放信息。服务端不解读锚点，书库不反推位置。进度日志不含 Locator 或正文。
2. 先原子保存完整报告与最新待发 mutation，再上传。重试用相同 UUID 和内容，确认只清对应项。服务端在事务内分配 revision。同一操作重试先查回执，返回原 revision，同 ID 不同内容报 `READER_PROGRESS_MUTATION_REUSE`。同一用户、同一资源的每次新上传都按服务端提交顺序覆盖旧进度，包括离线补传和回读。写入不比较设备、采集时间、百分比或先前版本，不要求选择位置。
3. 显式目标、本机待同步位置优先。打开已验证的本地文件时直接使用本机最近确认的完整位置，无记录从开头开始。远程打开使用 bootstrap 返回的位置。对已下载且没有待发进度的资源，同步服务在远程修订变化后补齐准确位置。SDK 无法恢复时报 `LOCATION_RESTORE_FAILED`，不修补或覆盖原值。远端更新不移动已打开的会话，进度保存失败不阻断打开和关闭。

## 发布与版本

仅在用户明确要求时运行本地测试，普通发布、快速发布和 Beta 均适用。不安装 Git 钩子。版本、来源、构建、签名及发布制品校验仍按各自流程执行。

- 仅按本次明确授权发布。默认普通服务端发布，只有明确要求快速发布才选 code-only。Android 单独选择。根 `package.json` 为版本源，同步全仓版本、双语说明和索引，执行 `pnpm release:validate`。
- 说明按新增、修复、注意事项及 Added、Fixed、Notes 排列，用二级标题，条目从 1 编号，空节省略。只写用户能感知的变化和必要操作。普通发布也提供在线更新。仅当现有安装器不能替换所需镜像内容时，提示用户更新 Docker 镜像或 fnOS 包。
- 冻结后同步远端 main 和 develop，优先快进，分叉只合并一次。两者与 `v<version>` 指向同一发布提交。按用户要求执行[本地检查](testing/test-execution-policy.md#本地提交与发布检查)。已公开标签和制品不可移动或覆盖，程序修复发补丁版。
- 正式 tag 触发 fnos-package，同次运行只构建一次。按不可变 artifact ID 和镜像 digest 发布。先匿名核验 GHCR 每架构 OCI 制品及全部 blob，再核对草稿附件与摘要，按模式推广镜像、公开 Release，最后同步 feed 并核对版本、分支、标签和日期。自动校验通过后直接发布，失败只恢复失败阶段，不重建成功制品。

### Android 安装包与组件分发

- GitHub 正式 Release 的 Android 附件只允许主程序 `ermao-library-vX.Y.Z-android.apk` 和同名 `.sha256`。禁止上传 OCR、翻译等功能分包及其校验文件。上传步骤逐项列出主包和校验文件，禁止用通配符收集 APK。草稿出现多余附件即停止发布。
- 两个分包只发布到 `ghcr.io/gmd170629/ermao-library-updates`。签名后核对主包内固定的分包摘要，用版本和主包 SHA-256 定位 OCI 清单，匿名回读两个 blob 并验证长度、摘要后才能公开主包。发布和重新同步说明都应校验主包与清单的对应关系，保留清单摘要及三个包的分块索引。
- 服务端按索引中的 SHA-256 读取 GHCR 组件，完整下载和增量下载使用同一来源。禁止从 GitHub Release 拼接组件地址。切换存储位置时先核实旧版客户端、服务端和已安装组件的兼容性，再清理旧附件。

### 发布选择、并行与缓存

- 普通模式交付服务端镜像、应用包与 FPK。用户要求冻结候选测试时，按指定范围执行后端、原生章节库和所选目标的检查与设备验收。服务端与选中的移动任务并行，全部成功才汇总。受信任正式 tag 才可写发布缓存，缓存按架构分开。按实际运行记录耗时，区分本地验收和远端制品核验。
- 未选 Android 时跳过工具链、签名和 APK 交付。选中后不得静默降级。自动 tag 使用 `release/requests/stable-X-Y-Z.json`，targets 包含 android，目标 github-apk，核对版本与构建号。先冻结 sourceCommit，再单独提交唯一请求并在 origin/main 接纳。修订使用新编号，保留历史。手动 tag 的 build_android 与已接纳请求互斥。iOS 不走此入口。
- Stable 与 Beta 使用独立包名及签名，私钥在仓库外备份，凭据不进命令、PR 或日志。Stable 保持签名并递增 versionCode，APK 做 16 KiB 对齐、签名、验证、复查与 SHA-256。签名冲突卸载须用户授权。Beta 仅从 develop 手动选择 mobile，先验证新附件再更新 android-beta，不进 Latest 或正式 feed。

### 快速应用更新（code-only）

- 默认递增补丁版本。索引 serverUpdate 指定 mode、已发布稳定祖先 baseVersion 与不可变 runtimeImage。连续快速版沿用摘要，追溯完整镜像种子。冻结后执行 `node scripts/release-mode.mjs --published-base`。
- 固定运行时、入口、安装器、依赖协议实现或镜像原生库等环境变化须完整发布。应用、依赖及新增迁移可随包交付，验证已发布 schema 到 head 的升级。不得修改已发布迁移。
- 门禁包括版本和说明、资格、AMD64/ARM64 既有镜像内构建、完整制品和依赖身份、远端完整性。交付完整应用与目标依赖清单。下载、安装、浏览器和重启验收不属于快速发布门禁，不把构建成功表述为运行验收。
- 仅发布双架构应用更新，不推广镜像或生成 FPK、APK、IPA。新安装先用最近完整版本再在线更新。

### 在线更新的 SHA-256 校验与安装保护

管理员下载只准备，确认后才安装。按系统和架构从官方源取包，保留 OCI 摘要引用。更新源校验清单，下载后和安装前分别对照清单核验文件 SHA-256。摘要缺失、非法或不符停止替换。忽略未知扩展字段，描述性大小、环境指纹和旧计划摘要不影响安装资格。

保持目标绑定、互斥、安全路径、文件归属、解压范围、取消和失败保护。安装前从已校验归档重建临时目录，协议 2 按本地记录和目标清单安装差异依赖，不扫描保留项。发布打包器仍严格校验布局、环境和依赖。

### 更新程序不管理数据库

更新器只负责停旧服务、替换代码及依赖、启动服务。数据库由应用启动时检查和迁移。更新器不连接、备份或预检数据库，不自动回滚。手动备份与历史备份保留。

### 简化更新与启动链路

停机前可靠写入请求和执行标记，失败保留旧服务。实际替换失败时禁止启动部分替换的程序。日志、归档和辅助记录失败只提醒。依赖结果写入失败保留未完成标记，阻止用旧记录增量更新。applied 表示已替换并发起启动，页面按请求和实际运行版本确认，页面超时不影响服务。

### 更新失败后的容器重启

不重放历史请求。归档失败时仍启动，但本次不消费在线安装。相同镜像记录有效且无未完成替换时保留在线版本。镜像变化、记录缺失或损坏、替换未完成时用当前完整镜像重新同步后启动，可能覆盖较新的在线版本。
