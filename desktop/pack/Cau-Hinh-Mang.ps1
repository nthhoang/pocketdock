$ErrorActionPreference = 'Stop'
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = New-Object Security.Principal.WindowsPrincipal($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Start-Process powershell.exe -Verb RunAs -Wait -ArgumentList ('-NoProfile -ExecutionPolicy Bypass -File "{0}"' -f $PSCommandPath)
    exit
}
try {
    $app = Join-Path $PSScriptRoot 'PocketDock.exe'
    if (-not (Test-Path $app)) { throw 'Khong thay PocketDock.exe. Giai nen day du goi Windows truoc.' }
    Get-NetFirewallRule -Name 'PocketDock-LAN-Callback','PocketDock-LAN-WebRTC' -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    New-NetFirewallRule -Name 'PocketDock-LAN-Callback' -DisplayName 'PocketDock LAN callback' -Direction Inbound -Action Allow -Program $app -Protocol TCP -LocalPort 1101 -RemoteAddress LocalSubnet -Profile Any | Out-Null
    New-NetFirewallRule -Name 'PocketDock-LAN-WebRTC' -DisplayName 'PocketDock LAN WebRTC' -Direction Inbound -Action Allow -Program $app -Protocol UDP -RemoteAddress LocalSubnet -Profile Any | Out-Null
    Add-Type -AssemblyName PresentationFramework
    [System.Windows.MessageBox]::Show('Da cho phep PocketDock ket noi trong mang LAN. Quay lai ung dung va bam Ket noi.', 'PocketDock') | Out-Null
} catch {
    Add-Type -AssemblyName PresentationFramework
    [System.Windows.MessageBox]::Show($_.Exception.Message, 'PocketDock - Loi cau hinh mang') | Out-Null
    exit 1
}
