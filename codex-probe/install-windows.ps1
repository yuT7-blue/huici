<#
.SYNOPSIS
安装「回此」Windows 快捷方式（开始菜单搜索直达 + 可选开机静默托盘自启），告别 PowerShell 手动启动。
#>
param(
  [switch]$NoStartup,
  [switch]$Desktop,
  [switch]$LaunchNow
)

$ErrorActionPreference = "Stop"

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$companionPy = Join-Path $scriptDir "companion.py"
$iconGenPy = Join-Path $scriptDir "icon_gen.py"
$iconPath = Join-Path $scriptDir "huici.ico"

if (-not (Test-Path $companionPy)) {
  throw "找不到 $companionPy"
}

$pythonCmd = Get-Command python -ErrorAction SilentlyContinue
if (-not $pythonCmd) {
  throw "未在 PATH 找到 python，请先确认已安装 Python 3。"
}

$pythonExe = $pythonCmd.Source
$pythonwExe = Join-Path (Split-Path -Parent $pythonExe) "pythonw.exe"
if (-not (Test-Path $pythonwExe)) {
  $pythonwCmd = Get-Command pythonw -ErrorAction SilentlyContinue
  if ($pythonwCmd) {
    $pythonwExe = $pythonwCmd.Source
  } else {
    throw "未找到 pythonw.exe，无法以无黑框模式启动。"
  }
}

& $pythonExe $iconGenPy
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $iconPath)) {
  throw "生成 huici.ico 图标失败。"
}

$shell = New-Object -ComObject WScript.Shell

function New-HuiciShortcut {
  param(
    [string]$LinkPath,
    [string]$Arguments
  )
  $shortcut = $shell.CreateShortcut($LinkPath)
  $shortcut.TargetPath = $pythonwExe
  $shortcut.Arguments = $Arguments
  $shortcut.WorkingDirectory = $scriptDir
  $shortcut.IconLocation = "$iconPath,0"
  $shortcut.Description = "回此 · Codex Desktop 伴随与安卓联动"
  $shortcut.Save()
}

$startMenuDir = Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs"
$startMenuLink = Join-Path $startMenuDir "回此.lnk"
New-HuiciShortcut -LinkPath $startMenuLink -Arguments "`"$companionPy`""
Write-Host "[已创建] 开始菜单快捷方式：$startMenuLink"

if (-not $NoStartup) {
  $startupDir = Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\Startup"
  $startupLink = Join-Path $startupDir "回此.lnk"
  New-HuiciShortcut -LinkPath $startupLink -Arguments "`"$companionPy`" --background"
  Write-Host "[已创建] 开机静默托盘自启：$startupLink"
}

if ($Desktop) {
  $desktopLink = Join-Path ([Environment]::GetFolderPath("Desktop")) "回此.lnk"
  New-HuiciShortcut -LinkPath $desktopLink -Arguments "`"$companionPy`""
  Write-Host "[已创建] 桌面快捷方式：$desktopLink"
}

Write-Host ""
Write-Host "安装完成！现在可以按 Win 键搜索「回此」直接启动，右键右下角托盘图标可配对安卓手机或切换会话。"

if ($LaunchNow) {
  Start-Process -FilePath $pythonwExe -ArgumentList "`"$companionPy`"" -WorkingDirectory $scriptDir
  Write-Host "[已启动] 回此已运行，请留意屏幕角落或右下角系统托盘图标。"
}
