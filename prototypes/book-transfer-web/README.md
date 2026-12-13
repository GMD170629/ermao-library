# 二毛图书 · 上传中心交互原型

本目录是独立的浏览器演示。已有 Web 入口和服务端不变。通过项目现有的 Web 依赖加载 React、Lucide、品牌图标、视觉 Token、导入格式分组和导入单文件容量契约。Node 只提供本地静态资源和内存编译的脚本。

## 运行

在已安装 Web 工作区依赖的仓库根目录执行 `node prototypes/book-transfer-web/server.mjs`。预览服务使用本机回环地址，可通过环境变量 `PORT` 更换端口。

- [默认电脑端](http://127.0.0.1:4174/)打开本机上传。点首页或图书库的「全部」，再点右上角的「＋」可体验进入和返回。
- [双端联动](http://127.0.0.1:4174/?view=both&wifi=1)直接进入 WiFi 传书。点手机上的「模拟扫码」，然后点「使用示例文件」。选择后立即开始，继续选择会新增批次。
- [手机预览](http://127.0.0.1:4174/?view=mobile)可独立模拟扫码和发送。二维码仅为演示图形。也可将专属链接粘到同一浏览器、同一配置文件的新标签页，保留发起页。这里用 BroadcastChannel 同步当前会话的文件元数据和任务进度。
- 右上角「演示工具」可添加故障任务、模拟断网、切换手机文件夹支持、查看失效链接和目录异常。点任务打开详情，按对应阶段重试。点击重置会复原演示初始状态。
- 链接下载可粘贴多行 HTTP / HTTPS 地址。演示只解析文本，未发起下载。文件选择和拖拽只取文件名、相对路径和大小。任务、会话和入库结果只存于内存，刷新发起页会清空。浏览器本地只记忆目标目录和界面语言。

## 数据及接入差异

模拟数据由 `model.js` 推进。展示层按任务和文件分别呈现发布、扫描和识别结果，阶段切换采用演示时间。示例以扩展名和文件夹模拟书籍识别，封面由 CSS 排版生成。首页、图书库和书架用于演示导航，默认账户具有上传权限，目录树代表该账户可访问的已启用书库。

| 第一期契约 | 原型对应 | 正式接入待补齐 |
| --- | --- | --- |
| TransferSession | sessionId、actorId、target | 真实授权、链接失效和二维码生成、跨设备状态同步 |
| TransferTask | id、origin、displayName、libraryId、transferStatus、totalBytes、transferredBytes、errorCode | Web 上传返回任务 ID，接入真实进度和任务控制。演示用显示名代替书库 ID |
| TransferFile | id、relativePath、directory，附带 publishedPath | 保留文件夹相对路径，返回发布后的实际路径。当前 Web 上传会扁平化文件名 |
| FileResult | publicationStatus、scanTaskId、scanStatus、importStatus、bookIds、errorCode | 替换为服务端扫描结果、真实聚合和图书详情 |

正式阶段仍需验证手机浏览器文件夹能力、真实断线恢复、传输速度、书库访问权限和磁盘导入。演示不写真实书库或调用生产接口。

## 验证

保持预览服务运行，在仓库根目录执行 `node prototypes/book-transfer-web/smoke.mjs`。使用工作区的 Playwright 和 Chromium，可用 `CHROME_PATH` 指向本机 Chrome。检查会在系统临时目录创建并清理用于选择文件夹的样本，使用浏览器时钟快进模拟阶段，检查实际渲染和交互，并监测外部请求及页面错误。
