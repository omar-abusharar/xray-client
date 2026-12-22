<#
.SYNOPSIS
    Brings up a full-tunnel Xray VPN on this machine.

.DESCRIPTION
    Full tunnel, not a system proxy. A system proxy leaves Windows resolving DNS
    locally and lets proxy-unaware apps talk to the internet directly.

    THE LOOP PROBLEM
    Routing 0.0.0.0/0 into the tunnel also routes Xray's own connection to the
    VPN server into the tunnel it is creating - an immediate network deadlock.
    Xray's own README warns about exactly this. The fix here is a /32 host route
    pinning the VPN server to the physical gateway, installed before the tunnel
    comes up and removed after it goes down.

    Xray itself installs 0.0.0.0/1 and 128.0.0.0/1 via autoSystemRoutingTable.
    Those two halves cover the whole address space and beat the existing default
    route by longest-prefix match, without deleting it - so if this script dies
    badly, the original default route is still sitting there.

    THE DNS PIN
    Routes alone do not move DNS. The physical adapter keeps its own DNS server
    (the local router), which is on-link and therefore never enters the tunnel,
    and Windows will ask it whenever the tunnel adapter's resolver is slow. A
    Name Resolution Policy rule for "." sends every lookup made through the
    Windows DNS client to resolvers that route into the tunnel instead. It is
    added just before the tunnel starts and removed when it stops.

    Unlike the host route, the rule is stored in the registry and survives a
    reboot. If this window is closed instead of stopped with Ctrl+C, lookups
    stay pinned to those public resolvers (they still work without the tunnel)
    until the next run, which clears any leftover rule at start-up.

    Programs that bring their own resolver (nslookup, a browser with DNS over
    HTTPS switched on) do not use the Windows DNS client and are not affected.

.NOTES
    Needs Administrator: creating a wintun adapter and editing the route table
    both require it. Re-launches itself via UAC if needed.

    Paths are resolved in the body, NOT as parameter defaults. $PSScriptRoot is
    not reliably populated at parameter-binding time in an elevated relaunch,
    which previously produced "missing: \config.json".

    Stop with Ctrl+C, not by closing the window. The finally block removes the
    host route and the DNS pin; closing the window skips it.
#>

[CmdletBinding()]
param(
    [string]$ConfigPath = '',
    [string]$XrayPath   = '',
    [string]$VpnHost    = ''   # default: the "address" in the config
)

$ErrorActionPreference = 'Stop'

# Resolve where this script lives, trying every mechanism in turn.
$scriptDir = $PSScriptRoot
if (-not $scriptDir -and $PSCommandPath) { $scriptDir = Split-Path -Parent $PSCommandPath }
if (-not $scriptDir -and $MyInvocation.MyCommand.Path) {
    $scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
}
if (-not $scriptDir) { throw 'cannot tell which folder this script is in' }

if (-not $ConfigPath) { $ConfigPath = Join-Path $scriptDir 'config.json' }
if (-not $XrayPath)   { $XrayPath   = Join-Path $scriptDir 'xray\xray.exe' }

if (-not (Test-Path $ConfigPath)) {
    throw "missing: $ConfigPath (copy config.example.json to config.json and fill it in)"
}
if (-not $VpnHost) {
    $m = [regex]::Match([IO.File]::ReadAllText($ConfigPath), '"address"\s*:\s*"([^"]+)"')
    if (-not $m.Success) { throw "no server ""address"" in $ConfigPath" }
    $VpnHost = $m.Groups[1].Value
}

$isAdmin = ([Security.Principal.WindowsPrincipal] `
    [Security.Principal.WindowsIdentity]::GetCurrent()
).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)

if (-not $isAdmin) {
    Write-Host "not elevated -- relaunching via UAC (accept the prompt)"
    # Pass absolute paths explicitly so the elevated copy cannot mis-resolve them.
    $self = if ($PSCommandPath) { $PSCommandPath } else { Join-Path $scriptDir 'start-tunnel.ps1' }
    Start-Process -FilePath 'powershell.exe' -Verb RunAs -ArgumentList @(
        '-NoExit'
        '-ExecutionPolicy'; 'Bypass'
        '-File'; "`"$self`""
        '-ConfigPath'; "`"$ConfigPath`""
        '-XrayPath'; "`"$XrayPath`""
        '-VpnHost'; $VpnHost
    )
    return
}

Write-Host "  script dir : $scriptDir"
foreach ($p in @($ConfigPath, $XrayPath)) {
    if (-not (Test-Path $p)) { throw "missing: $p" }
}
if (-not (Test-Path (Join-Path (Split-Path $XrayPath) 'wintun.dll'))) {
    throw "wintun.dll must sit next to xray.exe"
}

# IPv4 resolvers only: the VPN server has no IPv6 route out, so an IPv6
# resolver reached through the tunnel just times out.
$dnsPinServers = @('8.8.8.8', '8.8.4.4')
$dnsPinTag     = 'xray-tunnel-dns-pin'

function Get-DnsPin {
    Get-DnsClientNrptRule -ErrorAction SilentlyContinue |
        Where-Object { $_.Comment -eq $dnsPinTag }
}

function Remove-DnsPin {
    # Finds the rule by its tag rather than by a remembered id, so it also
    # clears one left behind by a run that never reached its finally block.
    # Returns how many rules are really gone, not how many it tried to remove.
    $before = @(Get-DnsPin)
    foreach ($rule in $before) {
        Remove-DnsClientNrptRule -Name $rule.Name -Force -ErrorAction SilentlyContinue | Out-Null
    }
    if ($before.Count -gt 0) { Clear-DnsClientCache -ErrorAction SilentlyContinue }
    return $before.Count - @(Get-DnsPin).Count
}

if ((Remove-DnsPin) -gt 0) {
    Write-Host "  cleared a DNS pin left over from an earlier run"
}

# Resolve the VPN server now. The /32 route needs a literal address, and a
# dynamic-DNS name can change between runs.
if ($VpnHost -match '^\d{1,3}(\.\d{1,3}){3}$') {
    $vpnIp = $VpnHost
} else {
    $vpnIp = (Resolve-DnsName -Name $VpnHost -Type A -ErrorAction Stop |
              Where-Object { $_.IPAddress } | Select-Object -First 1).IPAddress
}
if (-not $vpnIp) { throw "could not resolve $VpnHost" }

# The physical path to the internet, captured BEFORE the tunnel exists.
$phys = Get-NetIPConfiguration |
    Where-Object { $_.IPv4DefaultGateway } |
    Select-Object -First 1
if (-not $phys) { throw "no default route found - are you online?" }

$gateway = $phys.IPv4DefaultGateway.NextHop
$ifIndex = $phys.InterfaceIndex

Write-Host ""
Write-Host "  vpn server : $VpnHost -> $vpnIp"
Write-Host "  physical   : $($phys.InterfaceAlias) via $gateway (ifIndex $ifIndex)"
Write-Host "  local ip   : $($phys.IPv4Address.IPAddress)"
Write-Host ""

$routeAdded = $false
$dnsPinned  = $false
try {
    if (-not (Get-NetRoute -DestinationPrefix "$vpnIp/32" -ErrorAction SilentlyContinue)) {
        New-NetRoute -DestinationPrefix "$vpnIp/32" `
                     -InterfaceIndex $ifIndex `
                     -NextHop $gateway `
                     -RouteMetric 1 `
                     -PolicyStore ActiveStore | Out-Null
        $routeAdded = $true
        Write-Host "  pinned $vpnIp/32 via $gateway"
    } else {
        Write-Host "  host route for $vpnIp already present - leaving it alone"
    }

    # Run from a copy with the address we just resolved. A literal IP is
    # required: a hostname would be resolved through the tunnel it is opening.
    $runtimeConfig = Join-Path (Split-Path $ConfigPath) 'config.runtime.json'
    $json = [IO.File]::ReadAllText($ConfigPath)
    $addr = [regex]'"address"\s*:\s*"[^"]*"'
    if ($addr.Matches($json).Count -ne 1) {
        throw "expected exactly one ""address"" in $ConfigPath"
    }
    $json = $addr.Replace($json, """address"": ""$vpnIp""")
    [IO.File]::WriteAllText($runtimeConfig, $json, (New-Object Text.UTF8Encoding $false))

    # A failed pin is reported but does not stop the VPN: traffic is tunnelled
    # either way, only lookups could still reach the local router.
    try {
        Add-DnsClientNrptRule -Namespace '.' `
                              -NameServers $dnsPinServers `
                              -Comment $dnsPinTag `
                              -DisplayName 'Xray tunnel DNS pin' `
                              -ErrorAction Stop | Out-Null
        $dnsPinned = $true
        Clear-DnsClientCache -ErrorAction SilentlyContinue
        Write-Host "  dns pinned : all lookups -> $($dnsPinServers -join ', ') (inside the tunnel)"
    }
    catch {
        Write-Warning "DNS pin failed: $($_.Exception.Message)"
        Write-Warning "The tunnel will still start, but lookups may reach the local router."
    }

    Write-Host "  starting xray. Stop with Ctrl+C, not by closing this window."
    Write-Host ""
    & $XrayPath run -c $runtimeConfig
}
finally {
    if ((Remove-DnsPin) -gt 0) {
        Write-Host ""
        Write-Host "  removed the DNS pin"
    }
    elseif ($dnsPinned) {
        Write-Warning ("The DNS pin could not be removed. Lookups stay on " +
                       ($dnsPinServers -join ', ') +
                       " until the next run of this script clears it.")
    }
    if ($runtimeConfig -and (Test-Path $runtimeConfig)) {
        Remove-Item $runtimeConfig -Force -ErrorAction SilentlyContinue
    }
    if ($routeAdded) {
        Remove-NetRoute -DestinationPrefix "$vpnIp/32" `
                        -PolicyStore ActiveStore `
                        -Confirm:$false -ErrorAction SilentlyContinue
        Write-Host ""
        Write-Host "  removed host route for $vpnIp"
    }
    Write-Host "  tunnel down."
}
