# 抖音链接导出（Android App）

输入抖音作者主页链接（或带文字的分享口令），在内置浏览器中打开主页后自动滚动抓取所有作品的分享链接，并导出为两个**纯净 `.txt` 文件**（一行一个链接，没有任何多余文字）：

- `视频作品_YYYYMMDD_HHmmss.txt`
- `图文作品_YYYYMMDD_HHmmss.txt`

## 主要功能

- 支持粘贴完整抖音分享口令（自动提取其中的 `v.douyin.com` 短链或 `douyin.com/user/...` 链接）
- 支持从抖音直接「分享」文本到本 App
- 内置可见 `WebView`：如遇登录提示或滑块验证，直接手动完成即可（不做任何绕过）
- 一键 **开始抓取 / 停止抓取**：自动向下滚动页面，同时监听页面自身加载的作品数据与链接
- 自动按 **视频作品** 与 **图文作品** 分类并去重
- 导出的 `.txt` 保存在手机 **`Download/DouyinLinks/`** 目录（Android 10+ 无需存储权限）
- 支持预览、一键复制当前分类链接、直接分享 `.txt` 文件

## 方式一：通过 GitHub Actions 云端自动打包 APK（推荐）

由于本机未安装 Android Studio / JDK / Android SDK，项目已附带 `.github/workflows/build-apk.yml`：

1. 在 GitHub 新建一个空仓库（Public 或 Private 都可以）。
2. 将本目录所有文件推送到仓库的 `main` 分支：
   ```bash
   git init
   git add .
   git commit -m "init DouyinLinkExporter"
   git branch -M main
   git remote add origin https://github.com/<你的用户名>/<仓库名>.git
   git push -u origin main
   ```
3. 打开 GitHub 仓库 → **Actions** → 等待 **Build Android APK** 运行完成（约 2–3 分钟）。
4. 点进该次构建 → 在页面底部 **Artifacts** 下载 `DouyinLinkExporter-debug-apk` → 解压得到 `app-debug.apk` → 传到安卓手机安装即可。

## 方式二：本地使用 Android Studio 编译

1. 用 Android Studio 打开 `DouyinLinkExporter` 目录。
2. 等待 Gradle Sync 完成。
3. 连接安卓手机后点击 **Run**，或菜单 **Build → Build Bundle(s) / APK(s) → Build APK(s)** 生成安装包。

## 使用步骤

1. 打开 App，粘贴抖音作者主页链接或分享口令，点 **打开主页**。
2. 若页面弹出登录或验证，先在页面内手动完成；确保能看到作者的作品列表。
3. 点底部 **开始抓取**，App 会自动向下滚动并实时统计「视频 / 图文」数量。
4. 若某作者作品较多或想提前结束，可随时点 **停止抓取**。
5. 点 **导出 TXT**，即可在 `Download/DouyinLinks/` 得到两个纯净 `.txt` 文件；也可点 **查看链接** 直接复制或分享。
6. 若页面显示异常，可点击右上角菜单 **切换桌面/手机版** 后重试。
