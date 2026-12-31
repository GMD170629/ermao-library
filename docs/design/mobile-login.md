# 手机登录与飞牛接入

手机登录页提供账号密码和扫码两种入口。选择历史服务器只回填地址和账号，点击登录才连接。退出后等待用户操作。普通 Docker、反向代理和飞牛独立端口均可直连。

## 登录方式

- **账号密码**　输入服务地址和二毛账号密码。未初始化时先创建管理员，已初始化走 `POST /api/auth/login`。
- **扫码**　在已登录的网页打开「设置 → 个人信息 → 连接手机」。手机点「扫码登录」拍摄或选择二维码。在网页确认设备名后点「允许登录」。手机兑换成功后网页才显示成功。拒绝只结束该申请，关闭窗口撤销未完成邀请。
- **飞牛网关**　先完成该 NAS 的网页登录。已绑定的飞牛用户可以换取二毛会话。首次关联需同时验证双方身份并由本人确认。NAS 管理员没有额外书库权限。解绑、忘记本机飞牛会话和退出二毛互相独立。

## 地址与切网

KMP 的 `resolveLoginAddress` 保留端口和部署前缀，服务地址不含末尾 `/api`。未写协议的局域网 IP、localhost 和 .local 默认 HTTP，公网域名和 443 端口默认 HTTPS。普通表单的单段名称按主机名处理。

扫码只合并同实例已确认的地址，优先尝试可达内网和上次成功线路，不扫描网段。每条线路按 `profileId + origin + basePath` 隔离凭据。依次检查 `/api/health`、`/api/mobile/compatibility`、`/api/auth/setup/status`，登录后用 `/api/auth/me` 核对用户和权限。切换线路还须匹配 serverIdentity。失败保留原配置，结果不明的写操作先核实再决定是否重试。恢复规则见[会话决策](../architecture-decisions.md#原生客户端与会话)。

## 配对与网关验证

[配对接口](../../apps/api-python/app/modules/auth/presentation/mobile_login.py)的 `/api/auth/pair` 流程为 start → join → status → approve → exchange。二维码只有邀请、实例和地址，无密码或会话。手机提交 S256 摘要，兑换时证明持有原值。邀请有效 5 分钟，按服务端剩余时间和轮询间隔等待。仅原网页批准指定申请，消费与独立会话写入原子完成。断线先查状态和 /me，禁止重复消费。取消走 cancel，响应 no-store。

[飞牛安装包](../../deploy/fnos/README.md)的 `/app/ermao-books/api/...` 经 fnOS 认证、app.sock 和[网关](../../scripts/fnos-gateway.mjs)转入 Web。网关只剥一次前缀，保留流与 Range，隔离 NAS 和二毛 Cookie，过滤外部身份头。官方 HTTPS 登录页在健康接口返回真实服务响应后关闭。

绑定键为 serverIdentity、安装实例和 fnOS UID。网关核对 Unix Socket 对端，后端[验签](../../apps/api-python/app/modules/auth/infrastructure/fnos_identity.py)检查 30 秒时效，授权写入和防重放记录同时提交。独立端口不信任裸身份头。更换主机或丢失安装密钥后重新关联。
