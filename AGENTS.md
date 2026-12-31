# 二毛图书协作规则

以用户当前要求、机器契约和[现行决策](docs/architecture-decisions.md)为准。冲突时指出具体差异，旧计划、截图、测试和遗留代码不能覆盖新要求。新增业务、连接或使用限制须由用户明确提出。

## 修改与验收

1. 先复现或确认问题，查找现有入口、调用方、状态归属和测试。仅审计时不改应用，保留用户改动。
2. 在原职责位置修复直接原因。每条规则和流程只有一份实现，移动共用业务归 KMP。替换时迁移相关调用方，删除重复状态、旧接线和隐藏回退。临时兼容只委托现有实现，明确归属及移除条件。
3. 接口只查询、返回用例所需字段。改行为要追到网络、存储和恢复路径。删除行为要验证副作用消失。流式处理用未结束的慢响应验证提前消费和有界缓冲。
4. 仅在用户明确要求测试时，按指定范围和[测试策略](docs/testing/test-execution-policy.md)验证原失败和直接受影响的行为。修改代码、提交、推送、打标签和发布均不自动运行测试，不安装 Git 钩子。未要求测试时可核对变更与配置。范围明确且无新反例即停，交付说明改动、验证和缺口。不顺带重构、升级、格式化或新建通用框架。
5. 面向用户的变化覆盖 zh-CN 和 en-US，包括非界面输出。按场景说明操作、结果和出错后的下一步，保留用户内容原文。

## 按任务查阅

- Python、Web、数据库和重构见[工程规范](docs/engineering-standards.md)与[代码入口](docs/business-code-layering-and-refactoring.md)。
- 移动 UI、导航、构建与真机见[移动开发](docs/mobile-app-development-global-guidelines.md)，视觉值取自[设计契约](packages/design-contracts/visual-tokens.json)。
- 阅读、下载、PDF、进度与设置见[Reader](docs/mobile-reader-architecture.md)及其关联决策。安全规则只改[机器契约](packages/reader-contracts/reader-safety-policy.json)，不手改生成文件。
- 发布见[发布与版本](docs/architecture-decisions.md#发布与版本)，按本次选定目标执行门禁。

## NAS 部署与压测

源码、依赖与选定版本一致，数据只走产品流程与正式迁移，隔离测试也不手工改库或使用专用补丁。NAS 压测中，代码引起的失败、查询或数据库超时须保留单次原始证据，从正式源码定位，分提交修复、测试、部署复验后继续。不得放宽在线超时或重跑取成功。

## 已核实 NAS 连接（2026-09-28）

- 设备：FnOS；1Password 条目 ID：`zaykdrnwhpseud4cub6iruwmvm`。凭据按需读取，仅在任务进程内存中使用，不写入文件或输出。
- SSH：`192.168.50.4:22`；用户 `liumianti`，Docker 操作使用 sudo。按需读取凭据；一次认证后复用 SSH 会话完成后续操作，避免逐条命令重新连接或触发 1Password 授权。凭据读取与连接不要求在同一次进程或工具调用中完成。
- 2026-09-29 已在本机配置专用 Ed25519 SSH 密钥：`C:\Users\gamer\.ssh\id_ed25519_ermao_nas`；SSH 别名 `ermao-nas` 写在 `C:\Users\gamer\.ssh\config`。`ssh -o BatchMode=yes ermao-nas` 已免密实连。
- 2026-12-19 已实测，同一 FnOS 的 `liumianti` 可直接使用 `sudo -n /usr/bin/docker` 和 `sudo -n /usr/bin/docker compose`，无需读取 1Password 凭据。权限按命令配置，可用 `sudo -n /usr/bin/docker ps` 检查，通用 `sudo -n true` 的结果不能判断 Docker 权限。
- 2026-12-19 已移除 NAS 的 `ermao-develop` 开发实例及独立目录，`192.168.50.4:3003` 已停用。本次 Web 听书测试在 Windows 本机运行，使用 `GATEWAY_PORT=3003`、本机 `storage` 和 `books`。手机通过电脑当前的局域网地址连接。
- 二毛图书：`http://192.168.50.4:3000`；容器 `shuku-prod-web`，实际 Compose 项目 `ermaobooks`，服务 `web`。
- Compose 文件：`/vol2/1000/container/ermao/docker-compose.yml`。文件中的 `name` 与现有项目名不同，操作现有部署须显式使用 `docker compose -p ermaobooks`。
- 存储：`/vol2/1000/container/ermao/data/storage` → `/app/storage`。
- 图书挂载：`/vol2/1000/media/books` → `/monitor/books`；`/vol2/1000/media/comic` → `/monitor/comic`；`/vol2/1000/media/comic-books` → `/monitor/comic-books`；`/vol2/1000/media/listen-book` → `/monitor/listen-book`。
