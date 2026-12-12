<div align="center">
  <img src="shared/branding/Mojian_macOS_256.png" alt="墨笺 Mojian 当前钢笔尖应用图标" width="120" />

# 墨笺 · Mojian

**原生、离线优先、支持可编辑手写内容的跨平台笔记应用**

[Windows](mojian/README.md) · [Android](android/README.md) · [macOS](macos/README.md) · [iOS / iPadOS 历史文档](ios/README.md) · [独立同步服务](sync-server/README.md) · [Releases](https://github.com/AlexbeatsZ/Mojian/releases)
</div>

## 项目介绍

墨笺（Mojian）围绕手写、课堂笔记、分层资料组织和原生笔输入构建。界面采用 **可嵌套文件夹 → 页面** 的层次结构，各层文件夹均可直接包含页面。笔迹、形状、文本、图片与附件按平台支持保存为可继续编辑的内容。

项目以本地文件为主，不需要在线账户即可使用；各客户端共享可交换的文档格式，但输入、窗口和系统交互使用对应平台的原生技术。墨笺是**独立应用**，不是 Notein、OneNote 的官方客户端；与现有笔记格式的互操作、迁移工具均有明确的来源和安全边界。

## 特色功能

- **手写和画布**：压感/倾角笔迹、钢笔与荧光笔、整笔擦除、套索/矩形选择、几何形状、撤销/重做、平移与缩放。手指、鼠标、触控笔按平台和工具分别处理。
- **可编辑的混合页面**：文字框、图片、表格、附件、PDF 页面批注、对象移动与尺寸调整；原始对象与资源尽可能保持可编辑和可导出。
- **层级管理**：多层文件夹与页面列表；各端均有条目菜单。macOS 的独立页面栏可以只显示本层或包含下级。
- **阅读与导出**：页面背景、尺寸和横线设置，深浅色阅读；`.mjn` 笔记交换包及按平台支持的 PDF、图片、打印功能。
- **本地优先与可恢复保存**：普通文件夹格式，原子写入及损坏保护；同步、导入和删除均保留相应的恢复路径。
- **可选原生 HTTPS 文件同步**：Windows、Android 和 macOS 支持在各自的**独立副本**上明确启用双向同步，保留离线变更、操作回执和冲突待处理记录。

不同端的功能尚未完全一致，以下状态不可相互推断。

## 平台与当前状态

| 平台 | 实现技术 | 已具备的主要能力与边界 |
| --- | --- | --- |
| **Windows** | C# / .NET / WPF / Windows Ink | **0.9.7**，混合对象编辑、原生笔输入、文件夹管理、导出、打印和原生同步 |
| **Android** | Kotlin / Android 原生视图 | **0.9.9**（60），平板与触笔交互、48 dp 工具栏触控目标、文件树、画布、导出和原生同步 |
| **macOS** | Swift / AppKit + 共享 MojianCore | **0.3.3**（9），可编辑 v3 本地库、文件夹管理、导入、导出、打印和手动启用的双向同步 |
| **iOS / iPadOS** | Swift / UIKit | 历史实现，已停止维护、测试和发布 |

表中版本对应当前源码。各平台的发布资产见 [GitHub Releases](https://github.com/AlexbeatsZ/Mojian/releases)。

## 数据文件与同步原则

Windows、Android 和 macOS 使用同一套 v3 目录结构。

```text
<笔记库>/
  .mojian/assets/<page-id>/<文件>
  <文件夹>/
    .mojian-folder.json
    <页面标题>.mojian
    <子文件夹>/…
```

文件夹和页面以稳定 ID 跟踪，文件名用于显示标题。启用同步前，每台设备需选择自己的专用
本地副本，避开 Syncthing 管理的文件夹。macOS 先核对本机与服务器的基线，再为当前 Mac
建立独立设备身份。macOS 0.3.3 将既有只读连接标为待启用，确认双向同步前仅浏览本地副本，
暂停从服务器接收更新。连接信息、检查点和冲突备份由各设备保留。详见 [v3 数据布局](docs/design/folder-library.md)、
[同步设计](docs/design/native-sync.md) 和 [macOS 启用流程](docs/design/macos-sync.md)。

## 下载与安装

请先检查 [GitHub Releases](https://github.com/AlexbeatsZ/Mojian/releases) **实际提供**的平台资产；不同平台发布节奏不同。

- **Windows**：使用发布的 `Mojian.exe`（自包含单文件版本时不需要另装 .NET Runtime）。用 `powershell -NoProfile -File tools/install-windows.ps1 -SourceExecutable <Mojian.exe路径>` 安装到 `%LOCALAPPDATA%\Programs\Mojian`，开始菜单“程序”中可搜索“墨笺 Mojian”；不创建桌面入口。首次使用按应用向导选择工作区。
- **Android**：安装匹配现有应用身份和签名的 Release APK。进入应用后通过 Android 系统文件选择器指定本地文件夹。
- **macOS**：Apple Silicon 版 ZIP 解压得到 `Mojian.app`，使用固定的本地开发证书和标识符签名。

## 开发与构建

### Windows

需要 .NET SDK、Windows 桌面开发环境；在仓库根目录运行：

```powershell
dotnet build mojian/Notein-win.slnx
dotnet test mojian/Notein-win.slnx
dotnet run --project mojian/src/Notein-win/Notein-win.csproj
dotnet publish mojian/src/Notein-win/Notein-win.csproj -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -o mojian/artifacts/release
```

### Android

需要 **JDK 17、Android SDK 36**；使用仓库 Gradle Wrapper：

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Windows 将 `./gradlew` 换为 `.\gradlew.bat`。输出位于 `android/app/build/outputs/apk/debug/`。正式包的签名与安装流程见 [Android 说明](android/README.md)。

### macOS

构建需要 Apple Silicon、macOS 13+、完整 Xcode 和 Swift 工具链。

```bash
bash macos/tools/build.sh test
bash macos/tools/build.sh build
open macos/artifacts/current/Mojian.app
```

生成的 arm64 `.app` 与 ZIP 位于 `macos/artifacts/current/`。签名和隔离验收入口见 [macOS 说明](macos/README.md)。

## 独立 HTTPS 同步服务（可选）

`sync-server/` 是无 UI 的 **Node.js 22+** 服务，可独立运行，不需要 `npm install`：

```bash
cd sync-server
MOJIAN_SYNC_DATA=/absolute/private/mojian-sync-data \
MOJIAN_SYNC_TOKEN=REPLACE_WITH_RANDOM_SECRET_AT_LEAST_32_BYTES_LONG \
node server.mjs
```

示例中的密钥必须换成私密的随机值，不能提交到 Git 或放进公开命令记录。默认只绑定 `127.0.0.1:18742`，公网访问应由**单独配置**的 HTTPS 反向代理暴露 `/mojian-sync/v1/` 并保留认证头。不要把原始笔记、服务器数据或现有服务任务当作可随意替换的构建产物。详细部署、备份和恢复见 [sync-server/README.md](sync-server/README.md)。

## 项目结构

| 路径 | 说明 |
| --- | --- |
| `mojian/` | Windows WPF 客户端与测试 |
| `android/` | Android 应用及 Gradle 构建 |
| `ios/` | 历史 UIKit 客户端 |
| `macos/` | 原生 macOS AppKit 客户端 |
| `shared/swift/` | 可移植的 Swift `MojianCore` |
| `shared/branding/` | 当前各平台钢笔尖图标的原始素材 |
| `sync-server/` | 原生 HTTPS 同步服务及协议 |
| `tools/data-migration/` | 历史数据迁移工具与测试 |
| `docs/design/` | 手写、存储、跨平台及同步的设计依据 |

**品牌图标**：本页使用仓库中现行 macOS 钢笔尖图标（Pixel 2026 渐变风格）；Windows 使用[同系列透明图标](shared/branding/Mojian_Windows_256.png)。构建时应使用平台资源，避免继续引用早期测试版图形。

## 许可与来源

各组件的许可及第三方材料以 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)、源码中的许可文件和对应依赖许可为准；与 Notein、OneNote 官方无关联。
