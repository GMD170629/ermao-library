# fnOS 应用包

统一网关要求 fnOS 1.1.3100 或更高版本。最低版本由 `manifest` 的 `os_min_version` 声明。

这个目录是二毛图书的 fnOS Docker 应用模板。它与仓库根目录的原生 Docker Compose 部署相互独立，二者使用同一个生产镜像。fnOS 包保留独立端口的 Web 服务，并通过飞牛统一网关提供移动接口。三种登录方式与验收说明见[移动端登录与飞牛接入](../../docs/design/mobile-login.md)。

应用开发者与发布者均为“六面体”。[官网](https://embook.xyz/)提供功能演示、部署说明和下载入口；[项目源码](https://github.com/GMD170629/ermao-library)托管于 GitHub。

## 核心功能 / Highlights

二毛图书是为家庭 NAS 设计的自托管图书馆。扫描存书的文件夹，就能在电脑和手机上读书、看漫画、听有声书。

同一本小说，你读到第三章，家人读到第十章。用各自的账号打开，就能从上次停下的地方继续。你可以为家人分别开放不同的书库，每个人都有自己的书架。

Ermao Books turns the folders on your home NAS into a self-hosted library. Scan your collection to read books and comics or listen to audiobooks on your computer and phone.

You’re on chapter three. Someone else in the family is on chapter ten of the same book. With separate accounts, you each keep your own place and your own shelves. Choose which libraries to share with each person.

| 功能 | 使用场景 | What you can do |
| --- | --- | --- |
| 读电子书 | 读 EPUB、TXT 时，选中一段话就能划线、写笔记或制作书摘图片。想歇歇眼睛，就从当前页开始朗读。 | In EPUB and TXT books, highlight a passage, add a note or turn a favorite quote into an image. Give your eyes a rest by listening from the current page. |
| 看漫画 | 手机上看不清对白？长按页面就能逐格放大。读完一卷，再翻一页就能接着看下一卷。 | If the dialogue is hard to read on a phone, press and hold to zoom in on one panel at a time. Turn the last page of a volume to continue into the next. |
| 查阅 PDF | 裁去白边，放大正文。搜索关键词，选中文字做标注，遇到扫描页也能识别图中的文字。 | Crop margins to make more room for the text. Search for a phrase, annotate a passage or recognize text on a scanned page. |
| 听有声书 | 多分轨有声书按顺序连播，可以调整倍速。睡前设好睡眠定时，到点自动暂停。 | Play tracks in order, speed up the narration on your commute or set a sleep timer at bedtime. |
| 跨设备进度同步 | 电脑上读到一半的章节，换到手机上登录同一账号就能接着读。听书也能从上次暂停的地方继续。 | Sign in with the same account on your computer and phone to pick up where you left off, whether you were reading or listening. |
| 书库管理 | 用智能书架自动归类，批量编辑图书信息，补全封面。打开「书库体检」，找出重复的书、丢失的文件，看看一套书还缺哪几卷。 | Group books automatically with smart shelves, edit book details in bulk and fill in missing covers. Check for duplicates, missing files and gaps in a series. |

[观看使用视频 / Watch the video guide](https://www.bilibili.com/video/BV1DaU8zkEBv/) · QQ 交流群 154560969

## 构建

在 Linux 或 WSL 中安装官方 `fnpack`，然后在仓库根目录运行：

```bash
pnpm fnos:build
```

产物为 `dist/fnos/ermao-books-<版本>-all.fpk`。版本默认读取根目录 `package.json`，引用同版本的 `gamersgu/shuku-starship-web` 镜像。正式应用和 Compose 项目名均为 `ermao-books`，与测试包的身份和数据相互独立。

独立测试包可在运行同一脚本时设置 `FNOS_APP_ID=ermao-login-check`，对应的移动端构建使用 `-PfnosAppId=ermao-login-check`。未设置时两者都使用 `ermao-books`。应用标识决定网关路径，扫码邀请会返回实际安装的路径。测试使用独立端口和存储。若 `APP_VERSION` 指向未发布的测试镜像，安装前先将相同版本和架构的镜像导入目标 NAS，FPK 本身不包含镜像。

正式发布的 `fnos-package` 工作流在构建并推送版本镜像后调用同一打包脚本。仅应用代码更新不生成 FPK。

未安装 `fnpack` 时，可以只运行同步校验：

```bash
pnpm fnos:validate
```

fnOS 包声明为 `platform=all`，安装时会根据设备架构拉取对应的 `linux/amd64` 或 `linux/arm64` 生产镜像。

## 访问方式

安装向导要求选择 `1024-65535` 范围内的 Web 端口，默认是 `3000`。FPK 只在宿主机的所有 IPv4 接口（`0.0.0.0`）发布该端口，映射到容器的 `3000/TCP`。独立端口不监听 IPv6，已有的公网 IPv4 转发仍可能使其对外可达。飞牛认证网关保持不变。使用原端口更新时，旧版双栈映射会随 Web 容器重建而移除。例如 NAS 地址为 `192.168.1.10`、端口为 `3000` 时，桌面入口会打开：

```text
http://192.168.1.10:3000/
```

桌面主入口 `ermao-books.main` 保持端口直连，首次打开应用时由页面向导创建管理账户并添加书库根目录。安装后可以从 fnOS 应用设置修改端口。端口发生冲突时，应选择其他未占用端口后重新保存。

### 统一网关

桌面和应用入口设置只显示「二毛图书」。`app/ui/config` 中的 `ermao-books.gateway` 仅用于注册网关，通过 `noDisplay: true` 隐藏桌面图标，通过 `control.accessPerm: hidden` 隐藏入口设置，不注册文件打开方式。经飞牛登录后，客户端使用实际的 fnOS 访问域名加 `/app/ermao-books` 作为服务根地址。不要附加独立端口，也不要把 FN ID 导航页当作 API 根地址。

| 使用场景 | 地址示例 |
| --- | --- |
| 现有 Web 和普通客户端 | `http://192.168.1.10:3000/` |
| 飞牛网关健康检查 | `https://<FN-ID>.fnos.net/app/ermao-books/api/health` |
| 飞牛网关移动协议 | `https://<FN-ID>.fnos.net/app/ermao-books/api/mobile/compatibility` |

网关根路径返回实际的健康检查结果。完整 Web 界面及 PWA 继续使用独立入口。飞牛先验证 NAS 登录状态，书库接口仍验证二毛会话。新版客户端输入飞牛 ID 后可通过官方页面登录。首次使用需先通过书库账号或网页扫码确认身份，再确认关联。之后飞牛会话有效时点「飞牛一键登录」即可。退出书库保留本机飞牛登录，可在手机单独忘记，或在网页「个人信息」中解除账号关联。

安装后用已登录的飞牛页面或测试客户端访问健康接口，确认 JSON 包含 `service=ermao-books`、`status=ok`。再对比移动协议的 `serverIdentity` 与**同一套 FPK 实例**的直连结果。返回纯文本 `invalid token` 时先登录飞牛。登录后若返回 404，检查安装的包是否已注册上述路径。若返回 502，检查 `gateway` 和 `web` 服务及 Socket。普通 Docker 实例不会因更新 FPK 获得网关。

### 安装与升级

安装和升级向导只需选择安装方式并填写访问端口。默认选择「更新」，保留已有数据。选择「全新安装」会清空应用数据且不备份，原书不受影响。

从 `0.x` 升级到 `1.x` 必须选择全新安装，不能自动升级旧配置。选择更新后提交，前置脚本会展示原因并终止。重新执行安装并选择全新安装后才能继续。判断只使用 fnOS 提供的 `TRIM_OLD_APPVER` 和 `TRIM_APPVER`，不检查数据库、残留目录或其他版本来源。

应用本身支持 PWA，但浏览器只允许 Service Worker 在 HTTPS 或 localhost 安全上下文中运行。直接通过 NAS 局域网 HTTP 地址访问不影响普通 Web 使用；如需安装 PWA、离线缓存等能力，请自行配置带证书的 HTTPS 反向代理，并把它转发到这里选择的独立端口。

## 添加和修改书库

1. 在飞牛「应用设置 → 可访问的文件」中添加一个或多个普通文件夹，为各目录分别设置权限。
2. 保存后重启二毛图书。在二毛图书的「添加书库」中选择对应的已挂载目录。
3. 增删文件夹或调整权限时，回到同一设置页操作。撤销授权不会删除原书。未授权文件夹时，应用可以启动，书库目录列表中不会出现默认书库。

容器路径在原始路径前加 `/libraries`。例如 `/vol2/1000/media/books` 对应 `/libraries/vol2/1000/media/books`。不同卷中的同名文件夹互不覆盖。授权父目录和子目录时只挂载父目录，子目录仍可按原路径选择。读写权限由飞牛对应用用户的授权决定。

**从旧版升级**：新版不再创建或挂载应用共享目录。若原书位于旧版 `/shuku.library`，请先将原书复制到普通文件夹，升级后授权该目录并在二毛图书中选择新路径。旧的 `/libraries/books` 路径不会自动转换。安装脚本不会搬移原书或改写书库记录。

## 应用数据

账户、阅读进度、书库配置、封面、索引、日志和密钥保存在 `TRIM_PKGVAR/storage`，容器内路径为 `/app/storage`。密码重置文件位于 `TRIM_PKGVAR/storage/password-reset/reset-password.html`。

**全新安装会清空应用数据且不备份。** 原书和飞牛的 `TRIM_PKGETC` 配置目录保留。首次打开页面需重新创建管理员并添加书库。更新、修改设置和重启均不会执行清空。

## 打包与运行

- 构建脚本将版本化的 Compose 模板放入 `cmd/web.compose`，并生成不含任何用户路径的初始 `app/docker/docker-compose.yaml`。
- 两个服务复用飞牛已有的 `trim-default` 网络，Compose 不再创建项目网桥或分配独立网段。网关按应用标识访问 Web 服务，正式包使用 `ermao-books-web:3000`，测试包使用对应的 `<应用标识>-web:3000`。如果系统网络不存在，Compose 会报告错误。
- `gateway` 复用 `web` 的镜像和应用用户，在挂载的 `${TRIM_APPDEST}` 中创建 `app.sock`，通过随包提供的 HTTP 代理转发请求。它只读挂载身份目录，不发布新端口，也不挂载书库或数据库。
- `config/resource` 声明 Docker 项目。`disable_authorization_path=false` 开启飞牛原生目录授权。容器使用 `TRIM_UID:TRIM_GID`，无需给应用用户加入 Docker 组。
- `prepare-identity.py` 在 `${TRIM_PKGVAR}/fnos-identity` 管理安装密钥，两个服务只读挂载。密钥不随 FPK 或书库备份分发。网关核验 Unix Socket 对端，仅对飞牛身份接口生成短期签名。后端不将普通端口传来的飞牛用户名、UID 或管理员标识视为登录凭据。
- 安装、升级和配置回调通过 `cmd/library-mounts.py prepare` 读取 `TRIM_DATA_ACCESSIBLE_PATHS` 并原子更新挂载配置，不调用 Docker。安装和升级沿用 `cmd/install-policy.sh`，在重置数据前检查端口、安装方式和挂载配置。
- 飞牛管理项目的启动和停止。`cmd/main status` 检查运行中的服务是否已接入 `trim-default`，并比对 Web 容器的目录摘要和端口。升级时即使端口和目录不变，也会通过 Compose 更新尚未接入系统网络的运行中服务。仅修改目录授权或端口时只更新 `web`。调整目录顺序不会重建服务。已停止的服务保持停止，查询或应用失败会报告错误。
- `pnpm fnos:validate` 检查向导、安装策略、多目录映射、授权撤销、网关声明和实际 Socket 转发。发布前在飞牛上确认原生选择器、权限变更、网关注册及服务重启后的实际访问结果。

参考飞牛官方的[统一网关](https://developer.fnnas.com/docs/core-concepts/gateway-registration/)、[应用入口](https://developer.fnnas.com/docs/core-concepts/app-entry/)、[应用权限](https://developer.fnnas.com/docs/core-concepts/privilege/)、[环境变量](https://developer.fnnas.com/docs/core-concepts/environment-variables/)和 [Docker 应用示例](https://developer.fnnas.com/docs/examples/docker/)。

## 原生 Docker Compose

fnOS 模板不替代根目录的 `docker-compose.prod.yml`。普通 Linux/NAS 仍可按 README 中的方式使用 `docker compose` 部署，并使用 `PUID`、`PGID`、`LIBRARY_HOST_PATH` 和 `STORAGE_PATH`。
