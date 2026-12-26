<#
.SYNOPSIS
  Self-update the EDT MCP plugin into ONE running 1C:EDT session (the dev/test
  workspace), without touching any other EDT session on the same installation. With
  -AllInstallations, work on the installations that carry the plugin while no EDT of
  those installations is running - the release-checklist step that makes all
  installations on the machine hold the same build. -AllInstallations alone prints what
  it found and installs nothing; -Every or -InstallationMatch says which installations
  the run works on.

.DESCRIPTION
  One running session (default mode). Steps:
    1. Find the single running 1cedt.exe whose -data workspace matches -WorkspaceMatch.
       With no -WorkspaceMatch every running session qualifies, which resolves cleanly
       when exactly one is open; pass a substring of the workspace path to pick one out
       of several. Capture its exe path and full argument tail for a faithful relaunch.
       Every other 1cedt.exe is left strictly alone.
    2. Gracefully close ONLY that process. Preferred path: the MCP server's own
       restart_edt tool (a PROGRAMMATIC workbench close - no "Exit 1C:EDT?" prompt,
       which is what stalls an unattended window close); falls back to CloseMainWindow
       for older plugins without the tool. NEVER force-kill: if it does not exit within
       -CloseTimeoutSec (e.g. a dialog is up), the script aborts and leaves everything
       as-is for you to resolve.
    3. Run the Equinox p2 director (1cedtc.exe) to install/update the feature from the
       chosen repository - the local build or the one published with a release - into
       the shared p2 profile/bundle-pool. Installing something older than what is
       already running is refused unless -AllowDowngrade. No elevation - the
       EDT install lives under %LOCALAPPDATA% and the pool under %USERPROFILE%\.p2.
       From 0.2.60 on the delivery carries two bundles (ru.aiedt.mcp.server and
       ru.aiedt.mcp.oform): the repository has to offer both at one version, and an
       installation is confirmed only when the area it loads records both at the
       version installed and the p2 profile of that area holds the exact feature
       group at that version. A profile that cannot be read, is bound to another
       area, or holds a record without a version is refused; public bundle records
       that differ from the profile are reported with their versions and decide
       nothing. A p2 profile that still installs the private
       ru.aiedt.mcp.oform.feature - read from the installed units of the profile of the
       loaded area, which no directory of cached jars or features proves - is refused
       with the p2 migration it needs; nothing is uninstalled automatically.
    4. Relaunch the dev session with the captured arguments (unless -NoRestart).
    5. Poll the MCP /health endpoint, on the port discovered from the dev workspace's
       prefs (mcpServerPort), until the server is back (or -HealthTimeoutSec).

  -AllInstallations (closed-EDT mode). Steps:
    1. Ask scripts/report-plugin-jars.py --json which installations record the plugin and
       where each of them reads it from - its own configuration area or a shared profile
       in the user's home. One place decides what an installation is, so the installer
       and the jar report never disagree.
    2. Print every installation found with its EDT version, every record of the plugin it
       holds and which of them it actually loads, and the java its director would run.
       With -Every or -InstallationMatch the run then works on the installations named;
       with neither it stops here and installs nothing.
    3. Refuse the whole run when a record belongs to no installation found here, when a
       bundles.info cannot be read, when the p2 profile of a selected installation cannot
       be read, is bound elsewhere or holds a record without a version, or while any
       1cedt.exe or javaw.exe of a selected installation is alive - or of another
       installation that loads the same bundles.info
       of a shared profile - naming the PIDs, their installation and their -data workspace.
       No process is closed or killed in this mode, and no session is started: close them
       yourself and re-run. Versions compare in the order p2 resolves them, so a release
       over a local build of the same version (0.2.60 over 0.2.60.<stamp>) is a downgrade:
       refused, and installed with -AllowDowngrade.
    4. Run the p2 director of EACH selected installation, with the java named by that
       installation's ini, then -JavaExe, then JAVA_HOME, then the java on PATH.
    5. Read the versions back and print installation / before / after, exiting non-zero
       unless every selected installation holds the installed version - for a delivery
       from the shared floor on, an installation already at the server version and
       missing the second bundle is half a delivery, not success.

  -WhatIf prints that plan without downloading, installing or otherwise changing
  anything.

.NOTES
  Other EDT sessions are never closed, killed or launched. The director updates the
  on-disk profile only; another running session keeps its in-memory plugin until it is
  itself restarted by you. p2 director generally succeeds while another session of the
  same install is open (that session does not hold an exclusive profile lock unless it
  is mid p2-operation); if it does fail on a lock, this script reports it and relaunches
  the dev session with the existing (un-updated) plugin so you are never left without an IDE.

  Exit codes: 0 done; 2 repository or argument problem; 3 refused (no installation named,
  a record of no installation found here, an unreadable bundles.info, the installed profile
  of the target session cannot be read, an EDT of a selected installation running, or a
  downgrade without -AllowDowngrade); 4 the session did not close; 5 the director failed;
  6 the version could not be confirmed afterwards; 7 the session could not be relaunched.

  PowerShell 5.1+ compatible (no PS7-only syntax) so it runs from either shell.

.EXAMPLE
  pwsh -NoProfile -File scripts\edt-selfupdate.ps1
  Local build when this working copy has one, otherwise the latest release.

.EXAMPLE
  pwsh -NoProfile -File scripts\edt-selfupdate.ps1 -WorkspaceMatch my-project -Source release
  The published build, whatever is in target\. Add -ReleaseTag v0.2.1 to pin a version.

.EXAMPLE
  pwsh -NoProfile -File scripts\edt-selfupdate.ps1 -Source local
  The build in this working copy, and an error rather than a download if there is none.

.EXAMPLE
  pwsh -NoProfile -File scripts\edt-selfupdate.ps1 -AllInstallations -WhatIf -RepoPath .\mcp\repositories\ru.aiedt.mcp.server.repository\target\repository
  Which installations would take this build, and which are held back by a running EDT.

.EXAMPLE
  pwsh -NoProfile -File scripts\edt-selfupdate.ps1 -AllInstallations -Every -RepoPath .\mcp\repositories\ru.aiedt.mcp.server.repository\target\repository
  Install into every installation found. -InstallationMatch "<substring>;<substring>" names some of them.
#>
[CmdletBinding()]
param(
    # Substring identifying the target workspace in the 1cedt.exe -data argument.
    # Empty matches any workspace, which is enough when a single session is running.
    [string]$WorkspaceMatch = '',
    # P2 repository to install from. Given explicitly it wins over -Source.
    [string]$RepoPath,
    # Where the plugin comes from when -RepoPath is not given:
    #   local   - the Maven/Tycho build output in this working copy
    #   release - the p2 repository published with a GitHub release
    #   auto    - the local build when it exists, the release otherwise
    [ValidateSet('auto', 'local', 'release')]
    [string]$Source = 'auto',
    # Which release to take with -Source release: 'latest' or a tag such as v0.2.1.
    [string]$ReleaseTag = 'latest',
    # Repository the release is downloaded from.
    [string]$Repo = 'Desko77/ai-edt',
    # Install a bundle older than the one already running. Off by default, because
    # a local build is 0.1.0.<timestamp> and would otherwise quietly replace a release.
    [switch]$AllowDowngrade,
    # Feature installable-unit id to install/update.
    [string]$FeatureIU = 'ru.aiedt.mcp.server.feature.feature.group',
    # Max seconds to wait for the graceful close before aborting (never kills).
    [int]$CloseTimeoutSec = 120,
    # Max seconds to wait for the MCP /health endpoint after relaunch.
    [int]$HealthTimeoutSec = 240,
    # MCP server port. 0 = auto-discover from the dev workspace's plugin prefs
    # (mcpServerPort); falls back to 12250 when the pref is absent. The server binds
    # the CONFIGURED port (often not 12250), so a hardcoded probe port can miss it.
    [int]$McpPort = 0,
    # Skip the relaunch (leave the dev session closed).
    [switch]$NoRestart,
    # First install of a NEW feature id (not yet in the p2 profile): omit -uninstallIU so
    # the director does not hard-fail trying to remove an IU that is not installed.
    [switch]$SkipUninstall,
    # Closed-EDT mode: work on the installations that carry the plugin, one director run each,
    # instead of on one running session. Refuses while an EDT of a target installation is running -
    # no session is closed, killed or started.
    [switch]$AllInstallations,
    # Which installations to install into: substrings of the installation path, separated by ';'.
    # Only the named ones are touched, and a substring matching none is an error rather than a no-op.
    [string[]]$InstallationMatch = @(),
    # Install into every installation found. The other way to name them is -InstallationMatch.
    [switch]$Every,
    # Print the plan of -AllInstallations and change nothing.
    [Alias('DryRun')]
    [switch]$WhatIf,
    # Python interpreter that reads the installation report (scripts/report-plugin-jars.py),
    # in both modes: the report is what tells the legacy check and the delivery confirmation
    # what the installation actually loads. Empty searches python and python3 on PATH.
    [string]$PythonExe = '',
    # java.exe for the directors of installations whose 1cedt.ini names no -vm (the ones the 1C
    # launcher starts). Empty takes JAVA_HOME, and with that empty too the director uses the java
    # on PATH.
    [string]$JavaExe = '',
    # Server bundle whose installations and versions are read. The feature installed is -FeatureIU.
    [ValidateSet('ru.aiedt.mcp.server')]
    [string]$BundleSymbolicName = 'ru.aiedt.mcp.server'
)

$ErrorActionPreference = 'Stop'

# The first release whose delivery carries two bundles. Before it the ordinary-forms bundle
# was not part of the public installation, so an old repository or profile without it is the
# norm rather than damage; from it on, a delivery that holds only the server bundle is half
# a delivery and this script refuses to call it installed.
$script:SharedDeliveryFloor = '0.2.60'
$script:OformBundle = 'ru.aiedt.mcp.oform'

# The private ordinary-forms delivery installed a feature of its own. A run into a profile
# that still installs that feature - read from the installed units of the p2 profile the
# loaded area provisions from, not from any directory of cached jars or features - refuses
# and names the units found: the removal is a separate, agreed p2 step, and nothing here
# uninstalls on its own or widens an allowlist. The group IU is what that step uninstalls;
# the artifact IU follows its group, and naming an IU that is not installed would fail the
# whole director request.
$script:LegacyOformFeatureGroupIU = 'ru.aiedt.mcp.oform.feature.feature.group'

function Write-Step($m) { Write-Host "[selfupdate] $m" -ForegroundColor Cyan }
function Write-Note($m) { Write-Host "[selfupdate] $m" }
function Write-Warn2($m) { Write-Host "[selfupdate] WARN: $m" -ForegroundColor Yellow }
function Write-Err2($m) { Write-Host "[selfupdate] ERROR: $m" -ForegroundColor Red }

if ($WhatIf -and -not $AllInstallations) {
    Write-Err2 "-WhatIf belongs to -AllInstallations: the single-session mode changes a running session and has no dry run."
    exit 2
}
# pwsh -File binds a repeated named parameter as an error and "a,b" as one string, so several
# substrings travel in one value.
$InstallationMatch = @($InstallationMatch | ForEach-Object { $_ -split ';' } |
    ForEach-Object { $_.Trim() } | Where-Object { $_ })
if ($InstallationMatch.Count -gt 0 -and -not $AllInstallations) {
    Write-Err2 "-InstallationMatch belongs to -AllInstallations: the single-session mode works on the one running session."
    exit 2
}
if ($Every -and -not $AllInstallations) {
    Write-Err2 "-Every belongs to -AllInstallations: the single-session mode works on the one running session."
    exit 2
}
if ($Every -and $InstallationMatch.Count -gt 0) {
    Write-Err2 "-Every and -InstallationMatch name the installations two ways. Pass one of them."
    exit 2
}

# ---------------------------------------------------------------------------
# 0. Resolve and validate the P2 repository (local build or published release)
# ---------------------------------------------------------------------------

# Compares two bundle versions. A local build is 0.1.0.<timestamp>, a release is
# 0.2.1 - so the numeric part decides first and the qualifier only breaks ties
# between builds of the same version. [version] cannot be used: the timestamp
# qualifier overflows Int32.
function Compare-BundleVersion([string]$a, [string]$b) {
    $pa = $a -split '\.'; $pb = $b -split '\.'
    for ($i = 0; $i -lt 3; $i++) {
        $na = 0; $nb = 0
        [void][int]::TryParse($pa[$i], [ref]$na)
        [void][int]::TryParse($pb[$i], [ref]$nb)
        if ($na -ne $nb) { if ($na -gt $nb) { return 1 } else { return -1 } }
    }
    $qa = if ($pa.Count -gt 3) { $pa[3] } else { '' }
    $qb = if ($pb.Count -gt 3) { $pb[3] } else { '' }
    # One side without a qualifier is not an older build - it is a version reported
    # without one. The server does exactly that (major.minor.micro), so comparing a
    # local 0.1.0.<timestamp> against it by qualifier would call every local build
    # newer, and a release against itself older. Qualifiers only separate builds of
    # the same version when both carry one.
    if (-not $qa -or -not $qb) { return 0 }
    return [string]::Compare($qa, $qb, [StringComparison]::Ordinal)
}

# The order p2 and OSGi resolve by, for two versions that both come from bundles.info or a jar
# name: major.minor.micro numerically, then the qualifier as a string, where an empty qualifier
# sorts BEFORE any non-empty one. A release 0.2.60 is therefore older than a local 0.2.60.<stamp>,
# and replacing the local build with it is a downgrade.
function Compare-P2Version([string]$a, [string]$b) {
    $pa = $a -split '\.'; $pb = $b -split '\.'
    for ($i = 0; $i -lt 3; $i++) {
        $na = 0; $nb = 0
        [void][int]::TryParse($pa[$i], [ref]$na)
        [void][int]::TryParse($pb[$i], [ref]$nb)
        if ($na -ne $nb) { if ($na -gt $nb) { return 1 } else { return -1 } }
    }
    $qa = if ($pa.Count -gt 3) { ($pa[3..($pa.Count - 1)] -join '.') } else { '' }
    $qb = if ($pb.Count -gt 3) { ($pb[3..($pb.Count - 1)] -join '.') } else { '' }
    return [Math]::Sign([string]::Compare($qa, $qb, [StringComparison]::Ordinal))
}

# Whether a bundle version is at or above a floor release. The qualifier never decides:
# 0.2.60.<stamp> is a build OF 0.2.60, not a version after it, so only the three numeric
# segments are compared. A segment that is no number reads as the floor's segment is lower.
function Test-VersionAtLeast([string]$Version, [string]$Floor) {
    function LeadingDigits([string]$segment) {
        $m = [regex]::Match($segment, '^\d+')
        if ($m.Success) { return [int]$m.Value }
        return 0
    }
    $va = @($Version -split '\.'); $fa = @($Floor -split '\.')
    for ($i = 0; $i -lt 3; $i++) {
        $x = 0; $y = 0
        if ($i -lt $va.Count) { $x = LeadingDigits $va[$i] }
        if ($i -lt $fa.Count) { $y = LeadingDigits $fa[$i] }
        if ($x -ne $y) { return $x -gt $y }
    }
    return $true
}

# Confirms the live registration independently of tool visibility and write permissions.
# Missing or unauthenticated health data cannot confirm an ordinary-forms runtime.
function Test-OrdinaryFormsRegistered([string]$Body) {
    try {
        $health = ConvertFrom-Json -InputObject $Body -ErrorAction Stop
        return ($health.ordinaryFormsRegistered -is [bool]) -and $health.ordinaryFormsRegistered
    } catch {
        return $false
    }
}

# The jars of the plugin bundles a repository offers, highest version of each. Pure over the
# directory it is given, so the check on a repository is tested against a made-up one.
function Find-RepoBundles([string]$RepoPath) {
    $found = @{}
    foreach ($bundle in @($BundleSymbolicName, $script:OformBundle)) {
        $best = $null; $bestVersion = $null
        $dir = Join-Path $RepoPath 'plugins'
        if (Test-Path -LiteralPath $dir) {
            foreach ($cand in @(Get-ChildItem -LiteralPath $dir -Filter ($bundle + '_*.jar') -ErrorAction SilentlyContinue)) {
                $m = [regex]::Match($cand.Name, '^' + [regex]::Escape($bundle) + '_(.+)\.jar$')
                if (-not $m.Success) { continue }
                if (-not $best -or (Compare-P2Version $m.Groups[1].Value $bestVersion) -gt 0) {
                    $best = $cand; $bestVersion = $m.Groups[1].Value
                }
            }
        }
        $found[$bundle] = @{ Jar = $best; Version = $bestVersion }
    }
    return [PSCustomObject]@{
        Server         = $found[$BundleSymbolicName].Jar
        ServerVersion  = $found[$BundleSymbolicName].Version
        Oform          = $found[$script:OformBundle].Jar
        OformVersion   = $found[$script:OformBundle].Version
    }
}

# --- the installation report: one discovery for both modes ---------------------------
#
# Where an installation is and where it reads its bundles from is decided by
# scripts/report-plugin-jars.py, which answers that question for the jar report too. Reading
# the layout a second time here is how the installer and the report come to disagree about
# which version an installation actually loads. Both modes of this script ask it: the
# closed-EDT one for the whole machine, the running-session one for the installation of its
# session - an installation whose configuration sits in the shared profile of the user's
# home answers nothing over its own directory.

function Resolve-PythonExe([string]$explicit) {
    $names = if ($explicit) { @($explicit) } else { @('python', 'python3') }
    foreach ($name in $names) {
        $command = Get-Command $name -ErrorAction SilentlyContinue | Select-Object -First 1
        if (-not $command) { continue }
        $path = $command.Source
        # An interpreter that answers nothing is the Microsoft Store stub, which opens a
        # window instead of running a script.
        $probe = & $path -c "print('ok')" 2>&1
        if ($LASTEXITCODE -eq 0 -and ($probe | Out-String).Trim() -eq 'ok') { return $path }
    }
    return $null
}

# The installation report as objects, or $null when the interpreter or the report failed.
# The caller may name directories searched beside the report's usual places - the
# installation it asks about need not sit under them.
function Get-InstallationReport([string]$interpreter, [string]$reportPath, [string]$bundle,
    [string[]]$ExtraRoots = @(), [string]$TargetFeatureIU = 'ru.aiedt.mcp.server.feature.feature.group') {
    $arguments = @('-X', 'utf8', $reportPath, '--json', '--bundle', $bundle, '--feature-iu', $TargetFeatureIU)
    foreach ($root in @($ExtraRoots)) {
        if ($root) { $arguments += @('--also-root', $root) }
    }
    $output = & $interpreter @arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        Write-Err2 "The installation report failed (exit $LASTEXITCODE):"
        $output | ForEach-Object { Write-Note "  | $_" }
        return $null
    }
    try { return ($output | Out-String | ConvertFrom-Json) }
    catch {
        Write-Err2 "The installation report did not print JSON: $($_.Exception.Message)"
        return $null
    }
}

# A path normalised the way the report normalises the areas it names: full, back slashes,
# no trailing separator, lower case.
function Get-NormalPath([string]$path) {
    if (-not $path) { return '' }
    return ([IO.Path]::GetFullPath(($path -replace '/', '\'))).TrimEnd('\').ToLowerInvariant()
}

# The configuration area an installation loads: the one holding the record the report marks
# active, normalised so that it compares with the areas the report's consumers name.
function Get-ActiveArea($records) {
    foreach ($record in @($records)) {
        if ($record.active) { return Get-NormalPath (Split-Path (Split-Path ([string]$record.bundlesInfo))) }
    }
    return ''
}

# The record of an installation its launcher reads bundles from, or $null when the report marks
# none. The report decides that by the configuration area the installation uses; the other
# records are areas it stopped reading from.
function Get-ActiveRecord($records) {
    foreach ($record in @($records)) {
        if ($record.active) { return $record }
    }
    return $null
}

# What an installation loads now: the highest version in its active record, or $null when the
# report marks none. A build recorded only in an area the launcher ignores is not what runs, so
# the version there does not decide whether this installation needs the build.
function Get-RecordedVersion($records) {
    $active = Get-ActiveRecord $records
    if (-not $active) { return $null }
    $best = $null
    foreach ($version in @($active.versions)) {
        if (-not $best -or (Compare-P2Version $version $best) -gt 0) { $best = $version }
    }
    return $best
}

# The report entry of one installation directory, or $null. The comparison is normalised:
# the path the caller holds comes from a running process, the one the report holds from a
# directory walk, and Windows spells one directory in either case.
function Get-ReportEntry($report, [string]$installDir) {
    $wanted = Get-NormalPath $installDir
    foreach ($entry in @($report.installations)) {
        if ((Get-NormalPath ([string]$entry.install)) -eq $wanted) { return $entry }
    }
    return $null
}

# What the report records for one installation directory: the highest version in the record
# its launcher loads, or $null.
function Get-ReportedVersion($report, [string]$installDir) {
    $entry = Get-ReportEntry $report $installDir
    if ($entry) { return (Get-RecordedVersion $entry.records) }
    return $null
}

# The exact installable-unit membership from the p2 profile of the area the installation loads,
# optionally at one version: the readback of an install asks for the version just installed.
# A matching bundles.info version alone cannot confirm a feature-group installation.
function Get-ReportedFeatureGroupInstalled($report, [string]$ConfigArea, [string]$FeatureIU, [string]$Version = '') {
    $status = Get-AreaP2Status $report $ConfigArea
    return (Test-FeatureGroupInstalled $status $FeatureIU $Version)
}

# The configuration area an installation loads, whether or not it records anything of its own.
# The report's consumers list names it for every installation it found: an installation whose
# ini points at another installation's area records nothing there of its own and still loads
# it, so only that list answers for it.
function Get-LoadedAreaForInstall($report, [string]$installDir) {
    $wanted = Get-NormalPath $installDir
    foreach ($consumer in @($report.consumers)) {
        if ((Get-NormalPath ([string]$consumer.install)) -eq $wanted) { return (Get-NormalPath ([string]$consumer.loads)) }
    }
    $entry = Get-ReportEntry $report $installDir
    if ($entry) { return (Get-ActiveArea $entry.records) }
    return ''
}

# The highest version recorded in one configuration area, over every record any holder keeps
# there and over an unclaimed one: the area, not the installation, decides what runs from it.
# An installation that loads another one's area through -configuration owns no record of its
# own there and still runs what that area records, so reading only its own records would call
# a fully known matching area unconfirmed.
function Get-AreaVersion($report, [string]$ConfigArea) {
    if (-not $ConfigArea) { return $null }
    $area = Get-NormalPath $ConfigArea
    $records = @()
    foreach ($entry in @($report.installations)) { $records += @($entry.records) }
    $records += @($report.unclaimed | Where-Object { $_ })
    $best = $null
    foreach ($record in @($records)) {
        $recordArea = Get-NormalPath (Split-Path (Split-Path ([string]$record.bundlesInfo)))
        if ($recordArea -ne $area) { continue }
        foreach ($version in @($record.versions)) {
            if (-not $best -or (Compare-P2Version $version $best) -gt 0) { $best = $version }
        }
    }
    return $best
}

# Whether an installation is confirmed for a shared delivery: the version it EFFECTIVELY
# holds of each bundle - the highest recorded in the area it loads, because the
# configurator loads one bundle and not a list - is the version just installed, for BOTH
# bundles. A matching version beside a newer one is not a confirmation: the newer one is
# what runs, and reading the matching one alone would call a mixed profile whole.
function Test-SharedDeliveryConfirmed([string]$ServerVersion, [string]$OformVersion,
    [string]$InstalledVersion, [bool]$FeatureGroupInstalled = $true) {
    return $FeatureGroupInstalled -and ($ServerVersion -eq $InstalledVersion) -and
           ($OformVersion -eq $InstalledVersion)
}

# The installed p2 state of one loaded configuration area, as the report read it. The report
# key is the area ROOT - the parent of the configuration directory, beside which the p2
# registry sits - normalised the way both sides normalise the area itself.
function Get-AreaP2Status($report, [string]$ConfigArea) {
    if (-not $ConfigArea) { return $null }
    $root = Get-NormalPath (Split-Path -Parent $ConfigArea)
    if (-not $report) { return $null }
    $profiles = $report.PSObject.Properties['p2Profiles'].Value
    if (-not $profiles) { return $null }
    return $profiles.PSObject.Properties[$root].Value
}

# The target feature group is installed only when the report read that exact IU from a
# readable, bound p2 profile; asked with a version, only at that version - the readback of an
# install must not take a unit left at the old version for the delivery just installed.
# Unknown profile state stays undecided; bundle records are not a substitute for membership.
function Test-FeatureGroupInstalled($ProfileStatus, [string]$FeatureIU, [string]$Version = '') {
    if (-not $ProfileStatus -or [string]$ProfileStatus.status -ne 'known') { return $null }
    foreach ($unit in @($ProfileStatus.installableUnits)) {
        if ([string]$unit.id -ceq $FeatureIU) {
            if ($Version) { return ([string]$unit.version -ceq $Version) }
            return $true
        }
    }
    return $false
}

# The public bundle records of one profile status that differ from its bundles.info, or none.
function Get-AreaMembershipDrift($ProfileStatus) {
    if (-not $ProfileStatus) { return @() }
    $property = $ProfileStatus.PSObject.Properties['membership']
    if (-not $property) { return @() }
    return @($property.Value | Where-Object { $_ })
}

# The legacy verdict for the area an installation loads. What p2 itself resolved as
# installed decides: the exact unit ids of the private ordinary-forms feature in the latest
# snapshot of the area's profile. A profile the report could not read - no registry, several
# profiles none selected, a latest snapshot that will not parse, a profile bound to another
# area - leaves legacy presence undecided, and undecided is refused, never read as absent:
# a cached jar or feature directory is not installed membership either way. So does a profile
# holding a record without a version: it proves neither a version installed nor absence.
# Public-bundle membership drift is diagnostic only when the p2 profile itself was read and
# bound. It does not decide whether the target feature group is installed; that exact IU is
# read from the profile, and a readable profile that reports no IU list decides nothing.
function Get-LegacyOformVerdict($report, [string]$ConfigArea,
    [string]$TargetVersion = $script:SharedDeliveryFloor,
    [string]$FeatureIU = 'ru.aiedt.mcp.server.feature.feature.group') {
    if ($TargetVersion -and -not (Test-VersionAtLeast $TargetVersion $script:SharedDeliveryFloor)) {
        # An older public delivery runs no profile discovery; its caller keeps the decision
        # the bundle record gave.
        return [PSCustomObject]@{ Refuse = $false; Units = @(); Drift = @(); Reason = $null }
    }
    $status = Get-AreaP2Status $report $ConfigArea
    if (-not $status) {
        return [PSCustomObject]@{
            Refuse = $true; Units = @(); Drift = @()
            Reason = 'the report names no p2 profile for the area this installation loads' }
    }
    $membership = Get-AreaMembershipDrift $status
    if ([string]$status.status -ne 'known') {
        # Unreadable, unbound, or holding a record without a version: the report's reason says
        # which, and the membership lines name the records that differ.
        return [PSCustomObject]@{
            Refuse = $true; Units = @(); Drift = $membership; Reason = [string]$status.reason }
    }
    if ($null -eq $status.installableUnits) {
        # A readable profile whose payload carries no IU list decides nothing about the
        # target; its absence is not inferred.
        return [PSCustomObject]@{
            Refuse = $true; Units = @(); Drift = @()
            Reason = "the readable profile does not report membership for $FeatureIU" }
    }
    return [PSCustomObject]@{
        Refuse = $false; Units = @($status.legacyUnits); Drift = $membership; Reason = [string]$status.reason
        TargetInstalled = (Test-FeatureGroupInstalled $status $FeatureIU) }
}

# The refusal both modes print over legacy units the profile installs. It names the units
# found and the director step that removes them, and hands that step to a separate, agreed
# migration: nothing is uninstalled here.
function Write-LegacyOformRefusal([string]$Area, $LegacyUnits) {
    Write-Err2 "The p2 profile of the area this installation loads still installs the private ordinary-forms feature ($Area):"
    foreach ($unit in @($LegacyUnits)) { Write-Note ("  {0}  {1}" -f $unit.id, $unit.version) }
    Write-Err2 "Installing the shared delivery beside it needs an agreed migration. Uninstall the legacy feature with that installation's director:"
    Write-Note "  1cedtc.exe -nosplash -application org.eclipse.equinox.p2.director -uninstallIU $($script:LegacyOformFeatureGroupIU)"
    Write-Note "  (or the agreed migration plan for this stand), then re-run this script."
    Write-Err2 "Nothing was removed or installed here."
}

# One diagnostic line: the bundle, then the versions each side holds or 'none'.
function Format-MembershipDrift($item) {
    $recorded = (@($item.bundlesInfo | Where-Object { $_ }) -join ', ')
    $resolved = (@($item.p2Profile | Where-Object { $_ }) -join ', ')
    if (-not $recorded) { $recorded = 'none' }
    if (-not $resolved) { $resolved = 'none' }
    return ("  {0}  bundles.info: {1}  p2 profile: {2}" -f $item.id, $recorded, $resolved)
}

# The public bundle records of a readable, bound profile that differ from its bundles.info: a
# diagnostic with the versions each side holds or lacks, printed before and again after an
# install. The exact feature IU of that profile decides; the differences never do.
function Write-MembershipDrift($Drift, [string]$Who) {
    Write-Warn2 "Public bundle membership differs from bundles.info ($Who); the exact feature IU of the bound p2 profile decides."
    foreach ($item in @($Drift)) { Write-Note (Format-MembershipDrift $item) }
}

# The refusal both modes print over a verdict that refuses. Two findings refuse the same way
# and read nothing alike: a profile the report could not read or bind, and a profile that was
# read and holds a record without a version or records the plugin differently from the
# bundles.info the launcher loads. The second carries the differing bundles as Drift, with
# the versions each side holds or lacks, and is printed as what it is rather than as a file
# that would not read. Both stop the run before anything changes.
function Write-ProfileRefusal($Verdict, [string]$Who, [string]$Area, [string]$NothingLine) {
    $drift = @($Verdict.Drift | Where-Object { $_ })
    if ($drift.Count -eq 0) {
        Write-Err2 "The installed profile of $Who cannot establish membership ($($Verdict.Reason)),"
        Write-Err2 "so the private ordinary-forms feature cannot be ruled out. $NothingLine"
        return
    }
    Write-Err2 "The p2 profile of the area this installation loads ($Area) was read, but does not record the plugin the way its bundles.info does:"
    foreach ($item in $drift) { Write-Note (Format-MembershipDrift $item) }
    if ($Verdict.Reason) {
        Write-Err2 "$($Verdict.Reason)"
    }
    Write-Err2 "A profile that disagrees with the bundles.info the launcher loads, or a record without a version, is no state to install into, and the private ordinary-forms feature cannot be ruled out from it. $NothingLine"
}

# Every call this script makes to its own server goes through here. Deliberately
# not Invoke-WebRequest / Invoke-RestMethod: those honour the system proxy, and a
# proxy that cannot reach localhost turns a healthy server into a generic
# HttpRequestException. That once disabled the downgrade check silently, and the
# same trap sits under the /health poll - so both use this.
#
# Returns Answered (the listener replied at all, whatever the status) and Body.
function Invoke-LocalHttp([string]$url) {
    $result = @{ Answered = $false; Body = $null }
    try {
        $req = [System.Net.HttpWebRequest]::Create($url)
        $req.Proxy = $null
        $req.Timeout = 5000
        $resp = $req.GetResponse()
        $reader = New-Object System.IO.StreamReader($resp.GetResponseStream())
        $result.Body = $reader.ReadToEnd()
        $reader.Close(); $resp.Close()
        $result.Answered = $true
    } catch [System.Net.WebException] {
        # A status code means the listener is there; only a connection failure does not.
        if ($_.Exception.Response) { $result.Answered = $true }
    } catch {
        # Anything else counts as no answer.
    }
    return $result
}

# Asks the running server what plugin version it is.
function Get-RunningPluginVersion([int]$port) {
    $r = Invoke-LocalHttp "http://localhost:$port/mcp"
    if ($r.Body) {
        $m = [regex]::Match($r.Body, '"version"\s*:\s*"([^"]+)"')
        if ($m.Success) { return $m.Groups[1].Value }
    }
    return $null
}

# What the installation currently provisions, for when the server does not answer.
#
# Read from bundles.info - the list the configurator actually loads - and not from
# the bundle pool. The pool keeps every version ever downloaded, including the
# 3.1.0.* line this product carried before the renumbering, so its maximum is a
# historical artefact: taking it would refuse every install rather than only a
# downgrade. The install's own plugins directory is the fallback, and it holds
# what was provisioned rather than an archive.
function Get-InstalledPluginVersion([string]$installDir) {
    $cfg = Join-Path $installDir 'configuration\org.eclipse.equinox.simpleconfigurator\bundles.info'
    if (Test-Path -LiteralPath $cfg) {
        foreach ($line in (Get-Content -LiteralPath $cfg)) {
            $m = [regex]::Match($line, '^ru\.aiedt\.mcp\.server,([^,]+),')
            if ($m.Success) { return $m.Groups[1].Value }
        }
    }
    $best = $null
    $dir = Join-Path $installDir 'plugins'
    if (Test-Path -LiteralPath $dir) {
        foreach ($f in (Get-ChildItem -LiteralPath $dir -Filter 'ru.aiedt.mcp.server_*.jar' -ErrorAction SilentlyContinue)) {
            $m = [regex]::Match($f.Name, '^ru\.aiedt\.mcp\.server_(.+)\.jar$')
            if ($m.Success -and (-not $best -or (Compare-P2Version $m.Groups[1].Value $best) -gt 0)) {
                $best = $m.Groups[1].Value
            }
        }
    }
    return $best
}

# Validates a p2 repository and picks the bundle it offers. One place, so the
# release picked up as a fallback goes through exactly the checks the first
# repository did - an unvalidated second path is how a fallback quietly becomes
# the unchecked one.
#
# Highest by version, not by name: sorting strings puts 0.9 above 0.10 and orders
# timestamp qualifiers by text.
#
# A repository whose server bundle is from the shared delivery on has to offer the second
# bundle too, at the same version: the delivery installs both, and a repository with the
# server alone would install half of it and answer success.
function Resolve-RepoBundle([string]$repoPath) {
    if (-not (Test-Path -LiteralPath (Join-Path $repoPath 'content.jar'))) {
        Write-Err2 "Not a P2 repository (no content.jar): $repoPath"
        exit 2
    }
    $found = Find-RepoBundles $repoPath
    $jar = $found.Server
    $version = $found.ServerVersion
    if ($version -and (Test-VersionAtLeast $version $script:SharedDeliveryFloor)) {
        if (-not $found.OformVersion) {
            Write-Err2 "The repository offers $BundleSymbolicName $version and no $script:OformBundle jar - a delivery from $($script:SharedDeliveryFloor) on installs both."
            exit 2
        }
        if ((Compare-P2Version $found.OformVersion $version) -ne 0) {
            Write-Err2 "The repository offers $BundleSymbolicName $version beside $script:OformBundle $($found.OformVersion) - one delivery carries both at one version."
            exit 2
        }
    }
    # PSCustomObject rather than a hashtable: both return intact from a function,
    # but this one leaves no room to wonder how an older host treats it, and the
    # 5.1 this script promises to run on cannot be exercised from here.
    return [PSCustomObject]@{ Jar = $jar; Version = $version }
}

# Downloads the p2 repository published with a release and unpacks it. The asset
# name is fixed by release.yml, so 'latest' keeps working without a tag.
function Get-ReleaseRepo([string]$repo, [string]$tag) {
    $asset = 'AI-EDT-update-site.zip'
    $url = if ($tag -and $tag -ne 'latest') {
        "https://github.com/$repo/releases/download/$tag/$asset"
    } else {
        "https://github.com/$repo/releases/latest/download/$asset"
    }
    $dest = Join-Path $env:TEMP ("aiedt-selfupdate-" + $tag)
    if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Recurse -Force }
    New-Item -ItemType Directory -Path $dest -Force | Out-Null
    $zip = Join-Path $dest $asset
    Write-Step "Downloading $tag from $repo..."
    Write-Note "  $url"
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
        Invoke-WebRequest -Uri $url -OutFile $zip -UseBasicParsing
    } catch {
        Write-Err2 "Download failed: $($_.Exception.Message)"
        Write-Err2 "No network, or the release carries no $asset. Build locally and pass -Source local."
        exit 2
    }
    Expand-Archive -LiteralPath $zip -DestinationPath $dest -Force
    Remove-Item -LiteralPath $zip -Force
    return $dest
}

$localRepo = Join-Path $PSScriptRoot '..\mcp\repositories\ru.aiedt.mcp.server.repository\target\repository'
$hasLocal = Test-Path -LiteralPath (Join-Path $localRepo 'content.jar')

if ($RepoPath) {
    # An explicit path wins over -Source: the caller already said where to look.
    $sourceLabel = 'explicit path'
} elseif ($Source -eq 'release') {
    # A dry run promises to change nothing, and a download writes to the temp directory.
    if ($WhatIf) {
        Write-Err2 "-WhatIf does not download: pass -RepoPath <directory of a built repository>."
        exit 2
    }
    $RepoPath = Get-ReleaseRepo $Repo $ReleaseTag
    $sourceLabel = "release $ReleaseTag"
} elseif ($Source -eq 'local') {
    if (-not $hasLocal) {
        Write-Err2 "No local build at $localRepo - run the Maven build, or use -Source release."
        exit 2
    }
    $RepoPath = $localRepo
    $sourceLabel = 'local build'
} else {
    # auto: whatever is at hand. A local build means someone is iterating on the
    # code and wants that; without one, the published release is the only sane
    # answer - a fresh clone has nothing to install.
    if ($hasLocal) {
        $RepoPath = $localRepo
        $sourceLabel = 'local build (auto)'
    } elseif ($WhatIf) {
        Write-Err2 "-WhatIf does not download: pass -RepoPath <directory of a built repository>."
        exit 2
    } else {
        $RepoPath = Get-ReleaseRepo $Repo $ReleaseTag
        $sourceLabel = "release $ReleaseTag (auto, no local build)"
    }
}

try {
    $RepoPath = (Resolve-Path -LiteralPath $RepoPath).Path
} catch {
    Write-Err2 "Repo path not found: $RepoPath (build the plugin first)"
    exit 2
}
$repoUrl = ([System.Uri]$RepoPath).AbsoluteUri   # file:///E:/.../repository
$repoInfo = Resolve-RepoBundle $RepoPath
$builtJar = $repoInfo.Jar
Write-Step "Repo: $RepoPath"
Write-Note "  source: $sourceLabel"
$repoVersion = $repoInfo.Version
if ($builtJar) { Write-Note "  bundle: $($builtJar.Name)" }

# ---------------------------------------------------------------------------
# 0b. -AllInstallations: work on the installations that record the plugin while no EDT of
#     the named ones is running (closed-EDT mode)
# ---------------------------------------------------------------------------
if ($AllInstallations) {

    # True when a path is a directory itself or lies under it.
    function Test-UnderPath([string]$path, [string]$directory) {
        if (-not $path -or -not $directory) { return $false }
        $p = $path.TrimEnd('\', '/')
        $d = $directory.TrimEnd('\', '/')
        return $p.StartsWith($d + '\', [StringComparison]::OrdinalIgnoreCase) -or
               $p.StartsWith($d + '/', [StringComparison]::OrdinalIgnoreCase)
    }

    # The processes of an installation: its own launcher, and the JVM that launcher started. The
    # JVM runs from a shared JDK, so its own path says nothing about the installation - the
    # installation directory appears in its command line, in the launcher jar it was started with.
    # The launcher hands the JVM its own path in the form it was started with, so a session started
    # with forward slashes carries the installation directory written that way.
    function Get-InstallationProcess([string]$installDir) {
        $found = @()
        $wanted = $installDir -replace '/', '\'
        $filter = "Name='1cedt.exe' or Name='1cedtc.exe' or Name='javaw.exe' or Name='java.exe'"
        foreach ($p in @(Get-CimInstance Win32_Process -Filter $filter -ErrorAction SilentlyContinue)) {
            $command = if ($p.CommandLine) { $p.CommandLine -replace '/', '\' } else { $null }
            $inCommand = $command -and $command.IndexOf($wanted, [StringComparison]::OrdinalIgnoreCase) -ge 0
            if ((Test-UnderPath $p.ExecutablePath $installDir) -or $inCommand) { $found += $p }
        }
        return $found
    }

    # The workspace a process was started on, from its -data argument, or an empty string.
    function Get-ProcessWorkspace($process) {
        $m = [regex]::Match([string]$process.CommandLine, '-data\s+("([^"]*)"|(\S+))')
        if (-not $m.Success) { return '' }
        if ($m.Groups[2].Success) { return $m.Groups[2].Value }
        return $m.Groups[3].Value
    }

    # A director writes into the area its installation loads. Every other installation the report
    # names as loading that area reads the same profile - it records nothing there of its own, so
    # only the consumers list names it - and its running EDT holds this one as well: the entry
    # becomes 'running' and SharedWith names each such installation with its processes.
    function Set-SharedProfileHolder($plan, $consumers, [scriptblock]$processesOf) {
        foreach ($p in @($plan)) {
            if (-not $p.Active) { continue }
            foreach ($c in @($consumers)) {
                if ((Get-NormalPath $c.install) -eq (Get-NormalPath $p.Install)) { continue }
                if ((Get-NormalPath $c.loads) -ne $p.Active) { continue }
                $held = @(& $processesOf ([string]$c.install) | Where-Object { $_ })
                if ($held.Count -eq 0) { continue }
                $p.Status = 'running'
                $p.SharedWith += [PSCustomObject]@{ Install = [string]$c.install; Running = $held }
            }
        }
    }

    # The java.exe an installation's director runs on, and where that choice came from. The director
    # runs without a session, so there is no command line to take one from. The order is the ini of
    # the installation, the caller's -JavaExe, then JAVA_HOME, then the java on PATH. The source
    # travels with the path because the last of the four is the one worth naming before an install:
    # a JAVA_HOME of another version is a choice, a java found on PATH is a guess.
    function Get-InstallJavaExe([string]$installDir) {
        # The file on disk does not always follow the executable's name. Both names a 1C:EDT
        # launcher reads are tried, and the first with a -vm wins.
        foreach ($name in @('1cedt.ini', '1cedtc.ini')) {
            $ini = Join-Path $installDir $name
            if (-not (Test-Path -LiteralPath $ini)) { continue }
            $lines = @(Get-Content -LiteralPath $ini)
            for ($i = 0; $i -lt $lines.Count - 1; $i++) {
                if ($lines[$i].Trim() -ne '-vm') { continue }
                $value = $lines[$i + 1].Trim()
                $console = $value -replace 'javaw\.exe$', 'java.exe'
                if (Test-Path -LiteralPath $console) {
                    return [PSCustomObject]@{ Path = $console; Source = "-vm in $ini" }
                }
                if (Test-Path -LiteralPath $value) {
                    return [PSCustomObject]@{ Path = $value; Source = "-vm in $ini" }
                }
                break
            }
        }
        if ($JavaExe) { return [PSCustomObject]@{ Path = $JavaExe; Source = '-JavaExe' } }
        if ($env:JAVA_HOME) {
            $fromHome = Join-Path $env:JAVA_HOME 'bin\java.exe'
            if (Test-Path -LiteralPath $fromHome) {
                return [PSCustomObject]@{ Path = $fromHome; Source = 'JAVA_HOME' }
            }
        }
        return [PSCustomObject]@{ Path = $null; Source = 'PATH' }
    }

    # The version of EDT an installation carries, for the table.
    function Get-InstallProductVersion([string]$installDir) {
        $ini = Join-Path $installDir 'configuration\config.ini'
        if (-not (Test-Path -LiteralPath $ini)) { return $null }
        foreach ($line in (Get-Content -LiteralPath $ini)) {
            $m = [regex]::Match($line, '^(?:product\.version|eclipse\.buildId)=(.+)$')
            if ($m.Success) { return $m.Groups[1].Value.Trim() }
        }
        return $null
    }

    # One line per installation, the same shape before and after the run.
    function Write-PlanLine($p) {
        Write-Note ("  {0}  {1} -> {2}  {3}  [{4}]" -f $p.Install, $p.Before, $p.After, $p.Edt, $p.Status)
    }

    $reportPath = Join-Path $PSScriptRoot 'report-plugin-jars.py'
    if (-not (Test-Path -LiteralPath $reportPath)) {
        Write-Err2 "Installation report not found: $reportPath"
        exit 2
    }
    $python = Resolve-PythonExe $PythonExe
    if (-not $python) {
        Write-Err2 "No Python interpreter found (tried python and python3). Pass -PythonExe <path>."
        exit 2
    }
    if (-not $repoVersion) {
        Write-Err2 "No $BundleSymbolicName jar in $RepoPath - nothing to install."
        exit 2
    }
    if ($JavaExe -and -not (Test-Path -LiteralPath $JavaExe)) {
        Write-Err2 "-JavaExe not found: $JavaExe"
        exit 2
    }

    Write-Step "Repository: $repoVersion ($sourceLabel)"
    $report = Get-InstallationReport $python $reportPath $BundleSymbolicName @() $FeatureIU
    if (-not $report) { exit 2 }

    # A record belonging to no installation here is a build this run would leave alone, and a
    # bundles.info that could not be read is a build the report is guessing about. Either one stops
    # the run before anything is installed: installing past them would end in a report of success
    # over a file the report never read.
    $orphans = @($report.unclaimed)
    $unreadable = @($report.unreadable)
    if ($orphans.Count -gt 0 -or $unreadable.Count -gt 0) {
        if ($orphans.Count -gt 0) {
            Write-Err2 "$($orphans.Count) bundles.info record $BundleSymbolicName for an installation that is not here:"
            foreach ($orphan in $orphans) {
                Write-Note ("  {0} = {1}" -f $orphan.bundlesInfo, (@($orphan.versions) -join ', '))
            }
        }
        if ($unreadable.Count -gt 0) {
            Write-Err2 "$($unreadable.Count) bundles.info could not be read:"
            foreach ($entry in $unreadable) {
                Write-Note ("  {0}: {1}" -f $entry.bundlesInfo, $entry.reason)
            }
        }
        Write-Step "Nothing was installed."
        exit 3
    }

    $entries = @($report.installations)
    if ($entries.Count -eq 0) {
        Write-Err2 "No installation records $BundleSymbolicName. Nothing to install into."
        exit 3
    }

    $plan = @()
    foreach ($entry in $entries) {
        $dir = [string]$entry.install
        $before = Get-RecordedVersion $entry.records
        $running = @(Get-InstallationProcess $dir)
        $status = 'install'
        if ($running.Count -gt 0) {
            $status = 'running'
        } elseif (-not $before) {
            # No record is marked active, so what this installation loads is not known and neither
            # is whether it needs the build. Nothing is written over an answer the report lacks.
            $status = 'no active record'
        } elseif ((Compare-P2Version $repoVersion $before) -lt 0) {
            if ($AllowDowngrade) { $status = 'downgrade-allowed' } else { $status = 'downgrade' }
        } elseif ((Compare-P2Version $repoVersion $before) -eq 0) {
            $status = 'current'
        }
        $java = Get-InstallJavaExe $dir
        $plan += [PSCustomObject]@{
            Install  = $dir
            Edt      = Get-InstallProductVersion $dir
            Before   = $before
            After    = $before
            AfterOform = $null
            Status   = $status
            Records  = @($entry.records)
            Running  = $running
            Java     = $java.Path
            JavaFrom = $java.Source
            Launch   = [string]$entry.launcher
            Selected = $false
            Active   = Get-ActiveArea $entry.records
            SharedWith = @()
            TargetInstalled = [bool]$before
        }
    }

    Set-SharedProfileHolder $plan @($report.consumers) { param($dir) Get-InstallationProcess $dir }

    Write-Step "Found $($plan.Count) installation(s) recording $BundleSymbolicName; repository has $repoVersion"
    foreach ($p in $plan) {
        Write-PlanLine $p
        foreach ($record in $p.Records) {
            Write-Note ("    {0} {1} {2} = {3}" -f ($record.kind + ':'),
                        $(if ($record.active) { '(active)' } else { '        ' }),
                        $record.bundlesInfo, (@($record.versions) -join ', '))
        }
        if ($p.Java) {
            Write-Note ("    java: {0}  ({1})" -f $p.Java, $p.JavaFrom)
        } else {
            Write-Note ("    java: none named by the installation; the director would take the one on PATH (-JavaExe <java.exe> says which)")
        }
    }

    # Which installations this run works on. -Every names all of them, -InstallationMatch names them
    # by a substring of the path, and with neither the table above is the whole answer.
    if ($Every) {
        $selected = @($plan)
    } elseif ($InstallationMatch.Count -gt 0) {
        $selected = @()
        $unmatched = @()
        foreach ($pattern in $InstallationMatch) {
            $hits = @($plan | Where-Object {
                $_.Install.IndexOf($pattern, [StringComparison]::OrdinalIgnoreCase) -ge 0 })
            if ($hits.Count -eq 0) { $unmatched += $pattern }
            $selected += $hits
        }
        $selected = @($selected | Sort-Object Install -Unique)
        if ($unmatched.Count -gt 0) {
            Write-Err2 "No installation matches: $($unmatched -join '; ')"
            Write-Step "Nothing was installed."
            exit 3
        }
    } else {
        Write-Step "Nothing was installed: -AllInstallations names the installations it found and installs into none of them."
        Write-Note "  -InstallationMatch <substring[;substring]>   the ones whose path contains a substring"
        Write-Note "  -Every                                       all of them"
        Write-Note "  Add -WhatIf to print what the director would run and install nothing."
        exit 3
    }
    foreach ($p in $selected) { $p.Selected = $true }

    # The private ordinary-forms feature still INSTALLED in the p2 profile of the area a
    # selected installation LOADS refuses the whole run BEFORE any director runs, in a dry
    # run too: a plan that cannot execute is a finding, not a plan. Installed means the exact
    # unit ids in the latest snapshot of that area's profile - a jar or directory under
    # plugins/ or features/ is a cache entry, not membership - and a profile that cannot be
    # read, or holds a record without a version, is refused rather than read as legacy-free.
    # Nothing is uninstalled automatically.
    $sharedDelivery = Test-VersionAtLeast $repoVersion $script:SharedDeliveryFloor
    foreach ($p in $selected) {
        if (-not $p.Active) { continue }   # refused below: no record the launcher loads
        $legacy = Get-LegacyOformVerdict $report $p.Active $repoVersion $FeatureIU
        if ($legacy.Refuse) {
            Write-ProfileRefusal $legacy "the installation $($p.Install)" $p.Active 'Nothing was installed here.'
            exit 3
        }
        if ($legacy.Units.Count -gt 0) {
            Write-LegacyOformRefusal $p.Active $legacy.Units
            exit 3
        }
        # The exact feature-group IU of the bound profile decides uninstall versus first
        # install from the shared delivery on; an older delivery keeps the decision its
        # bundle record gave above.
        if ($sharedDelivery) { $p.TargetInstalled = $legacy.TargetInstalled }
        if ($legacy.Drift.Count -gt 0) {
            Write-MembershipDrift $legacy.Drift "the installation $($p.Install)"
        }
    }

    # Each installation's own director: it installs into the profile that installation is
    # configured with, which for a read-only installation is the one in the user's home.
    $actions = @()
    foreach ($p in $plan) {
        if (-not $p.Selected) { continue }
        if ($p.Status -ne 'install' -and $p.Status -ne 'downgrade-allowed') { continue }
        $launcher = $p.Launch
        if (-not $launcher -or -not (Test-Path -LiteralPath $launcher)) {
            $launcher = Join-Path $p.Install '1cedtc.exe'
            if (-not (Test-Path -LiteralPath $launcher)) { $launcher = Join-Path $p.Install '1cedt.exe' }
        }
        $arguments = @()
        if ($p.Java) {
            $arguments += @('-vm', $p.Java)
        } else {
            Write-Warn2 "No java for $($p.Install): the director will use the one on PATH (-JavaExe <java.exe> says which)."
        }
        $arguments += @('-nosplash', '-application', 'org.eclipse.equinox.p2.director',
                        '-repository', $repoUrl)
        if (-not $SkipUninstall -and $p.TargetInstalled) { $arguments += @('-uninstallIU', $FeatureIU) }
        $arguments += @('-installIU', $FeatureIU, '-profileProperties', 'org.eclipse.update.reconcile=true')
        $actions += [PSCustomObject]@{ Install = $p.Install; Launcher = $launcher; Arguments = $arguments }
    }

    $running = @($plan | Where-Object { $_.Selected -and $_.Status -eq 'running' })
    $refused = @($plan | Where-Object { $_.Selected -and $_.Status -eq 'downgrade' })
    $unread = @($plan | Where-Object { $_.Selected -and $_.Status -eq 'no active record' })

    if ($WhatIf) {
        Write-Step "-WhatIf: nothing was downloaded, installed or otherwise changed."
        if ($actions.Count -eq 0) {
            Write-Note "  No director would run: every installation named already records $repoVersion."
            Write-Note "  The run reads the versions back and confirms both bundles of a shared delivery."
        } else {
            Write-Note "  The director would run:"
            foreach ($a in $actions) {
                Write-Note "    $($a.Launcher)"
                Write-Note "      $($a.Arguments -join ' ')"
            }
        }
    }

    if ($running.Count -gt 0) {
        Write-Err2 "$($running.Count) installation(s) have a running 1C:EDT: close it and re-run. No process is closed or killed here."
        foreach ($p in $running) {
            $holders = @($p) + @($p.SharedWith)
            foreach ($q in @($p.SharedWith)) {
                Write-Note "  $($p.Install) loads the same profile as $($q.Install): $($p.Active)"
            }
            foreach ($holder in $holders) {
                foreach ($process in @($holder.Running)) {
                    $workspace = Get-ProcessWorkspace $process
                    $on = if ($workspace) { "  workspace $workspace" } else { '' }
                    Write-Note "  PID $($process.ProcessId) $($process.Name)  [$($holder.Install)]$on"
                }
            }
        }
    }
    if ($refused.Count -gt 0) {
        Write-Err2 "$($refused.Count) installation(s) carry a higher version than $repoVersion. Re-run with -AllowDowngrade to replace it."
        foreach ($p in $refused) { Write-Note "  $($p.Install) is at $($p.Before)" }
    }
    if ($unread.Count -gt 0) {
        Write-Err2 "$($unread.Count) installation(s) have no record the report marks as the one they load:"
        foreach ($p in $unread) { Write-Note "  $($p.Install)" }
    }
    if ($running.Count -gt 0 -or $refused.Count -gt 0 -or $unread.Count -gt 0) {
        Write-Step "Nothing was installed."
        exit 3
    }
    if ($WhatIf) { exit 0 }

    # Even with no director to run, an installation already at the server version is
    # confirmed, not assumed: the readback below decides, and a shared delivery that holds
    # only the server bundle there is half a delivery rather than success.
    $failed = @()
    foreach ($a in $actions) {
        Write-Step "Installing into $($a.Install)"
        $directorArgs = $a.Arguments
        Write-Note "  $($a.Launcher) $($directorArgs -join ' ')"
        $code = 1
        try {
            $output = & $a.Launcher @directorArgs 2>&1
            $code = $LASTEXITCODE
            $output | ForEach-Object { Write-Note "  | $_" }
        } catch {
            Write-Err2 "The director did not run: $($_.Exception.Message)"
        }
        if ($code -ne 0) {
            Write-Err2 "The director failed (exit $code) for $($a.Install)."
            $failed += $a.Install
        }
    }

    Write-Step "Reading the versions back from bundles.info..."
    $after = Get-InstallationReport $python $reportPath $BundleSymbolicName @() $FeatureIU
    if (-not $after) {
        Write-Err2 "The installation report failed after the install, so the versions are not confirmed."
        exit 6
    }
    $afterOform = $null
    if ($sharedDelivery) {
        $afterOform = Get-InstallationReport $python $reportPath $script:OformBundle @() $FeatureIU
        if (-not $afterOform) {
            Write-Err2 "The installation report failed for $script:OformBundle, so the delivery is not confirmed."
            exit 6
        }
    }
    foreach ($p in $plan) {
        $p.After = Get-ReportedVersion $after $p.Install
        if ($sharedDelivery) { $p.AfterOform = Get-ReportedVersion $afterOform $p.Install }
        if (-not $p.Selected) { continue }
        # Every SELECTED installation is confirmed, an installation the director was not run
        # for included: one already at the server version and missing the second bundle is
        # half a delivery, and the versions effectively recorded - the highest in the area it
        # loads - are what confirm, not membership in the list of versions found. The feature
        # group has to be in the p2 profile AT the installed version: one left at the old
        # version is present and is not this delivery. A public bundle mismatch that remains
        # after the install is reported with its versions; it confirms nothing either way.
        $afterTarget = Get-ReportedFeatureGroupInstalled $after $p.Active $FeatureIU $repoVersion
        $remainingDrift = Get-AreaMembershipDrift (Get-AreaP2Status $after $p.Active)
        if ($remainingDrift.Count -gt 0) {
            Write-MembershipDrift $remainingDrift "the installation $($p.Install), after the install"
        }
        $confirmed = if ($sharedDelivery) {
            Test-SharedDeliveryConfirmed $p.After $p.AfterOform $repoVersion ([bool]$afterTarget)
        } else {
            ($p.After -eq $repoVersion) -and ($afterTarget -eq $true)
        }
        if ($p.Status -eq 'install' -or $p.Status -eq 'downgrade-allowed') {
            if ($confirmed) { $p.Status = 'updated' } else { $p.Status = 'NOT CONFIRMED' }
        } elseif (-not $confirmed) {
            $p.Status = 'NOT CONFIRMED'
        }
    }

    Write-Step "Installation - version before - version after"
    foreach ($p in $plan) { Write-PlanLine $p }

    $unconfirmed = @($plan | Where-Object { $_.Status -eq 'NOT CONFIRMED' })
    if ($failed.Count -gt 0) {
        Write-Err2 "The director failed for: $($failed -join '; ')"
        exit 5
    }
    if ($unconfirmed.Count -gt 0) {
        Write-Err2 "The version was not confirmed in: $(@($unconfirmed | ForEach-Object { $_.Install }) -join '; ')"
        foreach ($p in $unconfirmed) {
            if ($sharedDelivery) {
                Write-Note ("  {0}: server {1}, {2} {3} - a delivery from {4} on installs both at {5}" -f `
                    $p.Install, $p.After, $script:OformBundle, $p.AfterOform, $script:SharedDeliveryFloor, $repoVersion)
            } else {
                Write-Note ("  {0}: {1}" -f $p.Install, $p.After)
            }
        }
        exit 6
    }
    Write-Step "Every installation named carries $repoVersion."
    exit 0
}

# ---------------------------------------------------------------------------
# 1. Locate the single target 1cedt.exe (dev workspace), capture relaunch info
# ---------------------------------------------------------------------------
$allEdt = @(Get-CimInstance Win32_Process -Filter "Name='1cedt.exe'" -ErrorAction SilentlyContinue)
# Match the -data argument VALUE only (quoted or unquoted), not the whole command
# line, so a token that happens to appear in another arg (e.g. a -vm path) can never
# select the wrong session.
$targets = @($allEdt | Where-Object {
    $cl = $_.CommandLine
    if (-not $cl) { return $false }
    $m = [regex]::Match($cl, '-data\s+("([^"]*)"|(\S+))')
    if (-not $m.Success) { return $false }
    $dataVal = if ($m.Groups[2].Success) { $m.Groups[2].Value } else { $m.Groups[3].Value }
    $dataVal -like "*$WorkspaceMatch*"
})

if ($targets.Count -eq 0) {
    $what = if ($WorkspaceMatch) { "whose -data matches '$WorkspaceMatch'" } else { "with a -data workspace" }
    Write-Err2 "No running 1cedt.exe $what. Open the target workspace first."
    if ($allEdt.Count -gt 0) {
        Write-Note "Running EDT sessions (left untouched):"
        $allEdt | ForEach-Object { Write-Note "  PID $($_.ProcessId): $($_.CommandLine)" }
    }
    exit 3
}
if ($targets.Count -gt 1) {
    Write-Err2 "Ambiguous: $($targets.Count) running sessions qualify. Pass -WorkspaceMatch <substring> to pick one."
    $targets | ForEach-Object { Write-Note "  PID $($_.ProcessId): $($_.CommandLine)" }
    exit 3
}

$target = $targets[0]
$targetPid = [int]$target.ProcessId
$cmdLine = $target.CommandLine
$exePath = (Get-Process -Id $targetPid).Path
if (-not $exePath) { $exePath = $target.ExecutablePath }

# argument tail = command line minus the leading (quoted) exe token
if ($cmdLine.StartsWith('"')) {
    $argTail = $cmdLine.Substring($cmdLine.IndexOf('"', 1) + 1).TrimStart()
} else {
    $sp = $cmdLine.IndexOf(' ')
    $argTail = if ($sp -ge 0) { $cmdLine.Substring($sp + 1).TrimStart() } else { '' }
}

$installDir = Split-Path -Parent $exePath
$cedtc = Join-Path $installDir '1cedtc.exe'      # console launcher for headless director
if (-not (Test-Path -LiteralPath $cedtc)) { $cedtc = $exePath }   # fall back to the GUI exe

# derive a console java.exe from the captured -vm (javaw.exe -> java.exe)
$javaExe = $null
$mVm = [regex]::Match($cmdLine, '-vm\s+"?([^"]+?java[w]?\.exe)"?')
if ($mVm.Success) {
    $cand = $mVm.Groups[1].Value -replace 'javaw\.exe$', 'java.exe'
    if (Test-Path -LiteralPath $cand) { $javaExe = $cand }
}

# Discover the configured MCP port from the target workspace's plugin prefs - the
# server binds the port set there, which need not be the 12250 default.
$mWs = [regex]::Match($cmdLine, '-data\s+("([^"]*)"|(\S+))')
$workspaceDir = if ($mWs.Groups[2].Success) { $mWs.Groups[2].Value } elseif ($mWs.Groups[3].Success) { $mWs.Groups[3].Value } else { $null }
if ($McpPort -le 0) {
    $McpPort = 12250
    if ($workspaceDir) {
        $prefs = Join-Path $workspaceDir '.metadata\.plugins\org.eclipse.core.runtime\.settings\ru.aiedt.mcp.server.prefs'
        if (Test-Path -LiteralPath $prefs) {
            $pl = Select-String -LiteralPath $prefs -Pattern '^mcpServerPort=(\d+)' | Select-Object -First 1
            if ($pl) { $McpPort = [int]$pl.Matches[0].Groups[1].Value.Trim() }   # .Trim(): prefs are CRLF
            else { Write-Warn2 "mcpServerPort not in prefs - using default 12250 (override with -McpPort)." }
        } else {
            Write-Warn2 "Workspace prefs not found ($prefs) - using default 12250 (override with -McpPort)."
        }
    }
}

Write-Step "Target session PID $targetPid"
Write-Note "  exe : $exePath"
Write-Note "  args: $argTail"
Write-Note "  director launcher: $cedtc"
if ($javaExe) { Write-Note "  director VM: $javaExe" }
Write-Note "  MCP port: $McpPort"

# A local build always carries 0.1.0.<timestamp>, whatever the released version
# is - the poms keep 0.1.0-SNAPSHOT and only the tag build rewrites it. So
# installing a local build over a release silently moves the session backwards,
# and the only visible sign is a plugin that lost the fixes it just shipped.
# Ask the running server what it is before closing it.
# What is in place now. The server answers with major.minor.micro and the disk
# carries the qualifier too, so the two are not interchangeable: take whichever
# is higher, and on a tie the qualified one, because only that can tell two
# builds of the same version apart.
$fromServer = Get-RunningPluginVersion $McpPort
$fromDisk = Get-InstalledPluginVersion $installDir
$currentVersion = $null
if ($fromServer -and $fromDisk) {
    $c = Compare-BundleVersion $fromDisk $fromServer
    $currentVersion = if ($c -gt 0) { $fromDisk } elseif ($c -lt 0) { $fromServer } else { $fromDisk }
} elseif ($fromServer) {
    $currentVersion = $fromServer
} else {
    $currentVersion = $fromDisk
}
if ($currentVersion) {
    Write-Note ("  installed: {0} (server: {1}, disk: {2})" -f $currentVersion,
        $(if ($fromServer) { $fromServer } else { 'no answer' }),
        $(if ($fromDisk) { $fromDisk } else { 'not found' }))
} else {
    Write-Note "  installed: nothing found - treating this as a first install"
}

# Refuses to move the session backwards, and switches auto to the release when the
# local build it picked turns out to be the older one - a stale target\ directory
# is the normal state after a release, and the default run must not die on it.
# Returns the repository to install from.
function Confirm-NotADowngrade {
    if (-not $script:repoVersion) {
        # content.jar is there but no bundle name parses. Nothing can be compared,
        # and a check that cannot run must not pass silently - that is how the
        # downgrade this exists to stop got through the first time.
        Write-Err2 "Cannot read a plugin version out of $script:RepoPath - refusing to install blind."
        if (-not $AllowDowngrade) {
            Write-Err2 "Pass -AllowDowngrade to install it anyway."
            exit 3
        }
        return
    }
    if (-not $currentVersion) { return }
    if ((Compare-BundleVersion $script:repoVersion $currentVersion) -ge 0) { return }
    if ($AllowDowngrade) {
        Write-Warn2 "$script:repoVersion is older than $currentVersion - proceeding, -AllowDowngrade was given."
        return
    }
    if ($Source -eq 'auto' -and $script:sourceLabel -like 'local build*') {
        Write-Warn2 "The local build $script:repoVersion is older than $currentVersion - switching to the release."
        $script:RepoPath = (Resolve-Path -LiteralPath (Get-ReleaseRepo $Repo $ReleaseTag)).Path
        $script:sourceLabel = "release $ReleaseTag (auto, local build was older)"
        $script:repoUrl = ([System.Uri]$script:RepoPath).AbsoluteUri
        # The release goes through the same validation the first repository did,
        # then through this same check - a fallback nobody re-checks is the one
        # that ships whatever it happens to contain.
        $info = Resolve-RepoBundle $script:RepoPath
        $script:builtJar = $info.Jar
        $script:repoVersion = $info.Version
        Write-Note "  now installing: $script:repoVersion from $script:RepoPath"
        Confirm-NotADowngrade
        return
    }
    Write-Err2 "$script:repoVersion is OLDER than the installed $currentVersion - refusing to downgrade."
    Write-Err2 "A local build is 0.1.0.<timestamp> regardless of the release it was cut from."
    Write-Err2 "Use -Source release for the published build, or -AllowDowngrade to install this one anyway."
    exit 3
}
Confirm-NotADowngrade

if (-not $repoVersion -or (Test-VersionAtLeast $repoVersion $script:SharedDeliveryFloor)) {
    # The private ordinary-forms feature still INSTALLED in the p2 profile of the area this
    # session's installation LOADS refuses the run BEFORE anything is closed or changed. The
    # installed state is read through the same discovery -AllInstallations reads - the report,
    # over this installation's directory beside the usual places, because the area a session
    # loads can be the shared profile in the user's home rather than anything beside the exe -
    # and it is the exact unit ids of the latest profile snapshot that decide, not any directory
    # of cached jars or features. An answer that discovery cannot give is a refusal, not an
    # empty finding: nothing here rules the feature out on the strength of a profile it did not
    # read.
    $reportPath = Join-Path $PSScriptRoot 'report-plugin-jars.py'
    $python = $null
    if (Test-Path -LiteralPath $reportPath) {
        $python = Resolve-PythonExe $PythonExe
    }
    $unverifiedWhy = $null
    $loadedArea = ''
    if (-not (Test-Path -LiteralPath $reportPath)) {
        $unverifiedWhy = "the installation report is not here: $reportPath"
    } elseif (-not $python) {
        $unverifiedWhy = "no Python interpreter found (tried python and python3; -PythonExe <path> names one)"
    } else {
        $legacyReport = Get-InstallationReport $python $reportPath $BundleSymbolicName @($installDir) $FeatureIU
        if (-not $legacyReport) {
            $unverifiedWhy = "the installation report failed"
        } else {
            $loadedArea = Get-LoadedAreaForInstall $legacyReport $installDir
            if (-not $loadedArea) {
                $unverifiedWhy = "the report names no area this installation loads"
            }
        }
    }
    if ($unverifiedWhy) {
        Write-Err2 "The installed profile of this installation cannot be read ($unverifiedWhy),"
        Write-Err2 "so the private ordinary-forms feature cannot be ruled out. Nothing was closed, removed or installed here."
        exit 3
    }
    $legacyVerdict = Get-LegacyOformVerdict $legacyReport $loadedArea $repoVersion $FeatureIU
    if ($legacyVerdict.Refuse) {
        Write-ProfileRefusal $legacyVerdict 'this installation' $loadedArea 'Nothing was closed, removed or installed here.'
        exit 3
    }
    if ($legacyVerdict.Units.Count -gt 0) {
        Write-LegacyOformRefusal $loadedArea $legacyVerdict.Units
        exit 3
    }
    $targetFeatureInstalled = $legacyVerdict.TargetInstalled
    if ($legacyVerdict.Drift.Count -gt 0) {
        Write-MembershipDrift $legacyVerdict.Drift 'this installation'
    }
} else {
    # Older public deliveries do not run legacy migration discovery. The bundle record still
    # distinguishes an existing install from a first install; post-install confirmation checks
    # exact feature-group IU membership for every version.
    $targetFeatureInstalled = [bool]$currentVersion
}

# ---------------------------------------------------------------------------
# 2. Graceful close ONLY this session (never force-kill)
# ---------------------------------------------------------------------------
# Preferred: ask the MCP server's own restart_edt tool to shut down. That is a
# PROGRAMMATIC workbench close - it does NOT raise the "Exit 1C:EDT?" confirmation
# that a window close (CloseMainWindow) does, which is what stalls an unattended
# run. Fall back to CloseMainWindow for older plugins without the tool. The body
# is piped to curl's standard input, so no temporary request file is needed.
Write-Step "Closing dev session gracefully (no force-kill)..."
$proc = Get-Process -Id $targetPid
$closed = $false

$curlExe = Join-Path $env:SystemRoot 'System32\curl.exe'
if (Test-Path -LiteralPath $curlExe) {
    Write-Note "Requesting programmatic shutdown via restart_edt (port $McpPort)..."
    $shutResp = '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"restart_edt","arguments":{"action":"shutdown","delayMs":500}}}' | & $curlExe -sS -m 15 -X POST "http://localhost:$McpPort/mcp" -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' --data-binary '@-' 2>&1
    if ("$shutResp" -match 'shutdown|"success"|EDT will') {
        Write-Note "  restart_edt accepted; waiting for exit..."
        if ($proc.WaitForExit($CloseTimeoutSec * 1000)) { $closed = $true }
    } else {
        Write-Note "  restart_edt unavailable/unconfirmed (older plugin or server down): $shutResp"
    }
} else {
    Write-Note "curl.exe not found - using window close."
}

if (-not $closed) {
    Write-Note "Falling back to window close (CloseMainWindow)..."
    try {
        $null = $proc.CloseMainWindow()
        if ($proc.WaitForExit($CloseTimeoutSec * 1000)) { $closed = $true }
    } catch {
        # The process may already be exiting/gone (e.g. restart_edt closed it but curl
        # timed out reading the SSE response). CloseMainWindow throws on an exited
        # process - that means it is no longer running, so treat it as closed.
        $closed = $true
    }
}

if (-not $closed) {
    Write-Err2 ("Session did not close within ${CloseTimeoutSec}s (an EDT exit-confirmation or " +
        "Save dialog may be open). Aborting WITHOUT killing. Resolve it in EDT, then re-run.")
    exit 4
}
Write-Note "Closed. Waiting for the OS to release file handles..."
Start-Sleep -Seconds 3

# ---------------------------------------------------------------------------
# 3. p2 director: install/update the feature from the local repo
# ---------------------------------------------------------------------------
# The feature is a p2 singleton - a plain -installIU of a new version conflicts with the
# already-installed one ("only one can be installed"). Uninstall + install the same IU in
# ONE director request = an atomic UPDATE (remove the old version, add the highest from the
# repo). This assumes a prior version is installed, which is the self-update premise.
$dirArgs = @(
    '-nosplash',
    '-application', 'org.eclipse.equinox.p2.director',
    '-repository', $repoUrl
)
if (-not $SkipUninstall -and $targetFeatureInstalled) { $dirArgs += @('-uninstallIU', $FeatureIU) }
$dirArgs += @(
    '-installIU', $FeatureIU,
    '-profileProperties', 'org.eclipse.update.reconcile=true'
)
# -vm must precede the application/other launcher args, otherwise the Equinox
# launcher ignores it and the director runs on whatever Java is on PATH.
if ($javaExe) { $dirArgs = @('-vm', $javaExe) + $dirArgs }

Write-Step "Running p2 director..."
Write-Note ("  {0} {1}" -f $cedtc, ($dirArgs -join ' '))
# $ErrorActionPreference is Stop for the whole script, so a launcher that throws
# rather than returning an exit code would end the run right here - with the IDE
# already closed and nothing to relaunch it. Failing the update is acceptable;
# leaving someone without an IDE is not.
$dirExit = 1
try {
    $dirOut = & $cedtc @dirArgs 2>&1
    $dirExit = $LASTEXITCODE
    $dirOut | ForEach-Object { Write-Note "  | $_" }
} catch {
    Write-Err2 "Director did not run: $($_.Exception.Message)"
}

$updateOk = ($dirExit -eq 0)
if ($updateOk) {
    Write-Step "Director OK (exit 0) - feature installed/updated."
} else {
    Write-Warn2 ("Director FAILED (exit $dirExit). The on-disk plugin is unchanged. " +
        "If this is a profile lock, another EDT session of this installation may be holding it. " +
        "Relaunching the dev session with the existing plugin so you are not left without an IDE.")
}

# A delivery from the shared floor on installs two bundles, so the session's installation
# is confirmed only when the area it loads effectively holds BOTH at the version just
# installed - read through the same report -AllInstallations reads after its installs, over
# THE AREA THE INSTALLATION LOADS (the one the legacy check read) and not over this
# installation's own records: an installation that loads another one's area through
# -configuration owns no record there and still runs what that area records. The plugins
# directory beside the exe is not that evidence either: the pool keeps every version ever
# downloaded, and the area a session loads can be the shared profile in the user's home, so
# the jars next to the exe say nothing about what this session runs. The version that
# confirms is the EFFECTIVE one - the highest recorded in the area - for both bundles: a
# matching version beside a newer one leaves the newer one as what runs. The feature group
# itself has to be in the p2 profile at the installed version, and a public bundle mismatch
# that remains after the install is reported rather than confirmed over.
$deliveryConfirmed = $true
if ($updateOk -and (Test-VersionAtLeast $repoVersion $script:SharedDeliveryFloor)) {
    $afterReport = Get-InstallationReport $python $reportPath $BundleSymbolicName @($installDir) $FeatureIU
    $afterOformReport = Get-InstallationReport $python $reportPath $script:OformBundle @($installDir) $FeatureIU
    $serverEffective = $null
    $oformEffective = $null
    if ($afterReport) {
        $serverEffective = Get-AreaVersion $afterReport $loadedArea
        $remainingDrift = Get-AreaMembershipDrift (Get-AreaP2Status $afterReport $loadedArea)
        if ($remainingDrift.Count -gt 0) { Write-MembershipDrift $remainingDrift 'this installation, after the install' }
    }
    if ($afterOformReport) { $oformEffective = Get-AreaVersion $afterOformReport $loadedArea }
    if (-not $afterReport -or -not $afterOformReport) {
        Write-Warn2 "The installation report failed, so the delivery is not confirmed for this installation."
        $deliveryConfirmed = $false
    } elseif (-not $serverEffective) {
        Write-Warn2 "The area this installation loads records no $BundleSymbolicName - the delivery is not confirmed here."
        $deliveryConfirmed = $false
    } elseif (-not (Test-SharedDeliveryConfirmed $serverEffective $oformEffective $repoVersion `
            (Get-ReportedFeatureGroupInstalled $afterReport $loadedArea $FeatureIU $repoVersion))) {
        Write-Err2 ("The area this installation loads holds {0} {1} and {2} {3} effectively - a delivery from {4} on installs both at {5}." -f `
            $BundleSymbolicName, $serverEffective, $script:OformBundle,
            $(if ($oformEffective) { $oformEffective } else { 'nothing' }),
            $script:SharedDeliveryFloor, $repoVersion)
        $deliveryConfirmed = $false
    }
}

# ---------------------------------------------------------------------------
# 4. Relaunch the dev session faithfully (verbatim argument tail)
# ---------------------------------------------------------------------------
if ($NoRestart) {
    Write-Step "Relaunch skipped (-NoRestart)."
    if (-not $updateOk) { exit 5 }
    if (-not $deliveryConfirmed) { exit 6 }
    exit 0
}
Write-Step "Relaunching dev session..."
# .NET Process.Start(file, args) forwards the argument string verbatim (no PS re-quoting).
try {
    $started = [System.Diagnostics.Process]::Start($exePath, $argTail)
    Write-Note "Started PID $($started.Id)."
} catch {
    Write-Err2 "Failed to relaunch EDT ($exePath): $_"
    exit 7
}

# ---------------------------------------------------------------------------
# 5. Wait for the MCP server to come back
# ---------------------------------------------------------------------------
Write-Step "Waiting for MCP /health on port $McpPort (up to ${HealthTimeoutSec}s)..."
$healthUrl = "http://localhost:$McpPort/health"
$deadline = (Get-Date).AddSeconds($HealthTimeoutSec)
$healthy = $false
while ((Get-Date) -lt $deadline) {
    $probe = Invoke-LocalHttp $healthUrl
    # Any HTTP answer, even 401 when bearer auth is on, means the listener is alive.
    # Only a connection failure keeps us waiting.
    if ($probe.Answered) { $healthy = $true; break }
    Start-Sleep -Seconds 3
}
if ($healthy) {
    # The listener is up; now wait for the workspace to finish indexing so a caller does not race the
    # initial build. Bounded by the same timeout - a stuck build must not hang the self-update forever.
    $phaseDeadline = (Get-Date).AddSeconds($HealthTimeoutSec)
    $phase = "unknown"
    $needsOrdinaryRuntime = Test-VersionAtLeast $repoVersion $script:SharedDeliveryFloor
    $ordinaryRegistered = -not $needsOrdinaryRuntime
    while ((Get-Date) -lt $phaseDeadline) {
        $r = Invoke-LocalHttp $healthUrl
        if ($r.Body) {
            $m = [regex]::Match($r.Body, '"phase"\s*:\s*"([^"]+)"')
            if ($m.Success) { $phase = $m.Groups[1].Value }
            if ($needsOrdinaryRuntime) { $ordinaryRegistered = Test-OrdinaryFormsRegistered $r.Body }
            if ($phase -eq "ready" -and $ordinaryRegistered) { break }
        }
        Start-Sleep -Seconds 3
    }
    if (-not $ordinaryRegistered) {
        Write-Err2 "The installed bundle pair is recorded, but /health did not confirm ordinaryFormsRegistered=true. Check the ordinary-forms bundle and its services; bearer-protected health requires authenticated runtime verification. Self-update is not confirmed."
        exit 6
    }
    if ($phase -eq "ready") {
        Write-Step "MCP server is UP and workspace is ready. Self-update complete."
    } else {
        Write-Warn2 "MCP server is UP but workspace phase is '$phase' after ${HealthTimeoutSec}s; proceeding."
    }
    if ($builtJar) { Write-Note "Loaded build target: $($builtJar.Name)" }
    if (-not $updateOk) { exit 5 }
    if (-not $deliveryConfirmed) { exit 6 }
    exit 0
} else {
    Write-Warn2 "MCP /health did not respond within ${HealthTimeoutSec}s. EDT may still be starting; check manually."
    exit 6
}
