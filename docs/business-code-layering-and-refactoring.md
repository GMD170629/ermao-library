# 运行与代码入口

## 运行入口

| 环境 | 从仓库根目录启动 |
| --- | --- |
| Windows | `start-windows.cmd` 或 `pnpm dev:test:windows`。日志与 PID 在 `.tmp/windows-dev`，Ctrl+C 停止服务。 |
| macOS、Linux | `scripts/dev-test.sh` 在 API 与 Worker 启动前构建并验证 libmobi 和章节核心。外部构建可指定 `ERMAO_MOBI_CORE_LIBRARY` 与 `ERMAO_CHAPTER_CORE_LIBRARY`。 |
| 手机浏览器 | `pnpm dev:ios` 调试页面，`pnpm pwa:ios` 调试生产 Service Worker。真机用电脑的局域网地址，注册 SW 需 HTTPS 或 localhost。用 `?debug=1` 打开调试面板。 |
| 生产 | [部署挂载](library-root-layout.md#部署挂载)后，`scripts/container-entry.py` 初始化 `STORAGE_ROOT/runtime`，由其中的 `scripts/start-unified-app.sh` 启动单端口网关、Web、API 和 Worker。 |

Windows 找不到解释器时，用 uv 按 `apps/api-python/.python-version` 安装到 `.runtime-windows/python`，将 `UV_PROJECT_ENVIRONMENT` 指向 `apps/api-python/.venv-windows`，在后端目录执行 `uv sync --extra dev --locked`。基础解释器移动后重建环境。独立启动见 [API README](../apps/api-python/README.md)。

## 从哪找实现

- [Web](../apps/web) 的 `app` 挂载路由，`features` 按业务组织，存量组件和适配器还在 `components`、`lib`。`features/transfers` 同时服务上传中心 `/transfers` 和手机发送页 `/t`。
- [后端](../apps/api-python/app) 从 `main.py` 与 `bootstrap` 追踪路由和依赖，从 `modules/<能力>/public.py` 查跨模块调用。`db` 管理模型与迁移，`worker` 运行后台任务。
- `sources` 负责书源，`download` 管传输和 WiFi 会话，`imports` 管发布和扫描，`library` 管图书、移动与删除，`metadata` 管格式写回。`publications` 负责解析和缓存身份，通过应用工作单元原子替换 Library 的导航投影。
- 单本图书的书架归属由 `shelf` 查询。`GET /api/shelves/navigation?bookId=…` 只返回本人普通书架的 `id`、`name`、`containsBook`，放在 `data.memberships` 中。省略 `bookId` 仍返回原导航。图书不可访问时返回 `BOOK_NOT_FOUND`，没有普通书架时返回空列表。
- `PATCH /api/books/{bookId}/shelf-memberships` 由 `library` 的 `ExecuteBulkShelfMembership.for_book` 授权并控制事务。必填的 `addShelfIds` 和 `removeShelfIds` 每组至多 500 个，两组不能同时为空或含重复 ID。只修改指定的归属，任一目标无效则全部回滚。返回的 `updated` 是实际变动数，零变动不新增操作记录。单书和批量操作共用 `ShelfBookMembershipPort`。
- [移动端](../apps/mobile) 的 `shared` 通过 ErmaoShared 供 Android Compose 和 iOS SwiftUI 调用。阅读规则在 [reader-contracts](../packages/reader-contracts)，共享原生核心在 [reader-core](../packages/reader-core)。
