# 二毛图书漫画阅读器功能矩阵

**P0 进展（2026-12-26，工作区代码）**　C01 和 C02 已在三端实现。Web 与 Android 真机已在同一套隔离服务上双向验证第 18 页续读。用 iOS 格式的第 18 页书签验证了 Web 离线删除、重开同步、Android 保留第 2、33 页。两端并发编辑不同书签也已验证。iOS 尚待 Xcode 编译和真机双向验收。书签并发保护需要配套更新服务端。详见[阅读位置与书签同步规则](mobile-reader-architecture.md)。

## 分卷连续阅读（2026-12-28）

Web、PWA、iOS 和 Android 共用以下行为。

- **阅读顺序**　同一本书先按卷号从小到大阅读。第 0 卷排在第 1 卷之前，第 2.5 卷排在第 2 卷与第 3 卷之间。没有卷号的番外排在有卷号的卷册之后。同号卷和无卷号资源沿用详情页已显示的顺序，未浏览的部分按目录顺序、标题和资源 ID 排列。
- **翻页与滚动**　末页再向前翻，进入下一卷第一页。首页再往回翻，回到上一卷最后一页。宽图分半阅读时回到最后半张，长图回到底部。自动阅读沿用正在使用的模式和速度。整本书读完后留在末页，卷末没有提示、按钮或额外操作栏。
- **选卷与续读**　从目录选卷时恢复该卷自己的阅读位置。连续翻卷时从相邻卷的首尾进入。准备封面不会写入进度。下一卷打不开，或离线书库中已知的相邻卷没有保存时，仍显示当前卷。

## P1 实现进展（2026-12-26，工作区代码）

Web、iOS 和 Android 的当前能力见下表。读到末页时不弹出换卷建议，底部操作栏上方也不显示卷末提示。

| 编号 | 场景 | 三端行为 |
| --- | --- | --- |
| B01、B02、C06 | 找页、临时回看 | 目录显示整卷缩略图并标出当前页。长按预览，松手回原处。拖动进度条先看预览，松手才跳转，取消保留原页、缩放和进度。 |
| B04、B05、B06 | 每本书的阅读习惯 | 同一设备、账号和图书下的各卷共用阅读偏好，横屏和竖屏分别记住单双页与适配方式。优先采用手动选择的方向，其次采用本卷明确声明的方向，再用设备默认值。 |
| B07、B08、C07 | 跨页和插页 | 双页模式下横向大图独显。可整图阅读或选择先左后右、先右后左。插页可临时独显，下一页重新配对，撤销后恢复原来的配对。书签和续读仍按原图定位。 |
| B09、C08 | 看清细节 | 双击触点放大，再次双击还原。支持双指缩放和单指移动。放大后拖至边缘，松手再向外翻才换页。 |
| B10 | 扫描件 | 每本书可单独开启自动裁白边、黑边，关闭后恢复整图。原始文件和页序保持不变。 |
| C03 | 单页异常 | 某一页加载失败时，保留双页中的另一侧，可仅重试失败页。书源版本变化时提示刷新卷册。 |
| C05 | 长图续读 | 在连续阅读中按图内相对高度保存阅读位置。换设备或改变窗口宽度后，按新尺寸恢复到同一段。分页、分半和裁边沿用原始页号。 |

**验收范围**　Web 桌面与移动视口、Android 真机已进行定向验证。使用同一隔离书库和一张 500 × 6500 的长图，Web 在图内 42.01% 处保存，Android 从该处打开并翻一屏，另一尺寸的 Web 窗口恢复到图内 57.06%。恢复时没有额外上传。两处百分比均指图内位置。iOS 已通过 Swift 语法、共享规则和依赖版本检查，仍需在 macOS 构建并用真机验证触控、旋转、换卷和跨端往返。在线自动方向需要配套服务端返回阅读方向。Web 整卷离线见下方 C14。

## P2 实现进展（2026-12-26，工作区代码）

B12–B20、C09–C12 在 Web、iOS、Android 三端接入。B22 使用两端原生下载中心，B23 使用 Android 的翻页闪屏。条漫、翻页、画面和跳卷设置按书保存在当前设备。书签名称随同一账号的书签同步。旧版保存的局部书签仍可查看和重命名。

| 编号 | 读者入口 | 行为 |
| --- | --- | --- |
| B12 | 分页模式 → 纵向逐页翻动 | 上下滑动逐页停靠。连续滚动仍可单独选择。 |
| B13 | 条漫两侧留白、上下页距 | 分别调整阅读宽度和图片之间的距离。双页模式保留自己的页间距。 |
| B14 | 自定义操作 → 点击区域 | 预览通用、仅漫画和本书分区。跟随阅读方式时使用本书的边缘、左手 L 形、右手 L 形或九宫格分区。 |
| B15 | 阅读栏 → 开始自动阅读 | 分页可调翻页间隔，条漫可调滚动速度。等当前画面可读再推进，触摸、退到后台或遇到坏页时暂停。 |
| B16 | 键盘 G | 输入从 1 开始的原始页号。输入无效时保留原位置并提示页码范围。 |
| B17 | 书签 → 重命名 | 书签显示自定义名称和原页号。目录缩略图标出已收藏页，进度条只显示阅读进度。 |
| B18 | 长按画面或打开本页操作 | 保存原图、复制、分享，确认后可替换本卷封面。沿用书库已有的编辑权限。浏览器无法直接分享时可先保存图片。 |
| B19 | 画面亮度、对比度 | 只改变漫画页的显示效果，工具栏和设备亮度不变。 |
| B20 | 校正泛黄纸色、锐化线条、减轻网纹 | 可以分别开关。导出、分享、设封面和原始书源都使用未处理的图像。 |
| B21 | 连续阅读与后续卷下载 | 跳过已读完的卷仅影响向前阅读和后续下载，允许回看刚读完的卷。跳过重复卷号只对书库明确标注的卷号生效。目录仍列出全部可读卷册。 |
| B22 | iOS、Android 的本页操作 → 下载后续卷 | 从当前卷之后按阅读顺序选择数量，交给当前账号的下载中心。已下载的卷无需再下，正在下载的任务不会重复加入。 |
| B23 | Android → 翻页时刷新墨水屏 | 默认关闭。开启后，分页切换时短暂显示黑、白画面。实际减轻残影的程度取决于设备。 |
| C09 | 省流模式 → 查看原图 | 临时替换正在看的页并保留倍率和视野。邻页仍按原偏好请求，服务端已返回原图时不重复请求。 |
| C10 | 快翻或跳页 | 优先加载当前画面，再补相邻页。离开页面后旧响应不能覆盖新图。 |
| C11 | 条漫 → 上一步、下一步 | 长图按视口高度的 88% 前后移动并短暂显示接读线。回翻上一张图时先看到末尾，换屏后根据新尺寸定位。 |
| C12 | 坏页 → 复制错误信息 | 复制书名、卷名、原页号和错误类型。可单页重试或继续阅读。 |

**省流实测**　使用隔离书库的 42 页 CBZ，第 18 页从 WebP 切至 PNG，2 倍缩放和视野保持不变，邻页继续使用省流图。连续保存、复制和替换封面只取一次原图。

**快翻实测**　使用可控的延迟响应，从第 3 页跳到第 90 页，随即回到第 20 页。桌面和移动 Chrome 本次测得目标图可读分别用时 69 毫秒、44 毫秒，旧响应完成的正文均为 0 字节。Android 真机在模拟上游忽略取消时用时 111 毫秒，旧响应返回 295 字节，读取屏幕中心像素确认仍为第 20 页。以上三个测试环境均未预取第 89、91 页。这些结果用于确认请求顺序和过期响应处理，不能推算实际书库的网络耗时。

**验收边界**　Web 已用桌面和移动视口验证。Android 已用小米 M2102K1AC 真机验证阅读和下载，下载测试覆盖 1、10、42 页三份样例的重复入队、完成校验与离线解码。普通手机无法验证电子纸残影。iOS 在此 Windows 工作区完成 Swift 语法、共享规则和 Readium 版本检查，Xcode 构建和真机往返仍待验收。系统分享面板的外部收件流程未执行。

## P3 实现进展（2026-12-27，工作区代码）

| 编号 | 入口与适用范围 | 读者可以做什么 |
| --- | --- | --- |
| B25 | 三端 · 本页操作 → 识别与翻译 | 识别整页或框选区域，校对后复制原文、翻译或复制译文。可选简体中文、繁体中文、日文、韩文和英文。 |
| B26 | 三端 · 从书库打开 CB7 或 7z | 扫描后在线按页读。iOS、Android 下载原件后也可在设备上打开。 |
| B27 | 三端 · 目录、压缩包密码 | 合订包的子卷按自然顺序排列，可点子卷名跳到起始页。加密 ZIP、RAR 打开时输入密码，输错可重试，重新打开时需再次输入。 |
| B28 | 三端 · 图片 EPUB、MOBI → 阅读设置 → 切换到漫画布局 | 沿用原电子书入口。纯图书可配对跨页、拆读宽图和加漫画书签。切回电子书后仍能接着读，同一章的多张图分开定位。含正文的书保持电子书布局。 |
| B29 | 三端 · 打开含 AVIF、HEIC、HEIF 的漫画 | 在线阅读可取得适合显示的页图。保存原图时保留源文件格式。原生端也能从下载的漫画中解码。 |
| C14 | Web · 本页操作 → 保存整卷供离线阅读 | 显示进度、占用空间和可离线状态。关闭标签页后可从离线页重开。取消或中断不会标记完成。联网后回传进度，移除副本保留进度与书签。原生端沿用下载中心。 |

**识别与翻译**　识别在设备上完成。翻译优先使用设备支持的语言对，首次使用可能需要下载语言包。iOS 18 及以上可调用系统翻译。设备无法翻译时，可以选择在浏览器中打开 Google 翻译，这时才会把当前文字交给网页。

**离线入口**　浏览器断网冷启动需要可用的 Service Worker，通常通过 HTTPS 或本机 localhost 访问。普通 HTTP 下，请保留已打开的标签页。保存加密卷需要浏览器提供 Web Crypto，离线重开仍需原密码。

**跨端实测**　使用隔离书库扫描真实样本。Web 保存含嵌套 CBZ 的 CB7 后关掉标签页，断网重开，逐页核对 AVIF、HEIC、PNG，重新联网后同步第 3 页。Android 真机接着打开，回到第 2 页并添加书签。纯图 EPUB 和 MOBI 从 Web 的第 4 张图接读，Android 改到第 2 张图并添加书签。新浏览器打开这三本书时均显示第 2 页和同一枚书签，服务端进度版本保持不变。加密 CBZ 覆盖了在线及离线输错密码后重试，原生端另验证了加密 RAR。

**验收范围**　生产构建下的桌面和移动版 Chrome 已验证阅读、离线冷启动、真实文字识别及复制。浏览器本机翻译接口使用测试替身。Android 使用小米 M2102K1AC 真机，另验证了下载英文至中文的翻译模型并得到中文译文。iOS 已接入同一组样本，通过 Swift 语法、Readium 依赖和解包接口检查。Xcode 构建与 iPhone 真机验收待完成。

**后续范围**　调研矩阵和配套工作簿的优先级到 P3 为止，尚未列出 P4 条目。

## 调研基线

**以下矩阵保留改动前的调研基线。** B03 的常驻切卷栏、C04 卷末提示、B11 临时合页、B17 的进度条标记、B24 逐格阅读和 C13 新建局部书签已移除。B25 的文字框选仍可使用。

当时 iOS 漫画缺少书签，Web 的跨卷能力只覆盖部分路径，Android 写入的漫画位置在 Web 上有恢复风险。

调研基线为 2026-12-26 的 `86c4d84db`（v1.8.1 准备提交）。范围从书库打开漫画开始，覆盖在线和已下载内容、阅读界面、进度、书签、异常恢复及换卷。PDF 和可重排电子书即使内容是漫画，也走各自的阅读器，单独说明可借鉴的地方。

- **现有功能**按当前代码和调用链判断。已接入用“有”或实际操作表示，“部分”指只覆盖部分场景，“缺”表示在该端漫画路径未找到实现。读过测试源码，不代表三端运行验收通过。
- **竞品缺口**只收录有产品说明、帮助文档或开发者商店说明支持的行为。优点按减少操作、保护阅读位置和看清画面判断，未做竞品实机性能排名。部分功能需付费。
- **产品建议**结合自托管书库和三端接力提出。P0 优先处理已有体验断点，P1 优先考虑高频操作，P2 面向特定场景，P3 先评估成本与需求。优先级为建议，未排期。

## 一、我们已经实现的功能

默认是从左到右、分页单页、适配宽度、100% 缩放、原图、平移动画。封面默认参与配对，双页间距为 0。以下按读者使用顺序列出，依据编号对应本节末尾的源码入口。

| 编号 | 环节 | 功能 | Web | iOS | Android | 实际行为与边界 | 依据 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A01 | 打开 | 开始看、继续看 | 有 | 有 | 有 | 图书详情可进入起始卷或继续上次阅读的卷，卷内另行恢复位置。 | 详情、进度 |
| A02 | 打开 | 从详情预览指定页 | 有 | 有 | 有 | 点击预览图直达该页。指定页优先于历史位置。 | 详情、会话 |
| A03 | 打开 | 标记已读、未读 | 详情页 | 详情页 | 详情页 | 可在图书管理入口改变阅读状态。与卷内翻页进度、书签分开。 | 详情 |
| A04 | 格式 | CBZ、ZIP、CBR、RAR 图片包 | 在线 | 在线及本地 | 在线及本地 | 书库解析归档页。原生端另能直接打开已完成下载的归档原件。 | 交付、本地 |
| A05 | 格式 | 图片目录 IMAGE_DIR | 在线 | 在线及本地 | 在线及本地 | 服务端逐页交付。原生端下载后按页集合打开，保留原有顺序。 | 交付、本地 |
| A06 | 格式 | JPEG、PNG、GIF、WebP | 有 | 有 | 有 | 公共契约识别这四类页图。支持读取 GIF 与完整播放动图是两项能力，后者未验收。 | 规则、交付 |
| A07 | 加载 | 按需加载页面 | 有 | 有 | 有 | 在线打开使用清单和页请求，翻页不用先传完整压缩包。清单版本与页请求绑定。 | 交付、会话 |
| A08 | 加载 | 原图与省流 | 在线 | 在线 | 在线 | 省流尝试转 WebP，只有体积变小才替换。动图、转换失败或没有收益时返回原图。 | 画质 |
| A09 | 加载 | 已下载卷离线打开 | 缺 | 有 | 有 | 原生端复用下载中心已校验的原件或页集合。Web 的原文件存储没有覆盖漫画。 | 本地、交付 |
| A10 | 加载 | 分页时提前准备相邻页 | 相邻画面 | 邻页缓存 | 相邻画面 | Web 复用前中后三组画面，iOS 预取并清理窗口外图片，Android 分页器保留相邻项。 | 绘制 |
| A11 | 加载 | 连续阅读按视野加载 | 懒加载 | 可见页视图 | 懒列表 | Web 保留页面占位并提前加载附近图片。原生端按可见区域组织视图。未测长卷内存。 | 绘制 |
| A12 | 布局 | 横向分页、竖向连续 | 有 | 有 | 有 | 连续模式使用单页、适配宽度、纵向无额外页间距。图片文件内自带的白边会保留。 | 排版、绘制 |
| A13 | 布局 | 分页单页、双页 | 有 | 有 | 有 | 双页按原页顺序成对排列，落单页可以单独显示。未按横图内容自动拆分或重组。 | 排版 |
| A14 | 布局 | 左翻、右翻 | 有 | 有 | 有 | 可选从左到右或从右到左。双页左右顺序和横向操作随方向变化，原页号不倒排。 | 排版、输入 |
| A15 | 布局 | 双页封面单显 | 有 | 有 | 有 | 关闭时为 1+2、3+4，开启时为 1、2+3、4+5。只改变整卷的起始配对。 | 排版 |
| A16 | 布局 | 双页中缝 | 有 | 有 | 有 | 双页间距有 0、8、16、24 四档，连续模式不使用这项间距。 | 设置、排版 |
| A17 | 布局 | 页面适配 | 四档 | 四档 | 四档 | 分页提供宽度、高度、完整、原始。各端容器和解码尺寸不同，原始档不保证逐像素等大。 | 设置、绘制 |
| A18 | 布局 | 宽屏控制页宽 | 有 | 有 | 有 | 设置范围为 600 至 1350，步长 10。可用宽度不超过 640 时铺满。三端分别用 CSS px、pt、dp。 | 设置、外壳 |
| A19 | 布局 | 保留当前原页 | 有 | 有 | 有 | 跳到双页中的第二张后，仍可区分目标页和这一组的起始页。切回单页以原页为目标。 | 排版、样例 |
| A20 | 缩放 | 设置基础缩放比例 | 有 | 有 | 有 | 范围为 60% 至 240%，设置步长为 10 个百分点。手势的临时倍率不等同于保存的偏好。 | 设置、绘制 |
| A21 | 缩放 | 阅读器内双指缩放 | 缺 | 有 | 有 | iOS 和 Android 的分页及连续模式均有缩放手势。Web 外壳双指逻辑仅接到 PDF，漫画仍可用设置调倍率。 | 输入、绘制 |
| A22 | 缩放 | 放大后平移 | 有 | 有 | 有 | Web、Android 放大时横滑优先移动图片。iOS 按内容能否滚动启用内层拖动。 | 绘制 |
| A23 | 操作 | 点击区域与中部菜单 | 有 | 有 | 有 | 点击预设支持交换翻页与仅显示菜单，每格可单独调整和恢复。可呼出或收起控制栏，查看目录、外观和设置。 | 输入、外壳 |
| A24 | 操作 | 拖动分页、启停滑动翻页 | 有 | 有 | 有 | 横向分页可滑动，允许关闭。竖向连续保留滚动。Web 可跟随拖动显示相邻页。 | 输入、绘制 |
| A25 | 操作 | 键盘翻页 | 方向键等 | 外接键盘 | 方向键等 | Web 另有 Home、End、PageUp、PageDown 和空格。iOS 支持上下左右和空格，Android 支持左右、翻页键和空格。 | 输入 |
| A26 | 操作 | 音量键翻页 | 缺 | 缺 | 有 | Android 可开启音量加翻前页、音量减翻后页。Web 设置排除了音量键，iOS 未开放。 | 输入 |
| A27 | 操作 | 翻页动效及减少动态效果 | 有 | 有 | 有 | 可选平移或关闭。系统减少动画设置会影响应用控制的动画，手指直接拖动由各端处理。 | 设置、绘制 |
| A28 | 找页 | 阅读器内页码目录 | 数字网格 | 标题或页码列表 | 横向页码条 | 均可选页并标识当前位置。卷内目录以页为单位，没有把详情预览图带到目录里。 | 目录 |
| A29 | 找页 | 拖动进度条跳页 | 有 | 有 | 有 | 进度换算到原页。双页显示进度取本组最后一页，当前选中页可能是左页或右页。 | 排版、目录 |
| A30 | 换卷 | 阅读中切换同书卷册 | 有 | 缺 | 缺 | Web 在有多个可见资源时列出资源或话。原生漫画目录只列本卷页面，可退出回详情选卷。 | 目录、会话 |
| A31 | 换卷 | 卷尾继续下一卷 | 部分 | 缺 | 缺 | Web 分页末尾再发下一页命令可请求下一资源，连续模式在边界停止。未见反向跨卷或三端无缝衔接。 | 会话 |
| A32 | 续读 | 本机保存、联网同步 | 有 | 有 | 有 | Reader v5 按书和资源保存位置。正常启动优先指定目标、本机待同步位置、服务器位置，再从头读。 | 进度 |
| A33 | 续读 | 其他设备的进度提醒 | 有 | 有 | 有 | 阅读期间检查到其他设备的新位置可提示并由读者选择跳转或关闭，不直接抢走当前页。 | 进度、外壳 |
| A34 | 续读 | 换端恢复原页 | 部分 | 按页地址 | 按页地址或页号 | 模拟第 18 页只含页地址时，Web 打开落在首页，跳书签失败。Android 到 Web 真机互传待验。 | 进度、定位 |
| A35 | 书签 | 添加、删除、列出、跳转 | 有 | 缺 | 有 | Web、Android 可在漫画中标记原页，Android 另可撤销变更。iOS 漫画未启用通用书签控件。 | 书签 |
| A36 | 书签 | 本地保存与服务端同步 | 部分 | 缺 | 有 | Web 可本地保存和远端读写，写失败时未见持久待传队列。Android 维护待同步集合。跨端跳转仍受 A34 影响。 | 书签、定位 |
| A37 | 外观 | 五种主题、跟随系统 | 有 | 有 | 有 | 白天、暖色、护眼绿、夜间、纯黑，作用于阅读背景和控件。漫画像素不会随夜间主题自动反色。 | 设置、外壳 |
| A38 | 外观 | 进度样式和常显时钟 | 有 | 有 | 有 | 自动、百分比、当前位置、剩余量、隐藏。时钟可单独开关。 | 设置、外壳 |
| A39 | 外观 | 阅读时保持屏幕唤醒 | 依浏览器 | 有 | 有 | Web 依赖浏览器开放屏幕唤醒能力。原生端随阅读界面启用和释放。 | 外壳 |
| A40 | 外观 | 墨水屏模式 | 缺 | 缺 | 有 | Android 使用高对比配色、减少应用动画，保留原主题和翻页偏好。没有逐页刷新的专门开关。 | 设置、外壳 |
| A41 | 设置 | 保存偏好与恢复默认 | 有 | 有 | 有 | 本机按服务器和账号保存。重置影响当前范围内各阅读格式，不清除进度、书签或下载。未见按漫画单独保存。 | 设置 |
| A42 | 恢复 | 打开失败后重试 | 有 | 有 | 有 | 可重新打开。普通漫画读页失败不触发整卷隐式下载。 | 交付、本地、外壳 |
| A43 | 恢复 | 当前页出错后原位重试 | 有 | 缺 | 部分 | Web 普通加载失败可重试本页。iOS 可见页出错时弹窗，预取失败进入视野再试。Android 解码或内存错误有页内重试。 | 绘制、外壳 |
| A44 | 恢复 | 单页损坏与整包错误分开 | 有 | 有 | 有 | 契约允许单独隔离坏页并保留页序。归档结构、完整性或版本变化可能影响整卷，各端提示和恢复方式有差别。 | 规则、交付、绘制 |

### 第 18 页对照与三端差异

- **换设备续读（A34）**。Android 用 Readium Kotlin 3.3.0 的 `locatorFromLink` 生成位置，展示页号另存。核对本机该版本的 `Manifest.locatorFromLink`，普通页链接会生成页地址和页内进度，未填 `locations.position`。用仓库的 Web 漫画适配器和测试模拟页面重放两份记录，均为 42 页中的第 18 页，页地址均为 `pages/17`，展示页号也均为 18。带 `position=18` 时打开和书签跳转均落在第 18 页。使用仅含 `progression=0` 的位置时，打开落在第 1 页，书签跳转返回 `LOCATION_RESTORE_FAILED`。这是适配器级复现，尚未用 Android 真机写入后在浏览器重现。
- **书签（A35–A36）**。iOS 漫画采用的能力配置明确关闭书签，默认操作为空。Web 的本地集合与远端集合会合并，若离线删除后上传失败，重开后旧书签可能重现。Android 有待同步集合和撤销。应分别验证“能看到”“能跳回”“删除后不会回来”。
- **跨卷（A30–A31）**。Web 分页的下一页命令在卷尾调用下一资源回调，连续模式返回到达边界。这个回调无法证明自然滑到底会自动连读。原生两端的漫画目录由当前卷页面构建。
- **长图（A12、A32）**。一幅长图可以占据多屏。三端现有持久位置以原页为主。Web 在同一会话改变宽度时会计算页内偏移，但退出重开时读回的是页级位置。换宽、重新打开和跨端恢复应分开验收。

### 本节源码与验证入口

- **详情** · [Web 图书动作](../apps/web/features/books/book-detail-page.tsx)、[页预览](../apps/web/features/books/ui/resource-detail-view.tsx)、[预览跳转](../apps/web/features/books/model/resource-detail.ts)、[iOS 详情](../apps/mobile/iosApp/ErmaoLibrary/Features/Work/WorkDetailView.swift)、[Android 详情](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/library/ui/WorkDetailScreen.kt)。
- **规则** · [漫画页格式和完整性策略](../packages/reader-contracts/reader-safety-policy.json#L913)、[原件与章节交付](architecture-decisions.md#reader-原件与章节)。
- **交付** · [服务端清单与页请求](../apps/api-python/app/modules/reader/presentation/v5.py#L953)、[Web 启动](../apps/web/features/reader/v3/api.ts#L313)、[移动端启动](../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader/application/ReaderBootstrap.kt#L274)。
- **画质** · [Web 请求](../apps/web/features/reader/v3/adapters/comic-adapter.ts#L69)、[移动端请求](../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader/infrastructure/KtorComicPageServerPort.kt#L35)、[媒体层读取参数](../apps/api-python/app/modules/media/infrastructure/http_streaming.py#L329)、[转换与回退](../apps/api-python/app/modules/media/infrastructure/http_streaming.py#L612)、[目录与归档分支](../apps/api-python/app/modules/media/infrastructure/http_streaming.py#L1216)。路由把原请求传给媒体层，省流在这一层生效。
- **本地** · [下载与打开决策](../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader/application/ReaderLaunchCoordinator.kt)、[iOS 入口](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosReaderComposition.swift#L434)、[iOS 归档](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosCbzPublicationFactory.swift#L79)、[Android 入口](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/presentation/ReaderActivity.kt#L1099)、[Android 图片目录](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/ImageDirectoryReadiumPublicationFactory.kt)。
- **设置** · [统一设置表](../packages/reader-contracts/reader-settings.json)、[Web 默认值](../packages/reader-core/src/preferences.ts#L40)、[原生默认值](../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader/domain/ReaderPreferences.kt#L212)、[偏好版本与平台差异](mobile-reader-architecture.md#13-unified-reader-settings)。
- **排版** · [Web 页序、配对和进度](../apps/web/features/reader/v3/adapters/comic-model.ts)、[移动端共享排版](../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader/domain/ComicReaderSemantics.kt#L194)、[跨语言样例](../packages/reader-contracts/fixtures/comic-reader-semantics-v1.json)。
- **绘制** · [Web 分页](../apps/web/features/reader/v3/adapters/comic-track.ts)、[Web 连续](../apps/web/features/reader/v3/adapters/comic-continuous.ts)、[iOS 导航器](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosComicNavigatorViewController.swift)、[Android 导航器](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/ComicNavigatorFragment.kt)。
- **输入** · [Web 键盘和点击](../apps/web/features/reader/v3/input-router.ts#L62)、[Web 触摸](../apps/web/features/reader/reader-shell.tsx#L727)、[Web 音量键可用性](../apps/web/features/reader/reader-shell.tsx#L1535)、[iOS 手势和键盘](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosComicNavigatorViewController.swift#L552)、[Android 硬件键](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/presentation/ReaderActivity.kt#L294)。
- **外壳** · [Web 控制栏](../apps/web/features/reader/reader-shell.tsx)、[iOS 漫画视图](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosComicReaderView.swift)、[iOS 控制栏](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosReaderControls.swift)、[Android 控制栏](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/presentation/ReaderScreen.kt)。
- **目录** · [Web 资源与页码](../apps/web/features/reader/reader-shell.tsx#L1377)、[iOS 页目录](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosReaderControlAdapters.swift#L70)、[Android 页码条](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/presentation/ReaderScreen.kt#L2356)。
- **会话** · [Web 下一资源](../apps/web/features/reader/v3/reader-engine-runtime.tsx#L212)、[分页与连续边界](../apps/web/features/reader/v3/adapters/comic-adapter.ts#L443)、[iOS 漫画会话](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosComicReaderSession.swift)、[Android 漫画会话](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/ReadiumComicSession.kt)。
- **进度** · [v5 进度规则](architecture-decisions.md#reader-v5-进度)、[Web 恢复](../apps/web/features/reader/v3/reader-v3-page.tsx#L298)、[iOS 恢复](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosComicReaderSession.swift#L266)、[Android 恢复](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/ReadiumComicSession.kt#L229)。
- **定位** · [Web 页号读取](../apps/web/lib/reader/v5-locator.ts#L34)、[Web 启动选择](../apps/web/features/reader/v3/adapters/comic-adapter.ts#L267)、[Web 书签跳转](../apps/web/features/reader/v3/adapters/comic-adapter.ts#L356)、[iOS 位置生成](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosComicNavigatorViewController.swift#L684)、[Android 生成和解析](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/ReadiumComicSession.kt#L493)、[Android 位置上报](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/ReadiumComicSession.kt#L552)。
- **书签** · [Web 本地与远端](../apps/web/features/reader/v3/reader-engine-runtime.tsx#L445)、[iOS 能力来源](../apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader/public.kt#L86)、[iOS 默认操作](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosReaderControlSession.swift#L62)、[Android 同步](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/AndroidReaderBookmarkCoordinator.kt)、[Android 跳转](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/infrastructure/ReadiumComicSession.kt#L532)。
- **样例** · 本次运行 [Web 适配器测试](../apps/web/features/reader/v3/adapters/comic-adapter.test.ts)、[画面尺寸测试](../apps/web/features/reader/v3/adapters/comic-model.test.ts)、[跨端语义对照](../apps/web/features/reader/v3/adapters/comic-semantics-conformance.test.ts)，共 10 项通过。现有[漫画进度样例](../packages/reader-contracts/fixtures/reader-v5/comic.json)含明确页号，未覆盖上述无页号输入。
- **仅读取** · [Web 漫画端到端场景](../apps/web/e2e/comic-reader.spec.ts)、[移动端共享语义测试](../apps/mobile/shared/src/commonTest/kotlin/com/ermao/library/shared/modules/reader/ComicReaderSemanticsTest.kt)、[iOS 归档测试](../apps/mobile/iosApp/ErmaoLibraryTests/CbzPublicationTests.swift)、[后端漫画导入与阅读测试](../apps/api-python/tests/integration/modules/imports/test_comic_pipeline_reader.py)。

## 二、其他阅读器已有、我们还缺少的功能

对照了 8 款产品。Web 侧重点看 Komga、Kavita，Android 看 Mihon、CDisplayEx，iOS 和 iPad 看 Panels、可达阅读器、喔喔漫画、微光漫卷。下表按**缺少的具体动作**列项。“三端”指三端都未找到该动作，其余写明涉及的端。已有局部能力可通过 A 编号回查。产品名链接到对应说明。

| 编号 | 环节 | 缺少的功能 | 涉及端 | 优先级 | 竞品怎么做 | 给二毛读者带来的变化 | 产品来源 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| B01 | 找页 | 阅读器内缩略图总览 | 三端 | P1 | 用整卷缩略图浏览和跳转。 | 凭画面找页，无需退回详情页（A02）。 | [Komga][komga] |
| B02 | 找页 | 拖进度条时看缩略图 | 三端 | P1 | 拖动进度条可浏览连续缩略图。 | 松手前预览，减少反复跳页（A29）。 | [喔喔漫画][wow] |
| B03 | 换卷 | 上一卷、下一卷直达 | 三端 | P1 | 在控制栏按顺序切换前后卷。 | 可直接回看上卷结尾（A30、A31）。 | [Kavita][kavita] |
| B04 | 设置 | 按书或系列保存阅读方式 | 三端 | P1 | 系列或书库可关联阅读配置，也可以区分设备。 | 日漫右翻、条漫连续，各书偏好独立（A41）。 | [Kavita 阅读配置][profiles] |
| B05 | 布局 | 按元数据自动选阅读方向 | 三端 | P1 | 打开时使用图书声明的阅读方向。 | 第一次读日漫无需试翻，仍可手动覆盖 A14。 | [Komga][komga]、[微光漫卷][glow] |
| B06 | 布局 | 横竖屏分别记住布局 | 三端 | P1 | 屏幕方向变化时使用不同的组页和适配方式。 | 手机竖屏单页，平板横屏双页，旋转后不用重新改 A13。 | [CDisplayEx][cd] |
| B07 | 布局 | 横向大图在双页中独显 | 三端 | P1 | 两页并排时，遇到宽大于高的图片就单独展示。 | 已经合成的跨页不会再挤进半个屏幕，后续从下一张重新配对。 | [Komga][komga] |
| B08 | 布局 | 宽图按方向拆读 | 三端 | P1 | 可先右后左或先左后右分两屏读，也可保留整图。 | 竖屏看跨页小字时，两半有明确顺序，减少来回拖图。 | [Kavita][kavita] |
| B09 | 缩放 | 双击局部放大、单指看细节 | 三端 | P1 | 双击缩放，或用一根手指控制放大和移动。 | 小屏单手看对白，双击回到整页。弥补 A20–A21 的操作成本。 | [Mihon][mihon]、[Panels][panels] |
| B10 | 扫描件 | 自动裁掉白边、黑边 | 三端 | P1 | 识别空白边缘，按书保存裁边选项。 | 让正文在原屏幕上更大，保留随时查看完整原图的入口。 | [CDisplayEx 设置][cds]、[微光漫卷][glow] |
| B11 | 布局 | 临时合页与左右互换 | 三端 | P2 | 竖屏锁定时长按临时查看跨页，可调换左右页。 | 看完大场景即可回到原来的拆页方式，无需改变全卷。 | [可达阅读器][keda] |
| B12 | 布局 | 竖向逐页翻动 | 三端 | P2 | 上下翻动一次切换一页，另保留长条滚动。 | 喜欢上下滑又需要明确停页的读者，不用在 A12 两种方式间妥协。 | [Komga][komga]、[Kavita][kavita] |
| B13 | 条漫 | 调整侧边留白和上下页距 | 三端 | P2 | 条漫独立控制两侧留白或图片间隔。 | 宽屏可缩窄阅读区域，分镜紧贴与留白可按作品调整，独立于 A16。 | [Mihon][mihon]、[喔喔漫画][wow] |
| B14 | 操作 | 自定义点击热区 | 三端 | P2 | 提供边缘、L 形或九宫格布局，支持按方向反转。 | 左右手单手阅读时可让拇指附近主要用于下一页，减少误触。 | [Mihon][mihon]、[喔喔漫画][wow] |
| B15 | 操作 | 定时翻页与匀速滚动 | 三端 | P2 | 分页设置翻页间隔，条漫按速度自动向下滚动。 | 支架阅读时可腾出双手。触摸暂停后能从原处继续。 | [微光漫卷][glow] |
| B16 | 找页 | 输入页码直达 | 三端 | P2 | 桌面按 G 唤起跳页输入框。 | 对照实体页码或查找几百页合订本时，直接输入页号。 | [Kavita][kavita] |
| B17 | 书签 | 命名书签与进度条标记 | 三端 | P2 | 书签可重命名，或在缩略图和进度条标出已收藏页。 | 给名场面命名，重新翻阅时能看到下一处标记。 | [喔喔漫画][wow]、[CDisplayEx][cd] |
| B18 | 单页 | 长按保存、分享或设封面 | 三端 | P2 | 从当前页唤起保存、复制、分享和设置封面操作。 | 无需先导出整卷再解压找图。与保存位置的 A35 分开。 | [Mihon][mihon] |
| B19 | 画面 | 单独调暗漫画、调整对比度 | 三端 | P2 | 阅读器提供亮度控制，部分产品还能改色温、墨色或反色。 | 夜间白纸页也能变暗，读者可保留喜欢的界面主题。 | [Kavita][kavita]、[喔喔漫画][wow] |
| B20 | 扫描件 | 去黄、锐化与去网点 | 三端 | P2 | 老扫描件可校正白平衡，黑白网点可单独处理。 | 让泛黄底色和粗网纹较重的藏书更容易辨认，原件保持不变。 | [CDisplayEx][cd]、[喔喔漫画][wow] |
| B21 | 换卷 | 按阅读状态跳过卷或话 | 三端 | P2 | 可选择跳过已读、重复或过滤的章节。 | 补读长系列时减少手动筛选，仍可随时回看原顺序。 | [Mihon][mihon] |
| B22 | 离线 | 一键下载接下来几卷 | iOS、Android | P2 | 从当前阅读卷开始，按顺序选中后续若干卷下载。 | 沿用现有下载管理，通勤前不必手动逐卷挑选。 | [喔喔漫画][wow] |
| B23 | 墨水屏 | 翻页刷新以减轻残影 | Android | P2 | 可启用换页闪屏刷新。 | A40 已有高对比和少动画，可再处理黑白漫画翻页残影。 | [Mihon][mihon] |
| B24 | 分镜 | 按画格逐格阅读 | 三端 | P3 | 依次聚焦单个画格。 | 手机看密集分镜时少做缩放。复杂跨格对白仍需能回整页。 | [Panels][panels] |
| B25 | 文字 | 图片文字识别、复制和翻译 | 三端 | P3 | 从漫画页选取文字后复制或翻译。 | 读外语漫画时不用在截图、识别和词典之间反复切换。 | [Panels][panels] |
| B26 | 格式 | CB7、7z 图片包 | 三端 | P3 | 可直接打开 7z 系列漫画包。 | 减少存量收藏重新打包的工作，涉及扫描、在线送页与原生离线解包。 | [Panels][panels]、[喔喔漫画][wow] |
| B27 | 格式 | 嵌套压缩包与加密包阅读 | 三端 | P3 | 可进入压缩包内的子档案，也可打开带密码的 ZIP、RAR。 | 合订包不必先按卷拆开处理。需另评估页序、密码交互和随机读取。 | [可达阅读器][keda] |
| B28 | 格式 | 纯图片电子书使用漫画布局 | 三端 | P3 | 纯图 EPUB 或 MOBI 可按图片漫画阅读。 | 书库中已有的图片电子书也能使用跨页配对和拆读，保留现有电子书入口。 | [可达阅读器][keda] |
| B29 | 格式 | AVIF、HEIC 等页图 | 三端 | P3 | 可读取 AVIF、HEIC 等新格式图片。 | 补足 A06 以外的收藏，需要验证三端解码和在线交付能力。 | [可达阅读器][keda] |

[komga]: https://komga.org/docs/guides/webreader-divina/
[kavita]: https://wiki.kavitareader.com/guides/readers/comic-manga/
[profiles]: https://wiki.kavitareader.com/guides/user-settings/reading-profiles/
[mihon]: https://mihon.app/docs/guides/reader-settings
[cd]: https://www.cdisplayex.com/mobile/reader/
[cds]: https://www.cdisplayex.com/mobile/settings/
[panels]: https://www.panels.app/
[keda]: https://apps.apple.com/cn/app/可达阅读器-离线图片阅读器/id1545372338
[wow]: https://apps.apple.com/cn/app/喔喔漫画-本地与nas网盘离线阅读器/id6446871528?platform=ipad
[glow]: https://apps.apple.com/am/app/微光漫卷-离线图片阅读器/id6829142764?platform=ipad

## 三、值得加入的改进

下列是针对二毛使用场景的建议。前三项处理已有功能的断点，后续建议围绕自托管书库、长图和跨设备体验。验收场景是预期结果。

| 编号 | 环节 | 建议 | 优先级 | 涉及端 | 读者能做什么 | 怎样验证 | 关联 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| C01 | 续读 | 同一原页跨端接力 | P0 | 三端 | 从手机换到电脑，续读和书签都能回原页。定位失败时可重试。 | 三端双向互测第 18 页，分别使用带页号和只有页地址的记录。定位失败时保留原进度。 | A32–A36 |
| C02 | 书签 | 补齐 iOS 书签与离线变更 | P0 | iOS、Web | 手机标页，电脑跳回。断网新增或删除，可查看待同步状态。 | 用 iOS 新增，在 Web 离线删除，重开联网后用 Android 检查。删除项不复现，未动项保留。 | A35–A36 |
| C03 | 恢复 | 出错只重试那一页 | P1 | 三端 | 双页某侧加载失败时另一侧仍能看。读者可原位重试，或先看下一页。书源已更新时可刷新卷册。 | 让第 8 页请求中断，再单独制造清单过期。前者只补第 8 页，后者明确提示版本变化，不重复请求旧页。 | A07、A43–A44 |
| C04 | 换卷 | 卷尾显示下一卷的实际状态 | P1 | 三端 | 到卷尾看到下一卷名称、上次读到哪、是否已下载，可选继续、从头看或返回目录。 | 测下一卷未读、已读一半、离线有副本、末卷四种情况。只展示当前有权访问的卷，预览不写新卷进度。 | A30–A33、B03 |
| C05 | 条漫 | 长图续读到同一格附近 | P1 | 三端 | 长图在中段退出，重新打开或换屏幕宽度后接着看同一段。 | 用一张超过五屏的长图，在中段对白处切后台、重开并换端。对白仍在视野内，普通翻页书仍按原页定位。 | A12、A32–A34 |
| C06 | 找页 | 临时回看，松手回原处 | P1 | 三端 | 按住缩略图查看前文或人物关系，松手回原页。想停留时再明确跳转。 | 第 80 页预览第 12 页后取消，画面、缩放和另一设备的续读位置仍在第 80 页。确认后才更新到第 12 页。 | A29、B01–B02 |
| C07 | 布局 | 从当前页重新配对 | P1 | 三端 | 扫描包中间夹了一张插页，读者让这一页单独显示，下一页起重新配对。可撤销。 | 在第 15 页修正后，前 14 页不变，16 和 17 并排。切回单页或点旧书签仍找得到原图。 | A13–A16、B07–B08 |
| C08 | 操作 | 放大、看图和翻页互不打架 | P1 | 三端 | 补上 Web 漫画双指缩放。放大后拖图到边缘不会突然翻页，再次有意翻动才换页。 | 在左翻和右翻下捏合、拖至两侧、反向拖动、松手再翻。焦点跟手，未发生额外换页，双击可还原。 | A20–A24、B09 |
| C09 | 画质 | 省流阅读，单页临时看原图 | P2 | 三端在线 | 平时省流，遇到地图或小字只对当前页请求原图，翻走后继续省流。 | 先用确实返回省流图的样例，切换时保持当前倍率与视野。检查邻页仍用原偏好，若已是原图则不重复下载。 | A08、A20 |
| C10 | 加载 | 按阅读动作安排加载顺序 | P2 | 三端在线 | 连续快翻或拖进度条时，先显示停下来的那一页，再补相邻页。 | 慢网下从第 3 页快速跳到 90 页，再返回 20 页。旧请求晚到也不会盖住新页。记录首张可读图耗时和多余字节。 | A10–A11、B02 |
| C11 | 条漫 | 长图逐屏翻阅与位置提示 | P2 | 三端 | 长图上点击下一步只向下移一屏并保留少量重叠，可短暂标出上次读到的边界。 | 用单张超长图和多张拼接图逐屏前后阅读。首尾对白都能看到，跨图边界不会越过未读内容。 | A12、A23、C05 |
| C12 | 扫描件 | 给坏页留下修复线索 | P2 | 三端 | 单页损坏时能复制书名、卷名、页号及错误类型，交给书库维护者。 | 同卷有两处损坏时能区分页号。复制信息后继续翻页，书签、原包和其他页面保持不变。 | A43–A44 |
| C13 | 书签 | 保存局部画面位置 | P2 | 三端 | 收藏跨页里一张地图或长图中的人物，不必重看整页找细节。 | 手机框选一处对白，平板打开仍能看到该区域。原页可见并能一键退出局部视图。 | A35、B17、C05 |
| C14 | 离线 | 浏览器提前备好当前卷 | P3 | Web | 在电脑或平板浏览器主动选择一卷离线阅读，能看到占用空间并清理。 | 存完后断网冷启动验证整卷可读，联网后接续进度。中断时不把不完整的卷标为可离线。 | A07–A09 |

### 建议实施顺序

1. **先修换端丢页和书签断点**。用 C01 的第 18 页用例补上当前测试的空白，再做 C02。复用 Reader v5 位置、书签接口和既有同步机制，由漫画适配器识别引擎位置，服务端继续透传。跨端验证加入在线归档、已下载归档和图片目录。
2. **再打通找页和换卷**。B01、B02 和 C06 共用[卷册详情的分页预览](../apps/api-python/app/modules/library/application/resource_details.py#L211)，先确认缩略图请求成本。B03 和 C04 复用已授权的[同书资源列表](../apps/api-python/app/modules/reader/application/resource_reader_v5.py#L146)，原生离线优先检查现有下载记录。
3. **分两组改善阅读画面**。日漫与扫描件先做 B04、B06–B10、C07–C08，条漫先做 C05、C11。两组共用原页身份。用夹有横图和插页的右翻卷、单张长图与多图条漫分别验证，关注错页、漏看对白和缩放误翻。
4. **最后评估成本较高的能力**。先测真实书库中的格式需求、弱网等待和旧扫描件可读性，再决定识别、增强或新格式的投入。新增设置沿用现有机器契约，移动共用规则归入 KMP。若要改变 v5 位置语义、Web 离线交付或偏好作用范围，需要同步核对对应架构决策。
