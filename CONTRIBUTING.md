# 参与开发

1. 从最新 `dev-cmh` 建立自己的分支，例如 `git switch -c feature/calibration origin/dev-cmh`。修复问题使用 `fix/` 前缀。
2. 一次只处理一个问题。运行 `./gradlew assembleDebug lintDebug testDebugUnitTest`，Windows 使用 `.\gradlew.bat`。录屏回归方式见 [README](README.md)。
3. 推送自己的分支，发起以 `dev-cmh` 为目标的 Pull Request，说明改动和验证情况。非协作者可通过 Fork 提交。由维护者检查后合并，稳定版本再从 `dev-cmh` 合入 `master`。

涉及识别算法时，请说明误报、漏报和触发时间的变化。涉及悬浮窗时，请记录 Android 版本、分辨率、显示模式和触摸穿透测试结果，区分模拟测试和真机测试。

请勿提交个人录屏、账号信息、密钥、本机 SDK 或构建产物。截图需遮挡私人信息。保持本地处理，不引入游戏内存访问、模拟操作或画面上传。
