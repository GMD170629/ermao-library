# 二毛图书移动登录与飞牛接入

2026-12-15 · 技术设计草案 · 基于服务端 1.7.3 和移动协议 3

## 交付边界

[飞牛安装包](../../deploy/fnos/README.md)已有独立端口和统一网关两条路径。现有正式客户端支持普通登录。扫码配对、飞牛账号绑定、免输二毛密码和自动切换线路是下文的设计，接口表中的新增项尚未发布。现行会话约束见[原生客户端与会话](../architecture-decisions.md#原生客户端与会话)。

| 登录页操作 | 用户提供什么 | 谁确认二毛账号 | 下次使用 |
| --- | --- | --- | --- |
| 扫码登录 | 扫已登录网页里的「连接手机」二维码 | 网页用户核对设备和校验码，点「允许登录」 | 恢复手机自己的二毛会话 |
| 飞牛一键登录 | 选择已保存的飞牛，或输入 FN ID、飞牛访问地址 | 首次用二毛账号或扫码确认关联，之后按已绑定的飞牛用户匹配 | 飞牛会话有效且已绑定时，点一次即可进入 |
| 普通登录 | 服务地址、二毛账号和密码 | 二毛现有密码验证 | 沿用现有服务器选择、登录和会话恢复 |

三个操作放在同一登录页。扫码也能只填入地址，再由用户选择登录方式。通过飞牛网关时，三种操作都需要有效的 NAS 登录态。直连普通 Docker、独立端口和已有反向代理继续保留，均不依赖飞牛账号。

例如，家里已有电脑登录二毛时，手机扫码后优先走内网，电脑确认一次即可进入书库。第一次在外使用 FN Connect 时，手机再完成飞牛登录。已绑定同一账号的用户可用飞牛身份建立该线路的二毛会话，未绑定者可沿用普通账号或扫码。没有电脑时，直接使用飞牛入口或普通登录即可。

## 共用调用链

```mermaid
flowchart TD
    QR["扫码登录"] --> CHOOSE["KMP 解析候选地址和选择线路"]
    FN["飞牛一键登录"] --> CHOOSE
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

| 位置 | 现有实现与拟扩展职责 |
| --- | --- |
| Web | 在已登录的二毛页面发起、确认和取消手机登录。复用[现有二维码渲染](../../apps/web/features/transfers/transfer-center.tsx)，不复用传书授权。 |
| Android / iOS | 相机、相册识别、网络变化、飞牛登录网页和平台会话容器。平台只向共享层报告候选、授权结果和失败类别。 |
| KMP 服务器模块 | [ServerBaseUrl](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/servers/domain/ServerBaseUrl.kt) 保留部署前缀，[KtorServerProbe](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/servers/infrastructure/KtorServerProbe.kt) 核验服务与协议。候选排序、失效结果丢弃和重试共用此入口。 |
| KMP 认证模块 | [DefaultMobileRuntime](../../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/auth/application/DefaultMobileRuntime.kt) 继续独占会话状态。把现有登录提交中取得会话的一步扩展为三种授权方式，后续验证、提交和失败补偿保持一份实现。 |
| 飞牛安装包 | [入口声明](../../deploy/fnos/app/ui/config)和[网关适配器](../../scripts/fnos-gateway.mjs)处理路径、传输和 Cookie 作用域。身份交换需在下一阶段新增可信通道。 |
| Python 服务端 | [认证 HTTP 入口](../../apps/api-python/app/modules/auth/presentation/http.py)接收请求。配对、绑定和签发由认证用例执行，复用[既有会话与 Cookie](../../apps/api-python/app/core/auth.py)。移动模块负责 [serverIdentity 与兼容性](../../apps/api-python/app/modules/mobile/presentation/http.py)。 |

## 寻址与切网

1. 用户点击连接或扫码后生成临时候选。来源包括二维码、本人保存的地址、网页当前可用地址和应用实际安装端口。保留所有自定义端口与部署前缀。没有可靠的内网地址时保留已有地址，不把容器 IP 当作 NAS 地址。
2. 输入 FN ID 或 `https://fnos.net/<FN-ID>` 时，将其视为发现入口。当前已验证的候选形态为 `https://<FN-ID>.fnos.net/app/ermao-books`。自定义域名沿用实际 fnOS 访问地址。域名格式只用于构造候选，最终以接口响应为准。网关路径与独立端口分开记录。
3. 优先尝试当前网络可达的内网候选和上次成功线路。网络类型只影响排序。Android 通过 [NetworkCallback](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) 感知变化，目标 API 37 按[本地网络权限](https://developer.android.com/privacy-and-security/local-network-permission)处理授权与拒绝。内网不可达时继续已知的外网候选。
4. 先用独立客户端请求 `GET /api/health`，核验服务名和状态，再请求 `GET /api/mobile/compatibility`。网关需要飞牛登录时先完成该步骤并重试。核对协议、`serverIdentity` 及 `GET /api/auth/setup/status`。公开标识用于识别错连，用户授权另由账号、绑定或配对证明。
5. 同一个已确认的服务实例沿用一个 `profileId`。在现有服务器记录下增加经验证的候选地址，沿用现有 `baseUrl` 表示当前地址。更新线路不重复创建同一服务器，不用「编辑服务器」反复清空已有会话。相同域名或同名书库不构成相同实例的证据。
6. 每条线路按 `profileId + origin + basePath` 区分凭据。先检查目标地址自己的会话，缺失时使用该地址适用的授权。切网后比较 `serverIdentity` 和 `/me` 的用户 ID，重新读取权限。验证完成才切换请求目标，失败时保留原记录。取消旧探测，丢弃过期回调。进行中的写入结果不明时先核实，避免换线后重复提交。

### 飞牛安装包的实际路径

```text
桌面主入口、普通客户端 ── NAS:安装端口 ────────────────────────┐
                                                           ▼
飞牛域名 /app/ermao-books/api/... → fnOS 会话校验 → app.sock → web:3000/api/...
```

`gateway` 和 `web` 使用同一版本镜像。前者只挂载安装目录，读取入口配置，在 `${TRIM_APPDEST}/app.sock` 监听。它剥离一次前缀，保留请求方法、查询、流和 Range，复用[现有 HTTP 与 WebSocket 转发](../../scripts/unified-http-gateway.mjs)。根路径返回服务健康结果，原 Web 和 PWA 使用端口入口。普通 Docker 部署不会自动注册飞牛网关。

fnOS 负责校验 NAS 会话。现阶段转到 `web` 前移除 `X-Trim-*`，仅保留二毛的 `shuku_session` 和 `shuku_locale` Cookie。返回的二毛 Cookie 限定在网关前缀下，签发、刷新和删除采用相同路径。独立端口仍使用原 Cookie 路径。参见[飞牛统一网关](https://developer.fnnas.com/docs/core-concepts/gateway-registration/)与[应用入口](https://developer.fnnas.com/docs/core-concepts/app-entry/)。

## 扫码登录

二维码只描述连接邀请。示意载荷如下，所有地址均为示例。

```json
{
  "v": 1,
  "kind": "ermao.pair",
  "invitationId": "<随机邀请标识>",
  "serverIdentity": "<书库实例标识>",
  "endpoints": [
    "http://192.168.1.10:13001",
    "https://nas.example.org/app/ermao-books"
  ]
}
```

二维码不包含二毛密码、飞牛凭据、会话 Cookie 或可直接登录的长期令牌。相册识别和同机打开复用同一解析器。第三方短链服务不参与连接。借鉴 [RFC 8628](https://www.rfc-editor.org/rfc/rfc8628.html) 的跨设备确认和 [RFC 7636](https://www.rfc-editor.org/rfc/rfc7636.html) 的 S256 校验机制，以下为二毛拟新增的接口。

| 请求 | 谁发起 | 关键行为 |
| --- | --- | --- |
| `POST /api/auth/pair/start` | 已登录网页 | 关联发起人、当前会话和实例，返回邀请标识、有效期与轮询提示。 |
| `POST /api/auth/pair/join` | 手机 | 在本机生成随机校验值，只提交 S256 摘要和设备展示名。服务端返回本次申请 ID 及双方可比对的校验码。 |
| `GET /api/auth/pair/status` | 网页或手机 | 网页仅查看本人邀请，手机只取自己申请的状态，不返回其他设备和账号详情。 |
| `POST /api/auth/pair/approve` | 原网页 | 展示二毛账号、手机名和校验码。用户确认指定申请或拒绝，其他扫码者不获得授权。 |
| `POST /api/auth/pair/exchange` | 已获批准的手机 | 提交申请 ID 和原始校验值。复核账号状态、实例、申请与授权，原子消费授权并建立独立二毛会话。 |
| `POST /api/auth/pair/cancel` | 原网页或本机 | 取消对应邀请或申请，停止两端等待。 |

邀请记录与手机申请分开保存，服务端只保存验证所需的摘要、归属、状态和有效期。批准与消费使用条件更新，同一邀请的并发兑换只产生一个有效结果。拒绝、取消、过期和已消费是终态。网络中断时按申请 ID 查询状态，优先调用 `/me` 核实本机会话。若响应丢失且没有可用会话，撤销该次未交付的会话并重新申请，不能重复消费。配对相关响应使用 `no-store`。

## 飞牛一键登录

### 先通过飞牛网关

用户选中飞牛地址后，先复用对应站点的飞牛会话。需要登录时打开该 NAS 的官方 HTTPS 登录页面，支持飞牛自行要求的验证步骤。原生网络层通过平台会话适配器访问同一站点的网关路径，Android 试验已使用 [WebView CookieManager](https://developer.android.com/reference/android/webkit/CookieManager)。飞牛网页登录态与二毛 Cookie 分开管理。跨域跳转、切回独立端口和其他服务器均不复制 NAS 凭据。

正式客户端应隔离不同配置的网页会话，避免共享 WebView 默认 Cookie 导致串号。只向目标网关请求附带对应站点的会话，不读取登录表单内容，不接管飞牛密码。收到网关登录失效信号时在当前登录页提示重新登录飞牛，保留仍有效的二毛记录。

### 再把飞牛身份关联到二毛用户

[网关文档](https://developer.fnnas.com/docs/core-concepts/gateway-registration/)说明 fnOS 会转发 `X-Trim-Userid`、`X-Trim-Username` 和 `X-Trim-Isadmin`。这些字段只在可证明来源的网关入口使用。应用的 [TRIM_API_TOKEN](https://developer.fnnas.com/api/calling/) 用于服务端调用平台 API，不能替代用户会话。

| 拟新增请求 | 行为 |
| --- | --- |
| `GET /api/auth/fnos/status` | 返回当前入口是否支持可信身份、是否已关联。仅在获取有效飞牛身份后提供当前用户的展示信息。 |
| `POST /api/auth/fnos/bind` | 同时验证飞牛身份及已登录的二毛用户，展示双方账号，经本人确认后建立关联。首次可通过普通登录或扫码完成二毛验证。 |
| `POST /api/auth/fnos/login` | 已有关联时，复核绑定关系及二毛账号状态，签发正常二毛会话。未绑定时展示绑定选择。 |
| `POST /api/auth/fnos/unbind` | 当前二毛用户确认解除本人关联，下次不能继续用原绑定一键登录。解除绑定与普通退出分开。 |

绑定键建议使用 `serverIdentity + NAS 安装实例标识 + fnOS UID`，关联到 `userId`。用户名可改，域名和 FN ID 可迁移，均不作为绑定主键。NAS 管理员身份不自动授予书库管理权。账号更名不影响关联，冲突绑定展示原有关系并由本人处理。恢复备份、迁移 NAS 或 UID 被重新分配时需要核实身份连续性，具体以实机能提供的稳定标识为准。

**可信通道是这一阶段的前置工作。** 普通端口可被直接访问，任何客户端也能构造同名 Header。当前可连接的 Socket 本身不充当身份凭证。先在 fnOS 实机验证系统代理的进程身份或可验证的系统证明，并确认同名 Header 由系统覆盖。后续适配器仅对有来源证明的请求签发面向当前书库的短期断言，绑定请求用途、目标实例、UID 和一次性挑战。后端通过专用校验入口验签并消费挑战，普通端口不接受裸 UID。若系统无法提供可靠来源证明，保留飞牛连接后的扫码或普通登录，不宣称已实现免密登录。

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

### 验证顺序

1. **网关接入。** 本次已用真机测试程序验证飞牛登录前后网页与原生请求从 `invalid token` 变为 404，短时冷启动保持一致。已在 Linux 上用本包内的 Socket 适配器对照实际二毛服务的四个只读请求。前者尚无已注册的书库路由，后者没有经过 fnOS 系统鉴权。
2. **实机端到端。** 安装新 FPK 后在同一实例上对比直连与 FN Connect。用 Wi-Fi 和手机流量验证健康、兼容、登录、刷新、退出、封面、分段读书和切网。更换端口和书库授权后复测。记录 NAS 会话过期和二毛会话过期各自的行为。
3. **普通登录回归和扫码。** 验证非飞牛实例、反向代理前缀、扫码仅配网、双机竞争、拒绝、取消、响应丢失、重复兑换、相同内网地址指向另一服务器及权限变更。
4. **飞牛一键登录。** 验证系统身份来源、伪造 Header 无效、不同 NAS 同 UID、同一 NAS 切换用户、首次绑定、重启恢复、解绑、账号停用与书库管理员权限隔离。对 Android 和 iOS 分别保留真机结果。
