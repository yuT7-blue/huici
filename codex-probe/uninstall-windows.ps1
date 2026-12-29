<#
.SYNOPSIS
卸载「回此」在开始菜单、开机自启与桌面创建的快捷方式。
#>
$ErrorActionPreference = "Stop"

$targets = @(
  (Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\回此.lnk"),
  (Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\Startup\回此.lnk"),
  (Join-Path ([Environment]::GetFolderPath("Desktop")) "回此.lnk")
)

$removed = 0
foreach ($path in $targets) {
  if (Test-Path $path) {
    Remove-Item -Force $path
    Write-Host "[已移除] $path"
    $removed += 1
  }
}

if ($removed -eq 0) {
  Write-Host "未发现需要清理的快捷方式。"
} else {
  Write-Host "已清理 $removed 项快捷方式。"
}
