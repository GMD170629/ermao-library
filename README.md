# 二毛图书（Ermao Books）

[English](README.en.md) | 简体中文

**把 NAS 里的藏书变成一家人都能用的图书馆。**

二毛图书运行在你的 NAS 或家庭服务器上。选好存放电子书、漫画、PDF 和有声书的文件夹，扫描后就能按书名、作者或标签找书。电脑和手机都能直接用浏览器打开书库。

家人读同一本小说，你读到第三章，孩子读到第十章。分别登录自己的账号，下次打开就能各自接着读。你可以按账号分享不同的书库，每个人都有自己的书架。

[观看使用视频](https://www.bilibili.com/video/BV1DaU8zkEBv/) · [访问官网](https://embook.xyz/)

## 从整理藏书到每天阅读

- **整理藏书**　补全封面和图书信息，批量整理作者、系列和标签。让智能书架按规则收书，用「书库体检」查找重复图书、丢失的文件和系列缺卷。
- **读电子书**　调整字体、纸张背景和翻页方式。可以在全书或当前章节搜索，选中一段话划线、写笔记或制作书摘图片。
- **看漫画**　长按页面，按阅读顺序逐格放大，也可以随时切回整页。读完一卷，再翻一页就能接着看下一卷。
- **查阅 PDF**　裁去白边、连续滚动，搜索关键词并标注原文。遇到扫描页，还能识别图片中的文字。
- **听书**　电子书可以从当前页开始朗读。有声书支持多分轨连播、倍速和睡眠定时。登录同一账号，阅读和收听进度就能在设备间同步。
- **用其他阅读器**　配置邮件后，可以把 EPUB 和 PDF 发送到 Kindle。启用 OPDS 后，兼容的阅读器可以浏览和下载藏书，第三方阅读进度不会同步。

常见格式：电子书 EPUB、MOBI、AZW3、TXT 等，PDF，漫画 CBZ、CBR、CB7 和 ZIP、RAR、7z 图片包，有声书 M4B、MP3、FLAC 等。导入支持不等于每台设备都能播放；音频不转码，播放取决于设备解码能力，不支持带 DRM 的文件。

[下载 fnOS 安装包、Android APK 和 iOS IPA](https://github.com/GMD170629/ermao-library/releases) · [fnOS 说明](deploy/fnos/README.md)。iOS 提供未签名的 IPA，安装前需要自行签名。

长按漫画页可逐格阅读，也可以框选文字，识别后复制或翻译。Android 使用 [Google 翻译](https://cloud.google.com/translate)在设备上翻译，首次使用可能需要下载语言包。浏览器和 iOS 优先使用设备提供的翻译功能。选择在浏览器中打开 Google 翻译时，才会将选中的文字发送给 Google。

### Android 更新与可选组件

首次安装支持分包的正式版时，从发布页下载文件名以 `-android.apk` 结尾的主包。登录已升级的图书服务器后，在「我的 → 关于」检查更新。阅读漫画或扫描版 PDF 时，首次使用文字识别或本地翻译会提示安装相应组件，也可以在「我的 → 功能组件」中安装或移除。系统可能要求允许安装应用，请在确认前保存阅读进度。

客户端更新和组件下载均经过图书服务器，沿用「网络与代理」中的版本更新规则。应用升级时会一并更新已安装的组件。翻译所需的语言模型由手机上的 Google ML Kit 另行向 Google 获取，不经过图书服务器。

## Docker 安装

支持 amd64 / arm64。在准备部署的目录中创建 `library` 和 `data/storage` 文件夹，将以下内容保存为 `compose.yaml`：

```yaml
services:
  web:
    image: gamersgu/shuku-starship-web:prod
    restart: unless-stopped
    user: "${PUID:-1000}:${PGID:-1000}"
    environment:
      STORAGE_ROOT: /app/storage
      PORT: 3000
      HOSTNAME: 0.0.0.0
    ports:
      - "3000:3000"
    volumes:
      - ./data/storage:/app/storage
      - ./library:/libraries/books
```

运行 `docker compose up -d`，打开 `http://服务器地址:3000`。

1. 按页面向导创建账户，添加 `/libraries/books` 为书库，选择对应组织方式。
2. 将读物放入 `library`，按[目录规则](docs/library-root-layout.md)组织，完成扫描后进入书库。
3. 选一本书开始阅读，或播放一本有声书。

已有藏书可将 `./library` 换成实际目录。容器用户默认 UID/GID 为 `1000:1000`，可通过 `.env` 的 `PUID`/`PGID` 调整；需能读写 `data/storage`、读取书库，上传时还需书库写权限。保留数据目录挂载。更多配置见[部署说明](docs/library-root-layout.md#部署挂载)。

## 文档与交流

[官网](https://embook.xyz/) · [使用 Wiki](https://github.com/GMD170629/ermao-library/wiki) · [项目文档](docs/README.md) · [问题反馈](https://github.com/GMD170629/ermao-library/issues) · QQ 群：`154560969` · [MIT 许可证](LICENSE)
