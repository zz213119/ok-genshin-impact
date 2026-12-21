# OK-GI Android

把 [ok-genshin-impact](https://github.com/ok-oldking/ok-genshin-impact)（Windows 端 Python + Win32API 自动化）移植到 Android，
用 **Shizuku / root** 做屏幕采集与触摸注入，识别算法从桌面版迁移：多尺度模板匹配 + YOLOv8(ONNX)。

## 与桌面版的对应关系

| 桌面版 | Android 版 |
| --- | --- |
| `ok/capture/windows/*`（D3D11 / WGC / BitBlt 抓窗口） | `shizuku/ShellService.captureFrame`（`screencap -p`，shell/root uid）或 `capture/ProjectionCapture`（MediaProjection） |
| `ok/alas/platform_windows.py`（PostMessage / SendInput 注入按键） | `shizuku/ShellService.injectTouch`（`InputManager.injectInputEvent`，原生 MotionEvent） |
| `src/YoloDetect.pyd`（Cython 封装 onnxruntime） | `vision/YoloDetector.kt`（onnxruntime-android，1x3x640x640 → 1x5x8400） |
| `assets/result.json` COCO 标注 + 模板图 | `assets/templates/*.png` + `index.json`（构建期由标注裁切生成） |
| `ok/task/task.py` 任务基类 | `task/BaseTask.kt` |
| `src/tasks/AutoPickTask.pyd` | `task/AutoPickTask.kt` |
| `src/tasks/AutoCombatTask.pyd` | `task/AutoCombatTask.kt` |
| `src/tasks/AutoDialogTask.pyd` | `task/AutoDialogTask.kt` |
| `src/tasks/DailyTask.pyd` | `task/DailyTask.kt` |
| `src/tasks/CraftResinTask.pyd` | `task/DungeonTask.kt` |
| Qt GUI（pyside6） | Android 原生 `ui/MainActivity` |

## 权限模型

三种后端任选其一，界面里点「授权后端」自动探测：

1. **Shizuku 用户服务**（推荐）——`ShellService` 跑在 `:shizuku` 进程，由 Shizuku 以 uid 2000（或 root 时 uid 0）拉起。
   - 优点：常驻，`injectInputEvent` 精度高，`screencap` 免授权弹窗。
2. **root su**——检测到 `su` 后所有 shell 操作走 `su -c`，点击降级为 `input tap/swipe`。
3. **MediaProjection**——完全免 root / 免 Shizuku 的抓屏路径，但注入仍需 1 或 2，且每次启动需授权弹窗。

## 构建

只走 GitHub Actions，无本地 SDK 依赖：

```bash
git push origin master        # 触发 .github/workflows/build.yml
gh run watch                  # 或在 Actions 页面看
gh run download               # 下载 artifact：OKGI-release-apk / OKGI-debug-apk
```

手动触发并选 debug 产物：

```bash
gh workflow run build.yml -f build_type=debug
```

签名用仓库 Secrets `SIGNING_KEYSTORE_BASE64` / `SIGNING_PASSWORD`（PKCS12，别名 `okgi`）。换密钥时同步改 workflow 里的 `CERT_SHA256`。

## 运行

1. 安装 APK，首次打开授予通知权限。
2. 启动 Shizuku（或 root 授权），回到 OK-GI 点「授权后端」，状态栏显示 `后端：SHIZUKU_SHELL`。
3. 打开原神，回到 OK-GI，点「自检」确认抓帧、模板、YOLO 三条链路都通。
4. 点「启动每日领取」，或单点「拾取 / 剧情 / 战斗 / 每日 / 秘境」。

「自检」会切到游戏，6 秒后截图并列出 OCR 文字和坐标，用于校准。

## 关键参数

| 参数 | 默认 | 含义 |
| --- | --- | --- |
| 模板阈值 | 0.80 | 多尺度 TM_CCOEFF_NORMED 命中下限 |
| 点击间隔 | 120 ms | 每次注入后等待 |
| 主循环间隔 | 400 ms | 识别轮询周期 |
| 战斗序列 | `1EQ2EQ3EQ4EQ` | 数字=切人，E=战技，L=长按战技，Q=爆发，A=普攻 |
| 秘境轮数 | 4 | 循环次数上限 20 |

技能按钮坐标以屏幕比例定义（1080×2400 基准），换机型不需要改代码，改 `GiConfig` 里的比例即可。

## 目录

```
app/src/main/
├── aidl/com/okgi/gi/touch/     ITouchService + Point/ScreenSize/TouchPacket
├── assets/
│   ├── templates/              69 个模板 PNG + index.json
│   └── yolo/big_tree.onnx      12 MB 单类 YOLOv8
├── java/com/okgi/gi/
│   ├── App.kt                  hiddenapi bypass + OpenCV 初始化
│   ├── capture/ProjectionCapture.kt
│   ├── core/                   Frame/LogBus/GiConfig/DeviceController/AutomationService
│   ├── input/InputDispatcher.kt
│   ├── shizuku/                ShizukuBridge + ShellService
│   ├── task/                   BaseTask + 5 个任务 + TaskRunner
│   ├── ui/                     MainActivity + SettingsActivity
│   └── vision/                 TemplateLibrary + YoloDetector
└── res/                        布局 / 主题 / 图标
```

## 已知差异（相对桌面版）

- 游戏必须在前台，`screencap` 抓的是整个屏幕。
- 按钮靠 OCR 找字点击；无文字图标（派蒙、战斗按钮）用屏幕比例坐标，**尚未按真机校准**。
- 一条龙只含每日领取（纪行、委托页）。邮件、派遣未实现。
- 秘境是半自动：走到启动点和古树要手动。
- 没有多指触控和摇杆移动。
- MediaProjection 路径在 Android 14+ 不可用，按钮已隐藏。
- `AutoLoginTask` 未移植。
