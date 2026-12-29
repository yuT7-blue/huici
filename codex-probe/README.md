# 回此 · Codex 桌面接入验证

[可选 Hook 配置示例](hooks.example.json) 注册了 `UserPromptSubmit`、`Stop`、`Interrupt` 和 `PermissionRequest`。Codex 在这些时刻调用本地 Node.js 记录器。记录按会话和轮次的组合区分，只保存哈希标记、事件类型、观察时间和是否收到任务文字。任务正文、回复正文和工具参数不会落盘，也没有网络调用。

## 在桌面端试一次

1. 若要试 Hook，将 `codex-probe/hooks.example.json` 复制到项目根目录的 `.codex/hooks.json`。已有配置时合并四个事件的处理项。从项目根目录打开 Codex，并确保 Node.js 24 在 PATH 上。打开「Review hooks / 审核 Hooks」或「设置 → Hooks」，检查并信任这组项目 Hooks。Windows 小窗可以直接读取指定会话文件。
2. 发一条可以很快答完的无敏感信息请求。再发一条需要等待的请求，处理中按停止。
3. 从项目根目录运行 `node codex-probe/record.mjs status`。预期两轮都有 `UserPromptSubmit`，前一轮有 `Stop`，后一轮有 `Interrupt`。若某个事件缺少轮次标识，会单独计入 `missingIds`。

需要进一步验收时，在本项目的两个会话分别发起任务。让一个先结束，检查看另一个是否仍只有提交事件。设置里可以随时停用这组 Hooks。

`Stop` 记录 Codex 停止响应的信号。失败原因、回答何时首次可读、审批是否真的显示在桌面端，仍需通过其它信号或现场观察确认。从子目录启动 Codex 时，可把示例中的脚本路径改为本机绝对路径。

## 直接核对一个桌面会话

`node codex-probe/desktop-turn.mjs <会话记录文件>` 从指定的 Codex Desktop JSONL 文件读取最近一轮状态。只输出轮次数、状态和时间，不写文件、展示对话或上传数据。在 Codex 的 shell 中，可以用 `CODEX_THREAD_ID` 找到本次会话的文件：

```powershell
$session = Get-ChildItem "$env:USERPROFILE/.codex/sessions" -File -Recurse -Filter "*$env:CODEX_THREAD_ID.jsonl" |
  Select-Object -First 1
node codex-probe/desktop-turn.mjs $session.FullName
```

会话文件格式可能随 Codex 版本升级而变。进程异常退出也可能只留下开始记录，因此此读取工具用于验证和诊断，手机提醒需要另外核对状态新鲜度。

## Windows 小窗（托盘常驻 + 高分屏支持）

推荐运行一次安装脚本，生成高清图标、开始菜单快捷方式（按 `Win` 键搜「回此」直达）和开机静默托盘自启：

```powershell
powershell -ExecutionPolicy Bypass -File codex-probe/install-windows.ps1 -LaunchNow
```

卸载快捷方式可运行 `powershell -ExecutionPolicy Bypass -File codex-probe/uninstall-windows.ps1`。也可以直接运行：

```powershell
pythonw .\codex-probe\companion.py [--background] [--delay 3]
```

从 Codex 会话启动时，程序通过 `CODEX_THREAD_ID` 锁定当前会话；从开始菜单或普通环境启动时，默认自动跟随最新活跃的 Codex Desktop 会话（可随时通过窗口或托盘菜单手动切换/锁定指定 `.jsonl` 会话）。平时可缩在右下角系统托盘，等待超过 3 秒不抢焦点浮出，结果可读或结束后自动隐身回托盘；并已启用 Windows Per-Monitor HiDPI v2 高分屏渲染。

小窗默认置顶，切回 Codex 输入或看结果时仍然可见。小窗跟随指定会话，在会话文件变动时刷新。等待期间显示本轮请求的前 100 个字符。能识别出测试数量、操作步骤等要求时，就列出可选的核对项。针对回此安卓测试，还会提醒检查关闭解锁提醒后的页面恢复、断网和旧提醒。可以点选一项留到结果出来，或直接点「仅在电脑收起」。任务结束时只留下你主动选的那一项，停止任务或开始新一轮时清除上轮选择。要点由本地规则提取。依赖 Node.js 24 和带 Tk 的 Windows Python。

「手机预览」显示联动时可读取的标题和所选核对项。未选择时只分享标题，「仅在电脑收起」不会撤销选择。「本轮不再分享」立即停止提供此轮内容，手机下次检查时关闭提示。下一轮恢复正常。手机号、报价等疑似隐私内容及部分无明确对象的短请求会自动跳过。规则无法识别所有隐私信息，敏感任务开始前请先暂停联动。

用当前桌面会话验证了实际运行状态及「继续啊」请求片段。另用 Windows 小窗和构造的会话文件走通了请求出现、手动收起、新一轮恢复提示、取消后清除内容。真实桌面任务的取消仍待验证。

## 安卓联动

打开「安卓联动…」，确认电脑的局域网 IPv4 地址，点「复制配对码」。复制时会启动联动，小窗会显示正在监听的地址和端口。配对码五分钟内使用一次。手机和电脑需在同一局域网，能相互访问。若 Windows 防火墙询问 Python 的网络访问范围，选择专用网络。暂停会关闭联动服务，重新启动时已配对手机可以继续连接。电脑 IP 变化后重新配对。

首次启动联动需要 OpenSSL，可以使用 Git for Windows 自带的版本。电脑在用户的本地应用数据目录保存证书、密钥和手机凭据的哈希。任务只暂存在内存。联动只读选定会话，跳过自动注入的项目指令和环境信息，向手机提供短任务名、可选核对项和轮次状态。

小窗仅在任务仍在处理，且最近 25 秒内有本轮开始或同轮的推理、进度消息、命令执行、文件变更、图片查看等完成事件时提供提示。文件修改时间、用量统计和其他轮次的事件不会延长有效期。长时间没有这些信号的任务会跳过提醒。结果可读、任务结束或已观察到审批时即停止分享。

回归检查：

```powershell
node --test codex-probe/record.test.mjs
python -m unittest discover -s codex-probe -p 'test_*.py'
```

## 已验证

- `node --test codex-probe/record.test.mjs` 覆盖同目录并行轮次、取消、事件重复或乱序、标识缺失及正文未落盘。
- 本机 Codex 的 `hooks/list` 找到项目的四条监听，配置校验没有警告或错误，初始状态为待信任。
- 回放当前桌面会话的实际记录，按轮次匹配了 10 次完成事件，当时正在执行的一轮被单独记录。这个结果来自桌面会话日志，四个 Hook 的现场触发仍需要桌面端审核后核对。
- 2026 年 11 月 22 日复测时，Codex 已信任配置。用临时本地 App Server 会话确认提交和结束两类 Hook 进入执行，但原启动命令退出码为 1。原命令在 PowerShell 下可复现语法错误，已修正命令。变更后的命令需按 Codex 的审核流程重新信任。
- 同日直接读取当前桌面会话，看到本轮已开始且仍在执行，并识别出之前 11 轮已结束。会话文件读取器的取消与迟到事件识别通过构造记录测试，桌面会话文件中的真实取消仍待核实。
- 重新信任后，本机 Codex App Server 的真实只读任务成功记录提交和结束。另两轮在同一项目中实际并行，提交后的观察时间有约 1 秒重叠，轮次标记不同。正常完成的那轮只记录自己的 `Stop`，被主动停止的那轮只记录自己的 `Interrupt`，没有相互覆盖。
- 当前已经打开的桌面聊天仍未收到「复测」这轮对应的 Hook 事件。按实际轮次标记检查过事件目录。直接读取同一会话文件仍可识别本轮是运行中。当前桌面聊天的 Hook 触发和权限请求事件待核实。

参考 [Codex Hooks 文档](https://developers.openai.com/codex/hooks)。
