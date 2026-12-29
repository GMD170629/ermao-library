# 可重排文本、漫画与 PDF 阅读器功能对照

根据当前工作区的设置契约、导航契约、Web、Android 和 iOS 代码整理。Web 与 PWA 共用前端。第 4 节列出本次调整和可复查的场景。代码覆盖范围与实际测试范围分开记录。

**建议按用户任务分层。** 三类都需要的操作放在固定位置。两类都能处理的内容复用同一套工具。只有改变阅读对象本身的功能，才进入各自的专用设置。同一格式在各端使用相同的名称、图标含义、顺序、显示条件和反馈。桌面保留原顶栏尺寸，窄屏适配可用宽度。

## 1. 三类都要有的操作

下表按阅读任务列出共同操作和各格式的操作对象。

| 用户任务 | 可重排文本 | 漫画 | PDF | 应统一的部分 |
| --- | --- | --- | --- | --- |
| 打开、退出、沉浸阅读 | 章节正文 | 当前卷、原图 | 文档页面 | 返回、书名、唤出和收起控制栏、加载与失败重试 |
| 查目录、跳转 | 章节树、章内位置 | 选卷、缩略图、原页号 | 文档大纲、缩略图、页码 | 目录位置、当前项、跳转反馈、没有目录时的处理 |
| 查看和拖动进度 | 章节、正文位置 | 原页、长图内位置 | 原页、页内位置 | 进度条、百分比、预览与取消、释放后跳转 |
| 前进和后退 | 章节切换、翻页或滚一屏 | 翻页、翻卷或滚一屏 | 翻页或滚一屏 | 方向、可用状态和边界反馈。进度条两侧按钮按实际动作命名 |
| 续读、书签 | 文字锚点 | 卷、原图及局部位置 | 文档页和页内位置 | 添加、查看、跳回、改名、删除、同步和失败处理。重排或缩放后仍回到原内容 |
| 选择阅读方式 | 分页、滚动 | 分页、竖向连续 | 单页、连续纵向 | 同一处切换，切换后保留位置。页宽在宽屏可调，窄屏沿用铺满规则 |
| 自动阅读 | 定时翻页、匀速滚屏 | 定时翻页、条漫滚屏 | 定时翻页、连续滚屏 | 启动、暂停、继续、调速、结束、触摸中断和到末尾的行为。翻页用秒，滚屏用速度 |
| 外观和状态 | 正文配色、书名、章节 | 阅读背景、卷名、页码 | 阅读背景、文档名、页码 | 主题、跟随系统、进度显示、时钟、保持唤醒。三类都能选择状态栏信息 |
| 操作方式 | 文字翻页与选择 | 原图翻页、拖动和逐格 | 原页翻页、拖动和选字 | 点击区域、滑动、键盘、鼠标、可用的硬件按键。共用配置入口和预览，各模式可绑定的动作按能力提供 |
| 管理偏好 | 排版和阅读习惯 | 每本书、横竖屏布局 | 文档的缩放和裁边 | 同步设置、恢复默认值都应说明影响范围，保留各自的保存单位 |

**底栏顺序**　目录 → 笔记或书签 → 外观 → 设置。文本和 PDF 用「笔记」，里面放「书签」「标注」。漫画用「书签」，容纳整页与局部位置。展开、切换、收起面板时底部按钮保持原位，点击、悬停和按下效果使用同一按钮轮廓。

**顶栏沿用现有导航契约**　返回和书名之外，按下表排列。同一模式各端保持一致。

| 阅读场景 | 从左到右的动作 | 说明 |
| --- | --- | --- |
| 可重排文本 | 搜索本书 → 自动阅读 → 朗读 | 朗读按钮随播放状态变化 |
| 漫画普通模式 | 逐格阅读 → 自动阅读 → 页面配对 → 本页操作 | 分页双页时可调整配对。「识别与翻译」在本页操作里 |
| 漫画逐格模式 | 退出逐格 → 阅读方向 → 本页操作 | 方向选择按当前能力显示 |
| PDF | 搜索本书 → 自动阅读 → 识别与翻译 | 保持顶栏无听书按钮。通过「设置 → 听书 → 开始朗读」起听 |

## 2. 两类共享，按内容能力提供

| 适用对象 | 共用任务 | 保留的差异 |
| --- | --- | --- |
| 文本 + 有文字层的 PDF | 搜索、选字、复制、划线、写笔记、查找和跳回标注 | 文本按章节和字符定位，PDF 按页和文字区域定位。扫描页缺少文字时说明原因，并提供识别入口 |
| 文本 + 有可读文字的 PDF | 朗读、语速、音色、暂停和继续 | 文本从正文位置读，PDF 依赖可提取文字。自动滚屏和语音朗读是两项独立任务 |
| 漫画 + PDF | 按原页找图、缩放、平移、适配、还原、裁边 | 复用操作手势和反馈。漫画可适配高度、看原图，PDF 有整页适配及手动四边裁切 |
| 漫画 + PDF | 整页或框选识别、复制和翻译 | 复用识别结果面板。识别当前画面与建立全书可检索、可连续朗读的文字层分开评估 |
| 文本 + 漫画 | 左右阅读方向、翻页动画、单页与双页 | 文本双页是正文分栏，漫画双页是原图配对。翻页方向与文字横排、竖排分别设置 |

## 3. 应保留的专用能力

| 格式 | 专用功能 | 原因 |
| --- | --- | --- |
| 可重排文本 | 字体、字号、字重、字距、行距、段距、缩进、对齐、断词、连字、注音、标题比例、四边页边距、每行字数、双栏间距、横竖排、出版方样式、智能排版、夜间插图 | 可以重新排版正文。同一段文字在不同设备可能落在不同页 |
| 漫画 | 逐格、双击进入逐格、纵向逐页、条漫留白和图间距、宽图分半、封面独显、插页重新配对、分卷接读与跳卷、下载后续卷 | 操作对象是图像、画格和卷。原页号在切图、配对和跨卷后仍有意义 |
| 漫画 | 原图与省流画质、画面亮度与对比度、去黄、锐化、去网纹、保存或分享原图、设为卷封面 | 显示增强和原图操作分别处理，导出使用原图 |
| PDF | 纸面颜色、保留彩色、页面旋转、横向滚动锁定、四边百分比裁切、文档大纲和原页坐标 | 版面固定，需要保留图表、原始几何和文字层位置。连续滚动的额外页距已为 0，原件白边由裁边处理 |

**容易混淆的三个概念**

- **亮度**　阅读亮度和边缘调光适合三类共用。漫画画面亮度调整图像，PDF 纸色改变纸面，分别保留。
- **间距**　正文段距、条漫画面之间的距离、PDF 原件白边服务于不同任务。三者的数值独立保存。
- **同步**　阅读位置和书签按资源同步。阅读偏好按设备、服务器和账号保存，另有可选择的设置同步分组。共用入口不应让一本 PDF 的裁边覆盖另一本，也不应让漫画设置抹掉文本自定义操作。

## 4. 本次统一的操作与回归场景

| 用户任务 | 统一后的行为 | 复查方法 |
| --- | --- | --- |
| 自定义操作 | 三类都可编辑点击区域、键盘和鼠标。自定义九宫格生效时保留绑定，恢复预设后再使用翻页布局 | 在文本中绑定左上角打开外观，切到漫画、PDF 后点按。检查修改操作时能否保留其他绑定 |
| 恢复默认 | 重置通用设置和当前阅读器设置。保留其他格式的专用布局、已导入字体和自定义主题。文本与 PDF 共用朗读设置 | 改漫画页距、PDF 旋转和文本字号，分别从其中一种格式重置，再重开另两种 |
| 阅读亮度与状态栏 | 三类共用阅读亮度、边缘调光及状态栏信息入口。漫画画面增强和 PDF 纸色单独设置 | 沿左边缘调整亮度，检查正文翻页和图片拖动，再切换书名、章节等显示项 |
| 同步阅读设置 | 三类都能同步主题、操作和状态。文本提供排版等专用分组 | 切换设备并选择分组，检查未选分组和各书布局是否保留。设备间实际同步需用登录账号另行验证 |
| 自动阅读 | 顶栏与翻页设置打开同一面板。三种格式分别保存定时翻页间隔和滚屏速度 | 在设置里调速，从顶栏重开，再关闭书籍并重新打开。检查手动翻页和切到后台时是否暂停 |
| PDF 笔记 | 底栏用「笔记」，书签和标注在面板内区分。听书保留在设置中 | 检查有文字层和扫描页的书签，核对顶栏无听书按钮 |
| PDF 缩放 | 外观面板内调整缩放或一键还原整页，进度条上方不再单列缩放按钮 | 放大并平移后还原整页，反复展开、收起面板，检查进度条位置 |
| 无目录的文本 | Web 宽屏保留目录入口，与窄屏和原生端一致 | 打开没有章节与资源导航的文本，在两种宽度下查看空状态 |
| Web 高清 PDF | 整页高清画布就绪后替换底图，局部放大仍保留细节层 | 高像素密度下连续滚动、关闭再重开，核对整页仅保留一个画布 |

**设备能力另列。** 墨水屏模式和漫画翻页刷新目前属于 Android。Web 和 iOS 的音量键翻页能力未开启。保持唤醒、系统音色、分享和原生下载也受平台能力影响。核对时区分「该设备无此能力」「当前内容不适用」「同一能力缺入口」，分别记录原因。

## 5. 设置契约核对清单

[阅读设置契约](../packages/reader-contracts/reader-settings.json)共 96 项。按现有适用范围，三类共用 15 项，文本与 PDF 共用 2 项，仅标记文本 38 项、漫画 26 项、PDF 15 项。这个计数包含操作入口和细分参数。页宽有三个字段，裁边四个方向各占一项，顶栏、目录、书签等功能另有实现。

下表按用户任务组合这些字段。通用操作也可能按格式分别保存数值。每个字段仅列一次，便于查证同一个操作在不同格式下的实现。

| 操作归属 | 功能组 | 现有设置 ID |
| --- | --- | --- |
| 通用 | 主题与明暗 | `theme`、`themeMode` |
| 通用 | 阅读亮度与状态栏信息 | `brightness`、`statusItems`、`progressStyle`、`showClock`、`keepScreenAwake` |
| 通用 | 阅读方式与内容宽度 | `textFlow`、`comicFlow`、`pdfFlow`、`textPageWidth`、`comicPageWidth`、`pdfPageWidth` |
| 通用 | 自动阅读入口与调速 | `autoRead`、`comicTurnSeconds`、`comicScrollSpeed`、`pdfTurnSeconds`、`pdfScrollSpeed` |
| 通用 | 点击、滑动及按键绑定 | `tapZones`、`inputBindings`、`swipePageTurn`、`keyboardPageTurn` |
| 通用 | 恢复默认 | `reset` |
| 依设备能力 | 硬件按键与墨水屏 | `volumeKeyPageTurn`、`eInk`、`comicFlashOnTurn` |
| 文本、PDF | 朗读 | `speechSpeed`、`speechVoice` |
| 文本、漫画 | 翻页动画和阅读方向 | `epubAnimation`、`comicAnimation`、`textReadingProgression`、`comicDirection` |
| 文本、漫画 | 双页，分别实现分栏和配对 | `textSpread`、`comicSpread` |
| 漫画、PDF | 放大、适配与裁边 | `comicZoom`、`pdfZoom`、`comicFit`、`pdfFit`、`comicTrimMargins`、`pdfCrop` |
| 文本 | 字体和字号 | `fontSize`、`quickFontSize`、`fontFamily`、`localFonts`、`fontWeight` |
| 文本 | 自定义纸张主题、夜间插图 | `customThemes`、`imageFilter` |
| 文本 | 排版方向、出版方样式、标题与注音 | `textWritingMode`、`preservePublisherStyles`、`headingScale`、`ruby` |
| 文本 | 正文优化与缩进 | `optimization`、`deduplicateIndent`、`indentUnindented`、`paragraphIndent`、`fineIndent` |
| 文本 | 行距、字距、段距和对齐 | `lineHeight`、`fineLineHeight`、`letterSpacing`、`paragraphSpacing`、`fineSpacing`、`textAlign` |
| 文本 | 西文排版 | `wordSpacing`、`hyphens`、`ligatures` |
| 文本 | 页边距与行宽 | `pageMargin`、`customMargins`、`marginTop`、`marginBottom`、`marginLeft`、`marginRight`、`columnGap`、`optimalLineLength` |
| 漫画 | 纵向翻页、条漫与点击预设 | `comicVerticalPaging`、`comicStripInset`、`comicStripGap`、`comicTapLayout` |
| 漫画 | 宽图、封面和双页间距 | `comicWidePage`、`comicCoverSingle`、`comicPageGap` |
| 漫画 | 画质与扫描图像增强 | `comicQuality`、`comicBrightness`、`comicContrast`、`comicWhiteBalance`、`comicSharpen`、`comicDescreen` |
| 漫画 | 换卷规则 | `comicSkipRead`、`comicSkipDuplicates` |
| PDF | 纸色、方向与滚动锁定 | `pdfPaper`、`pdfPreserveColors`、`pdfRotation`、`pdfLockHorizontal` |
| PDF | 手动裁边 | `pdfCropLeft`、`pdfCropTop`、`pdfCropRight`、`pdfCropBottom` |

## 6. 代码依据和复核顺序

- [导航契约](../packages/reader-contracts/reader-navigation-policy.json)定义顶栏动作、滚动翻屏和 PDF 额外页距。[阅读架构](mobile-reader-architecture.md)和[漫画矩阵](comic-reader-feature-matrix.md)说明定位、偏好和分卷规则。
- Web 与 PWA 的[阅读器外层](../apps/web/features/reader/reader-shell.tsx)、[设置面板](../apps/web/features/reader/ui/reader-preferences-panel.tsx)和[自动阅读](../apps/web/features/reader/v3/use-reading-comfort.ts)决定主要入口。偏好从[页面保存逻辑](../apps/web/features/reader/v3/reader-v3-page.tsx)写入[设备存储](../apps/web/lib/reader-device-preferences.ts)。
- Android 对照[阅读控制与设置](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/presentation/ReaderScreen.kt)和[通用阅读选项](../apps/mobile/androidApp/src/main/kotlin/com/ermao/library/features/reader/presentation/ReaderComfortPanel.kt)。iOS 对照[控制栏](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosReaderControls.swift)和[设置面板](../apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosReaderControlSheets.swift)。

后续复核建议使用带目录和无目录的文本、双页漫画与长条漫、有文字层的 PDF 与纯扫描 PDF。在同一内容、模式和可用设备能力下，对照 Android、iOS、桌面 Web、手机浏览器及 PWA 的入口顺序、操作结果、关闭重开后的偏好和跨端续读位置。记录入口差异时同时标记内容条件，避免把扫描页无文字、逐格模式和普通模式混在一起。
