# 二毛图书移动登录与飞牛接入

2026-12-17 · 实现与验收说明 · 基于服务端 1.7.3 和移动协议 3

## 交付边界

[飞牛安装包](../../deploy/fnos/README.md)已有独立端口和统一网关两条路径。当前开发版实现普通登录、扫码配对、飞牛账号关联与线路选择。需要配套更新服务端和客户端，飞牛身份登录还需要包含统一网关的安装包。正式发布状态以发布记录为准。现行会话约束见[原生客户端与会话](../architecture-decisions.md#原生客户端与会话)。

| 登录页操作 | 用户提供什么 | 谁确认二毛账号 | 下次使用 |
| --- | --- | --- | --- |
| 扫码登录 | 扫已登录网页里的「连接手机」二维码 | 网页用户查看设备名，点「允许登录」 | 恢复手机自己的二毛会话 |
| 普通登录 | 服务地址、二毛账号和密码 | 二毛现有密码验证 | 沿用现有服务器选择、登录和会话恢复 |

### 用户打开应用后

手机优先恢复当前用户的有效会话，成功后直接进入书库。主动登出后显示登录页，等待用户操作。

| 已有条件 | 最短操作 |
| --- | --- |
| 电脑网页已登录 | 网页点「连接手机」，手机点「扫码登录」对准二维码。电脑显示设备名，点「允许登录」。 |
| 使用普通服务器 | 输入地址、账号和密码。地址栏右侧可选历史服务器，密码框直接提交。 |

两端共用同一页。顶部居中显示二毛图书标识和名称，右上角管理已保存的服务器。地址、账号、密码和登录按钮直接可用。底部仅保留「扫码登录」。点击后直接进入相机取景，首次按系统提示授权。安卓通过 CameraX 绑定预览和二维码分析，离开扫码页时释放相机。通过飞牛网关时仍需要有效的 NAS 登录态。直连普通 Docker、独立端口和已有反向代理继续保留，均不依赖飞牛账号。

例如，家里已有电脑登录二毛时，手机扫码后优先走内网，电脑确认一次即可进入书库。第一次在外使用 FN Connect 时，手机再完成飞牛登录。已绑定同一账号的用户可用飞牛身份建立该线路的二毛会话，未绑定者可沿用普通账号或扫码。没有电脑时，直接使用普通登录即可。

## 共用调用链

```mermaid
flowchart TD
    QR["扫码登录"] --> CHOOSE["KMP 解析候选地址和选择线路"]
    PW["普通账号登录"] --> CHOOSE
    CHOOSE -->|直连| PROBE["健康、协议、服务器身份和初始化检查"]
    CHOOSE -->|飞牛域名| NAS["飞牛网页验证当前 NAS 用户"]
    NAS --> GW["fnOS 统一网关 → app.sock → web:3000"]
    GW --> PROBE
    PROBE -->|网页确认| PAIR["兑换一次性配对授权"]
    PROBE -->|已绑定飞牛用户| EXCHANGE["验证飞牛身份并查找绑定"]
    PROBE -->|普通账号| PASSWORD["验证二毛账号密码"]
    PAIR --> SESSION["二毛签发独立会话"]
    EXCHANGE --> SESSION
    PASSWORD --> SESSION
    SESSION --> ME["GET /api/auth/me 与现有刷新规则"]
    ME --> COMMIT["确认用户及权限后提交服务器配置"]
```

**连接地址、飞牛用户、二毛用户分别验证。** FN ID 用于找 NAS。飞牛会话决定能否经过网关。二毛用户和当前授权决定能看到哪些书库、进度和管理功能。网页已登录飞牛只能证明飞牛认证成功。

### 责任分工

| 位置 | 实现职责 |
| --- | --- |
| Web | 在「设置 → 个人信息 → [连接手机](../../apps/web/features/mobile-login/mobile-login-panel.tsx)」发起、确认或取消手机登录。使用项目已有的 `qrcode.react` 渲染，授权与传书相互独立。 |
| Android / iOS | 相机、相册识别、网络变化、飞牛登录网页和平台会话容器。平台只向共享层报告候选、授权结果和失败类别。 |
| KMP 服务器模块 | [ServerBaseUrl](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/servers/domain/ServerBaseUrl.kt) 保留部署前缀，[KtorServerProbe](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/servers/infrastructure/KtorServerProbe.kt) 核验服务与协议。候选排序、失效结果丢弃和重试共用此入口。 |
| KMP 认证模块 | [DefaultMobileRuntime](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/auth/application/DefaultMobileRuntime.kt) 继续独占会话状态。把现有登录提交中取得会话的一步扩展为三种授权方式，后续验证、提交和失败补偿保持一份实现。 |
| 飞牛安装包 | [入口声明](../../deploy/fnos/app/ui/config)和[网关适配器](../../scripts/fnos-gateway.mjs)处理路径、传输和 Cookie 作用域。Socket 适配器先验证系统代理，再为飞牛身份请求签名。 |
| Python 服务端 | [认证 HTTP 入口](../../apps/api-python/app/modules/auth/presentation/mobile_login.py)接收请求。配对、绑定和签发由认证用例执行，复用[既有会话与 Cookie](../../apps/api-python/app/core/auth.py)。移动模块负责 [serverIdentity 与兼容性](../../apps/api-python/app/modules/mobile/presentation/http.py)。 |

## 寻址与切网

两端通过 [resolveLoginAddress](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/servers/application/ConnectionRoutes.kt) 解析普通账号登录的服务器地址。该表单始终需要账号和密码，单段名称按普通主机名处理。登录页已隐藏独立飞牛入口，扫码可使用邀请中提供的飞牛网关地址。省略协议的局域网 IP、`localhost` 和 `.local` 地址默认使用 HTTP，443 端口和公网域名默认使用 HTTPS。显式协议、端口和服务子路径原样参与寻址。单段内网主机名可以带上协议输入，例如 `http://nas`。历史记录和扫码邀请仍使用完整地址。

1. 用户点击连接或扫码后生成临时候选。网页只将当前访问地址与部署前缀写入二维码。手机合并已确认的同一实例的历史地址，不扫描网段。保留所有自定义端口与部署前缀。没有可靠的内网地址时保留已有地址，不把容器 IP 当作 NAS 地址。
2. 输入 FN ID 或 `https://fnos.net/<FN-ID>` 时，将其视为发现入口。当前已验证的候选形态为 `https://<FN-ID>.fnos.net/app/ermao-books`。自定义域名沿用实际 fnOS 访问地址。域名格式只用于构造候选，最终以接口响应为准。网关路径与独立端口分开记录。
3. 优先尝试当前网络可达的内网候选和上次成功线路。网络类型只影响排序。Android 通过 [NetworkCallback](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) 感知变化，目标 API 37 按[本地网络权限](https://developer.android.com/privacy-and-security/local-network-permission)处理授权与拒绝。内网不可达时继续已知的外网候选。
4. 先用独立客户端请求 `GET /api/health`，核验服务名和状态，再请求 `GET /api/mobile/compatibility`。网关需要飞牛登录时先完成该步骤并重试。核对协议、`serverIdentity` 及 `GET /api/auth/setup/status`。公开标识用于识别错连，用户授权另由账号、绑定或配对证明。
5. 同一个已确认的服务实例沿用一个 `profileId`。在现有服务器记录下增加经验证的候选地址，沿用现有 `baseUrl` 表示当前地址。更新线路不重复创建同一服务器，不用「编辑服务器」反复清空已有会话。相同域名或同名书库不构成相同实例的证据。
6. 每条线路按 `profileId + origin + basePath` 区分凭据。先检查目标地址自己的会话，缺失时使用该地址适用的授权。切网后比较 `serverIdentity` 和 `/me` 的用户 ID，重新读取权限。验证完成才切换请求目标，失败时保留原记录。用户主动登录新安装的实例时重新验证身份。新邀请必须与实际实例一致，旧实例的其他地址不会带入。进行中的写入结果不明时先核实，避免换线后重复提交。

### 飞牛安装包的实际路径

```text
桌面主入口、普通客户端 ── NAS:安装端口 ────────────────────────┐
                                                           ▼
飞牛域名 /app/ermao-books/api/... → fnOS 会话校验 → app.sock → web:3000/api/...
```

`gateway` 和 `web` 使用同一版本镜像。前者挂载安装目录和只读的实例身份目录，读取入口配置，在 `${TRIM_APPDEST}/app.sock` 监听。它剥离一次前缀，保留请求方法、查询、流和 Range，复用[现有 HTTP 与 WebSocket 转发](../../scripts/unified-http-gateway.mjs)。根路径返回服务健康结果，原 Web 和 PWA 使用端口入口。普通 Docker 部署不会自动注册飞牛网关。

fnOS 负责校验 NAS 会话。转到 `web` 前移除外部的 `X-Trim-*` 和 `X-Ermao-Fnos`，仅保留二毛的 `shuku_session` 和 `shuku_locale` Cookie。返回的二毛 Cookie 限定在网关前缀下，签发、刷新和删除采用相同路径。独立端口仍使用原 Cookie 路径。参见[飞牛统一网关](https://developer.fnnas.com/docs/core-concepts/gateway-registration/)与[应用入口](https://developer.fnnas.com/docs/core-concepts/app-entry/)。

## 扫码登录

网页「手机登录」仅保留「连接手机」。等待扫码时弹窗只显示二维码和关闭按钮。收到申请后以设备名和「拒绝」「允许登录」替换二维码。多台设备分别按申请 ID 操作，拒绝最后一个待处理申请后重新显示原二维码。邀请失效可重新生成，关闭弹窗撤销未完成的邀请。

网页批准后继续轮询，只有手机兑换完成并返回 `consumed` 才显示「登录成功」，1.2 秒后自动关闭。新客户端不展示或要求人工核对六位码，协议仍为旧客户端保留该字段，手机的 S256 凭证验证不变。

点「扫码登录」直接打开相机，首次可能出现系统权限请求。相册和粘贴按钮放在取景页内，只有点粘贴时才读取用户选择的内容。遇到无效二维码可继续取景。默认执行登录，勾选「只填入地址」只做地址校验和回填，不发起配对。提交申请后，手机显示加载指示、「等待网页确认」和取消按钮。网页批准后手机自动进入书库。取消等待会撤销本机申请。

二维码只描述连接邀请。示意载荷如下，所有地址均为示例。

```json
{
  "v": 1,
  "kind": "ermao.pair",
  "invitationId": "<随机邀请标识>",
  "serverIdentity": "<书库实例标识>",
  "endpoints": [
    "https://nas.example.org/app/ermao-books"
  ]
}
```

二维码不包含二毛密码、飞牛凭据、会话 Cookie 或可直接登录的长期令牌。相机扫码、相册识别和粘贴邀请复用同一解析器。第三方短链服务不参与连接。借鉴 [RFC 8628](https://www.rfc-editor.org/rfc/rfc8628.html) 的跨设备确认和 [RFC 7636](https://www.rfc-editor.org/rfc/rfc7636.html) 的 S256 校验机制，对应接口见下表。

| 请求 | 谁发起 | 关键行为 |
| --- | --- | --- |
| `POST /api/auth/pair/start` | 已登录网页 | 关联发起人、当前会话和实例，返回邀请标识、到期时间、轮询间隔及本包的 `fnosGateway` 前缀。 |
| `POST /api/auth/pair/join` | 手机 | 在本机生成随机校验值，只提交 S256 摘要和设备展示名。服务端返回申请 ID、六位校验码、`remainingMs` 和 `pollIntervalMs`。 |
| `GET /api/auth/pair/status` | 网页或手机 | 网页仅查看本人邀请，手机只取自己申请的状态，不返回其他设备和账号详情。 |
| `POST /api/auth/pair/approve` | 原网页 | 网页仅展示申请设备名。用户确认指定申请或拒绝，其他扫码者不获得授权。 |
| `POST /api/auth/pair/exchange` | 已获批准的手机 | 提交申请 ID 和原始校验值。复核账号状态、实例、申请与授权，原子消费授权并建立独立二毛会话。 |
| `POST /api/auth/pair/cancel` | 原网页或本机 | 取消对应邀请或申请，停止两端等待。 |

邀请有效期为 5 分钟，当前轮询间隔 2 秒。手机使用服务端剩余时长与本机单调时钟计时。状态查询通过 `X-Ermao-Invitation` 传递邀请，手机另带 `X-Ermao-Application`，避免标识出现在 URL。邀请记录与手机申请分开保存，服务端只保存验证所需的摘要、归属、状态和有效期。批准与消费使用条件更新，同一邀请的并发兑换只产生一个有效结果。拒绝只结束该手机申请，邀请仍可接受新申请。取消邀请、过期和已消费会终止本次邀请。网络中断时按申请 ID 查询状态，优先调用 `/me` 核实本机会话。若响应丢失且没有可用会话，撤销该次未交付的会话并重新申请，不能重复消费。配对相关响应使用 `no-store`。

## 飞牛网关与账号关联

### 先通过飞牛网关

用户选中飞牛地址后，先复用对应站点的飞牛会话。需要登录时打开该 NAS 的官方 HTTPS 登录页 `/login`。前台登录页检查系统为该网关选出的 Cookie。会话变化时，客户端通过临时内存会话检查网关下的 `/api/health`。确认返回二毛图书的正常健康响应后自动关闭网页，继续原来的登录流程。飞牛页面无需跳转到特定网址。登录页返回的 HTML 和失效会话不会触发自动关闭。更多菜单保留「完成登录」、刷新和切换电脑版。

Android 在独立原生页面中通过 [CookieManager](https://developer.android.com/reference/android/webkit/CookieManager) 取得匹配网关的 Cookie。iOS 使用 [WKWebView 非持久化会话](https://developer.apple.com/documentation/webkit/wkwebsitedatastore/nonpersistent%28%29)，在提交时检查域、路径和过期时间。

共享层将飞牛凭据和二毛会话分开存放。只向对应部署的网关请求附带 NAS 会话，不读取网页登录表单。收到飞牛登录失效信号时提示用户重新验证，保留仍有效的二毛记录。网络不可达与证书错误单独提示。

### 再把飞牛身份关联到二毛用户

[网关文档](https://developer.fnnas.com/docs/core-concepts/gateway-registration/)说明 fnOS 会转发 `X-Trim-Userid`、`X-Trim-Username` 和 `X-Trim-Isadmin`。这些字段只在可证明来源的网关入口使用。应用的 [TRIM_API_TOKEN](https://developer.fnnas.com/api/calling/) 用于服务端调用平台 API，不能替代用户会话。

| 请求 | 行为 |
| --- | --- |
| `GET /api/auth/fnos/status` | 返回当前入口是否支持可信身份、是否已关联。仅在获取有效飞牛身份后提供当前用户的展示信息。 |
| `POST /api/auth/fnos/bind` | 同时验证飞牛身份及已登录的二毛用户，展示双方账号，经本人确认后建立关联。首次可通过普通登录或扫码完成二毛验证。 |
| `POST /api/auth/fnos/login` | 已有关联时，复核绑定关系及二毛账号状态，签发正常二毛会话。未绑定时展示绑定选择。 |
| `GET /api/auth/fnos/bindings` | 保留查询当前账号关联的接口。网页「手机登录」已隐藏关联管理入口。 |
| `POST /api/auth/fnos/unbind` | 当前二毛用户确认解除本人关联，下次不能继续用原绑定一键登录。解除绑定与普通退出分开。 |

绑定键为 `serverIdentity + NAS 安装实例标识 + fnOS UID`，关联到 `userId`。用户名可改，域名和 FN ID 可迁移，均不作为绑定主键。NAS 管理员身份不自动授予书库管理权。账号更名不影响关联。若 NAS 删除用户后重用旧 UID，应先在原二毛账号下解除旧关联。

[安装脚本](../../deploy/fnos/app/docker/prepare-identity.py) 在书库备份之外保存安装密钥与主机标记，迁移主机或丢失密钥后需要重新关联。网关通过 Linux `SO_PEERCRED` 核对 Unix Socket 对端，只有身份状态、登录和关联请求才使用系统传入的用户标识。短期 HMAC-SHA256 签名覆盖方法、路径、二毛会话摘要、时间、随机值和飞牛用户信息。[后端验签](../../apps/api-python/app/modules/auth/infrastructure/fnos_identity.py) 检查 30 秒有效期，授权写入与防重放记录一起提交。独立端口提供的裸身份头不能作为认证依据。系统身份不可用时仍可用二毛账号或扫码登录。

## 普通用户登录和共同收尾

1. 普通用户输入地址和二毛账号密码。服务器完成预检后，未初始化的实例进入既有创建管理员流程，已初始化的实例调用 `POST /api/auth/login`。沿用现有密码错误、账号停用及证书确认处理。
2. 三种方式都复用同一会话准备、持久化和 Cookie 签发逻辑。配对消费与会话写入在同一短事务完成。网页和手机各持自己的会话，登录成功不把占位密码保存到密码管理器。
3. [KtorAuthGateway](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/auth/infrastructure/KtorAuthGateway.kt) 调用 `GET /api/auth/me`。收到 `X-Shuku-Session-Refresh: required` 时按原流程调用 `POST /api/auth/session/refresh`，继续处理已有的延后刷新分支。
4. 使用已有的 `ServerProfileRepository`、`CookieVault` 与 `VerifiedSessionRepository` 保存结果。提交失败时按原流程补偿，原活动配置和导航保持可用。私有数据仍按 `serverIdentity + userId + authzVersion` 隔离。
5. 退出二毛时沿用 `POST /api/auth/logout` 和本地会话清理。退出后不静默重新登录。用户可以单独忘记本机的飞牛会话，或解除服务端账号关联。两者都不会登出其他手机。

## 失败分类和验收

| 响应或事件 | 客户端动作 |
| --- | --- |
| 飞牛网关返回纯文本 `invalid token`，即使 HTTP 为 200 | 提示登录飞牛，完成后重新检查该线路。判断放在二毛 JSON 反序列化之前。 |
| 登录门户 HTML、跳转或未知响应 | 显示需要网页验证或地址不匹配，保留原始错误类别。 |
| 网关 404 / 502 | 分别核对安装包的路径注册、Socket 和上游状态。不能据此认定已成功登录二毛。 |
| 二毛健康检查成功，真实兼容性响应显示协议不兼容 | 沿用版本更新提示。 |
| 二毛 `/me` 返回业务 401、账号停用或确认实例改变 | 按现有会话决策处理对应记录，不能通过另一条线路绕过账号状态。 |
| 网络中断、超时、临时服务失败、用户取消 | 按现行恢复规则保留已验证状态。终止等待并忽略迟到的结果，不提交半完成的登录。 |

### 2026-12-16 验证记录

- **简化扫码登录。** 安卓真机通过图片解码读取本地网页二维码，手机显示等待状态，网页显示上报的设备型号。网页确认一次后手机取得会话，弹窗显示成功后自动关闭。桌面及移动浏览器测试覆盖多设备、拒绝后重扫、过期重建和关闭撤销。
- **安卓真机。** 在现有网络使用独立测试 FPK、同版本镜像和空书库。较早构建通过相册识别网页二维码，网页选择拒绝或允许。拒绝后重新扫码可成功。飞牛官方页面验证后，扫码完成首次关联。飞牛会话有效时，退出二毛后点一次飞牛入口可重新登录。冷启动后 `/me` 成功。重装实例后通过新邀请重新关联。
- **早期多线路测试。** 点击扫码直接进入系统相机权限页。最后一次配对用真机测试程序将网页生成的二维码图片交给应用的图片解码器，验证只填地址、申请登录、网页确认、独立会话和冷启动。修复了安卓持久化时丢失备用地址的问题。重新扫码保存两条线路后，退出再点飞牛入口可直接打开正确站点，不需要再输入 ID。该次网关要求重新认证。
- **组件和协议。** 服务端测试覆盖授权归属、拒绝、取消、重复兑换、解绑和伪造身份。共享层测试覆盖备用线路选择、服务器与用户一致性、身份变化和未交付会话补偿。Linux 测试通过实际 Unix Socket 验证身份来源、Cookie 路径、Range 与 WebSocket。
- **待验证。** 手机镜头直接对屏识别、飞牛重新认证后自动返回、离开现有网络后的蜂窝转发和真实切网、非空书库文件在公网下的分段访问，以及 iOS 的 Xcode 构建和真机流程。iOS 已在 Swift 6 环境做语法检查，使用替代系统依赖执行登录状态测试。当前网络曾出现飞牛域名短时解析失败，重试时应区分网络不可达、网关未注册和飞牛登录过期。
