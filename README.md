# 回此

等 Codex 处理任务时，同一轮首次解锁安卓手机会看到当前任务和一条可选的思考内容。关掉提示后，手机照常回到桌面或原先的应用。

| 内容 | 当前进度 |
| --- | --- |
| [Windows 托盘伴随端](codex-probe/README.md) | 原生系统托盘常驻、高分屏清晰渲染、一键安装到开始菜单/开机自启、自动跟随或锁定 Codex 桌面会话，支持 HTTPS 证书固定加密同步到安卓。 |
| [安卓](android/README.md) | 安装、配对、开启解锁提醒和真机验收步骤。 |
| [网页工作台](huici-demo/README.md) | 可体验等待、暂存念头和手机选择流程。已有同账号双浏览器同步与跨账号隔离验证。 |
| [浏览器扩展小样与开源复用记录](复用验证/README.md) | Chrome / Edge 小样展示 ChatGPT 网页等待提示。 |
| [飞书产品需求 v0.4](https://scn4v6aoii87.feishu.cn/docx/MUxbdCcCeoad1nxOiqecnA3In5e) | Windows 与安卓解锁提醒的需求和验收标准。 |

在仓库根目录运行一次安装脚本，即可通过 `Win` 键搜索「回此」直接启动，并开启开机静默托盘自启：

```powershell
powershell -ExecutionPolicy Bypass -File codex-probe/install-windows.ps1 -LaunchNow
```

启动后右键右下角系统托盘图标或点击窗口「安卓联动… → 复制配对码」启动加密联动。在同一 Wi‑Fi 下，用安卓回此粘贴配对码，授权显示在其他应用上层，再开启提醒。
