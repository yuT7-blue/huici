# 回此 · 安卓解锁提醒

支持 Android 8.0 及以上。手机和运行 Windows 小窗的电脑连接同一 Wi‑Fi。电脑上的配对码包含连接地址和证书指纹，使用一次后失效。

1. 安装调试版 APK，打开「回此」。
2. 在 Windows 小窗打开「安卓联动…」，点「复制配对码」。同一 Wi-Fi 不会自动同步剪贴板。请把配对码私下传到自己的手机并复制，在回此点「粘贴」和「连接 Windows」。点「检查电脑连接」可区分已配对、电脑可达和当前没有可展示任务，检查不会消耗提醒机会。
3. 在系统设置允许回此显示在其他应用上层，回到回此点「开启解锁提醒」。此版本要求允许通知，以便从通知返回应用暂停提醒。拒绝通知不会自动启动服务，可通过「打开通知设置」重新允许。
4. 在选定的 Codex 会话发一个需要等待的真实请求，锁屏并解锁手机。手机显示任务简称和电脑选定的一条内容。点「继续使用手机」或用系统返回，接着使用原来的页面。可在回此中暂停或解绑。

应用以 Android 的解锁信号作为入口。手机断网、电脑状态过期、任务结束或系统暂时无法显示提示时，手机照常解锁。关闭提示后可以进入任意应用，回此只在新的解锁时检查。锁屏状态和常驻通知都隐藏任务文字。应用读取电脑提供的任务摘要和核对项，配对和状态传输使用固定了电脑证书的 HTTPS。

## 构建

环境需要 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。项目自带固定版本的 Gradle Wrapper。从仓库根目录运行：

```powershell
.\android\gradlew.bat -p android :app:assembleDebug
```

安装包路径为 `android/app/build/outputs/apk/debug/app-debug.apk`。

## 本地规则回归

从项目根目录运行下列命令。覆盖同轮去重、首次离线、请求及响应延迟、界面排队时间和过期边界。该测试不会安装应用或操作手机。

```powershell
$out = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ("huici-test-" + [guid]::NewGuid()))
& "$env:JAVA_HOME/bin/javac.exe" -encoding UTF-8 -d $out.FullName android/app/src/main/java/com/huici/mobile/UnlockGate.java android/tests/UnlockGateTest.java
if ($LASTEXITCODE -eq 0) { & "$env:JAVA_HOME/bin/java.exe" -cp $out.FullName com.huici.mobile.UnlockGateTest }
```

## 历史模拟器记录（不代表 0.4.3 真机验收）

Android 15 模拟器通过 ADB 转发连接 Windows 小窗的 HTTPS 服务，并由 Windows 小窗读取构造的 Codex 会话。已验证配对、实际解锁后的提示、系统返回恢复时钟应用、继续按钮恢复桌面、同轮去重、任务结束自动关闭提示，以及断网和重连时跳过旧提示。APK 构建、签名校验和 Android Lint 均已通过。

## 0.4.3 真机验收清单

仅使用本人授权的实体安卓设备和真实 Codex 任务。保留设备锁屏、应用数据和原权限状态，不使用 ADB 转发、自动授权或模拟解锁。先记录机型、系统、应用版本、权限及网络环境。未实际执行的项保持未验收。

- 分别从手机桌面以及一个已经打开的应用锁屏。让 Codex 正在执行，再解锁。分别操作继续按钮和系统返回，检查是否恢复解锁原本应该显示的页面。
- 同一轮再次锁屏并解锁，以及解锁后切换应用，均没有第二次提示。开启一轮新任务后再次测试首次解锁。
- 验证 Codex 在解锁前结束、在提示显示时结束、手机断网及暂停或解除配对。原有手机操作应正常。
- 从未授权状态分别拒绝通知和悬浮窗权限，确认未启动。授权并开启后分别撤回权限，检查停止提醒，重新授权后能手动启动。测试暂停、重启服务和同轮重配，不补弹。解绑后旧凭据不可用。
- 用「帮我修一下」及虚构手机号、报价验证不弹。明确任务不选择要点时只显示标题，选择一条后与电脑一致。电脑点「本轮不再分享」后提示应撤下。
- 在横屏、小屏、大字号、相机原页面下试长标题。检查继续按钮无需滚动即可使用，且按返回没有多退一层。记录实际看到的画面，系统隐藏覆盖窗口时单独记录。
- 每次解锁后，在下一次锁屏前回到回此记录「上次解锁」的结果、请求耗时、获得焦点与关闭相对解锁的时间。仅保留最近一次数据，不记录任务文字。窗口获得焦点不代表用户一定看到了内容。

平台行为参考 [Android 设备唤醒后的用户在场信号](https://developer.android.com/reference/android/content/Intent#ACTION_USER_PRESENT)和 [Android 覆盖窗口](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY)。
