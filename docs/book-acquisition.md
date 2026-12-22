# 图书获取架构

## 分工与数据流

文件完整发布到书库后才请求扫描。直接复制到书库的文件仍由磁盘监听和现有对账流程发现，无需补建传输任务。书源和下载器均不写图书、章节、封面或阅读进度。

```mermaid
flowchart LR
    S[图书源契约] -->|DownloadDescriptor| D[下载队列]
    H[HTTP 链接] --> D
    D --> T[HTTPX 暂存]
    W[Web 上传] --> P[SaveUploadedFiles]
    F[手机 /t 专属链接] --> G[WiFi 会话校验与接收]
    G --> W
    T --> P
    P --> B[(书库磁盘)]
    P -->|仅已保存的路径| R[RequestLibraryScan]
    B -->|监听与对账| R
    R --> I[现有扫描和图书导入消费者]
    I --> Q[路径对应的资源结果]
```

Web 批次使用既有 multipart 接口。后台 HTTP 任务由现有 DownloadQueueWorker 领取，HTTPX 在每次跳转时按已保存的网络代理快照路由。下载先写入存储根目录下的 `transfers/downloads/{taskId}.part`。完整响应经现有上传发布器复制到目标文件系统的临时文件，刷新数据后更名。跨卷无需直接重命名，发布期间可能同时占用两份文件空间。导入容量、文件识别、偏好与同名处理沿用已有流程。

单文件请求父目录直接子项，同目录范围合并。目录交接契约可表达子树，目录聚合和后续发现归 Imports。Web 上传失败时只登记已发布的部分。MCP 保持自身授权、分块、严格同名和持久阶段，文件结果与普通传输共用路径查询。

## 数据库与迁移

```mermaid
erDiagram
    Source ||--o{ SourceSearchRecord : discovers
    Source o|..o{ DownloadTask : sourceId
    SourceSearchRecord o|..o{ DownloadTask : searchRecordId
    Library o|--o{ DownloadTask : targets
    User ||--o{ WifiSession : opens
    Library ||--o{ WifiSession : targets
    WifiSession o|..o{ DownloadTask : wifiSessionId
    DownloadTask ||--o{ TransferFile : publishes
    TransferFile ||--o{ TransferImportLink : tracks
    LibraryImportTask ||--o{ TransferImportLink : registers
    Library ||--o{ LibraryImportTask : owns
    Library ||--o{ LibraryBook : catalogs
    LibraryBook ||--o{ LibraryReadableResource : contains
    LibraryReadableResource ||--o{ LibraryResourceAsset : contains
```

- `0064_transfer_files` 接在 `0063_login_account` 后。启动沿 Alembic 版本链升级，SQLite 批量变更 DownloadTask。来源虚线是既有逻辑引用。旧任务来源标为 LEGACY，原标识、状态及路径保留，不推断历史用户和目标库。
- Source 的 acquisition 类型与元数据源隔离。SourceSearchRecord 以来源和外部标识唯一，更新版本、远端时间、最近发现时间及获取描述。配置中的凭据使用引用。
- DownloadTask 保留原表名。新请求保存发起人、书库、相对目录和传输进度。同一用户的非空 requestId 对应一次请求，参数冲突返回错误。上传批次、单个 HTTP 下载分别建立父任务。
- TransferFile 记录文件名、暂存路径、发布路径、文件身份和阶段。TransferImportLink 以成品和扫描任务组合唯一，将同一次登记的文件关联到同一 requestId。扫描任务与关联共同提交，历史关联随对应任务或文件删除而清理。
- 备份包含来源、远程记录、任务、成品和扫描关联。传输记录不能替代实际磁盘文件。回退迁移会丢弃新增表和字段，仅用于隔离环境验证，生产升级前按现有流程备份。

## 上传中心和 WiFi 传书

首页和书库的「＋」打开 `/transfers`，原书库筛选条件随返回链接保留。管理员可以在 `/admin?page=import` 使用同一个传输中心，在目录整理中预览移动并提交任务。本机和手机共用多文件、目录选择和批次反馈。浏览器提交按顺序配对的 `files`、`relativePaths`，旧客户端未传路径时仍按文件名保存。原 `POST /api/books/import` 在扫描 `taskId` 之外返回 `transferId`。发布失败时错误详情附带已登记的传输 ID 和未保存的文件，当前页面可以仅重传这些文件。扫描登记失败可单独重新扫描。

迁移 `0065_wifi_session` 追加 WifiSession 和 DownloadTask.wifiSessionId。授权表只保存链接摘要，图书备份不导出会话。任务保持逻辑关联，结束授权不会清除传输记录。

1. 发起人在已登录的上传中心指定可访问的书库目录，调用 `POST /api/transfers/wifi/sessions`。切换目录时用 replaceId 在同一事务内结束旧链接。会话列表和单条状态通过同一路径 GET 查询，发起人可用 DELETE 结束指定会话。浏览器刷新沿用当前标签页的链接，其他标签页创建的链接也可以在此结束。
2. 二维码使用当前站点和部署前缀。站点是 localhost 时可选服务器网卡地址，手机需要能够访问相应站点。授权串位于 `/t#…` 的片段中。发送页用 X-Wifi-Token 和本标签页随机生成的 X-Wifi-Client 访问 `GET /api/wifi/sender` 和 `POST /api/wifi/upload`。手机查询只返回自身批次，不能通过表单更改目标目录。
3. 服务端在读取请求体前登记接收任务。接收中进度按 multipart 流量计数，接收完成后改用实际文件大小。连接指示来自最近的页面轮询，与链接是否有效分开。结束会话立即停止接受新请求，已接收的请求继续发布及导入，发送页仍可读取本次结果。
4. Web 和 WiFi 共用校验、发布、扫描和入库结果查询。传输列表按页返回批次状态，展开时查询文件、实际保存路径及图书结果。目录漫画和多音轨有声书交给既有磁盘识别与聚合流程。
5. 书库内保留图书身份的移动会随索引更新一并调整已发布文件的定位路径。系统用原路径、设备号、文件系统节点号、大小和修改时间核对发布凭据。匹配后，传输详情与重新扫描使用新路径，原始上传名和接收目录保持不变。手机发送页只显示本次提交的文件名与目录结构，避免暴露接收方整理后的路径。

## 状态和恢复

```mermaid
stateDiagram-v2
    QUEUED --> TRANSFERRING
    TRANSFERRING --> PAUSED
    PAUSED --> QUEUED
    TRANSFERRING --> TRANSFERRED
    TRANSFERRED --> PUBLISHING
    PUBLISHING --> PUBLISHED
    TRANSFERRING --> CANCELLED
    TRANSFERRING --> FAILED
    PUBLISHING --> FAILED
    FAILED --> QUEUED
```

对外 transferStatus 表达传输结果。物理状态 downloaded 表示已保存，importing 表示已向扫描队列交接，两者对外均为 PUBLISHED。Web 接收后进入发布阶段。接口按成品返回 scanStatus、importStatus、bookIds 和 errorCode，批量查询资源、资产、活动任务和元数据。扫描成功后仍可能等待 CONTINUE_SOURCE 或 IMPORT_BOOK。

- 暂停或取消会中止活动 HTTP 请求。续传以暂存文件实际长度为准，使用强 ETag 或 Last-Modified 与 If-Range。206 验证区间和版本，200 从头写入，无法验证时重新获取完整内容。无响应长度时以正常结束为准。
- 执行器重启时恢复已绑定书库和用户的中断任务。完整暂存文件凭文件身份复用。发布结果待核实时比对设备、文件号、大小和修改时间。无法确认时记录 PUBLICATION_UNCERTAIN 并保留现场，不重复发布。
- SCAN_REGISTRATION_FAILED 表示成品已保存，使用 rescan。解析失败同样保留原文件。导入状态遵循既有解析器，例如坏 CBZ 会失败，EPUB 缺少可读元数据仍可能建档。入库成功不代表 Reader 已验证正文。
- 外部下载器提交回执和种子描述文件不作为成品。本阶段没有外部下载器完成跟踪。

## API 与操作

所有地址以 `/api` 为前缀，沿用登录会话及书库授权。传输列表和详情按用户与当前可见书库查询。旧 `/books/import` 和 `/download-tasks` 保持各自响应契约。

| 方法和路径 | 用途 |
| --- | --- |
| GET /sources | 读取获取源摘要，不返回凭据 |
| GET /sources/capabilities | 获取四种协议及实际可用性 |
| POST /transfers/http | 提交下载，返回任务详情 |
| GET /transfers?page=1&pageSize=30 | 只查任务摘要 |
| GET /transfers/{id} | 查询任务及成品 |
| GET /transfers/{id}/files | 查询成品和对应图书结果 |
| POST /transfers/{id}/pause、resume、cancel、retry | 操作 HTTP 任务 |
| POST /transfers/{id}/rescan | 重新登记已发布文件的扫描 |

提交 HTTP 请求示例

```json
{
  "libraryId": "library-books",
  "targetDirectory": "网络下载",
  "url": "https://example.org/book.epub",
  "filename": "book.epub",
  "requestId": "client-request-id"
}
```

客户端保存 data.id，查询详情直到成品的 importStatus 到达终态。用 bookIds 导航到图书，传输失败时查看 errorCode。新请求使用新的 requestId。

## 扩展方式

1. 从 `modules/sources/public.py` 接入 SourceProvider。OPDS 映射分类和 Acquisition Link，RSS/Atom 映射 GUID 和 Enclosure，HTTP JSON API 映射请求参数、字段路径和下一页，WebDAV 映射目录相对路径及 ETag。
2. 返回 SourcePage 和 SourceCursor。以稳定 external_id 标识资源，在 version 中表达修订，使用 Acquisition 描述可获取版本。提供方声明实际支持的能力。当前四种协议都只提供契约，available 为 false。
3. 由 acquire 调用提供方解析链接、登记资源、生成 DownloadDescriptor，再通过 TransferRepository.enqueue 交给 HTTP 下载任务。协议实现不自行保存书库文件。
4. 新的跨设备上传适配器通过 TransferSession 表达用户、目标库和目录，复用上述批量发布及登记流程。

## 验证入口

`apps/api-python/tests/integration/modules/download/test_transfers.py` 使用临时 SQLite、真实本机 HTTP 服务和现有导入消费者验证上传、下载、中断、权限、资源读取、迁移与恢复。既有 MCP 上传、扫描、目录隔离及代理测试覆盖共享边界。
