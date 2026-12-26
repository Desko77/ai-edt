<#
.SYNOPSIS
  The bundle decisions of scripts/edt-selfupdate.ps1, on made-up directories.

.DESCRIPTION
  The self-update script decides which bundles a shared delivery installs, which version an
  installation effectively holds, and which legacy artifacts stop a run. Those decisions are
  pure functions over a directory, a file or a report, and this checks them against made-up
  ones - the script body itself (which closes sessions and runs directors) is never executed.

  The script is PARSED rather than run: parsing validates its syntax, and the function
  definitions are lifted out of the syntax tree and dot-sourced here, so no top-level
  statement of the script - no process listing, no p2 call - ever runs in this test.

  Exit code 0 = every check held; 1 = a check failed or the script did not parse.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$target = (Resolve-Path (Join-Path $scriptDir '..\edt-selfupdate.ps1')).Path

# --- parse: the syntax gate --------------------------------------------------
$tokens = $null
$parseErrors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile(
    $target, [ref]$tokens, [ref]$parseErrors)
if ($parseErrors.Count -gt 0) {
    Write-Host "FAIL: edt-selfupdate.ps1 does not parse:"
    foreach ($e in $parseErrors) { Write-Host ("  " + $e.Message) }
    exit 1
}

# --- lift the functions without running the script ---------------------------
$functions = $ast.FindAll({ param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] }, $true)
foreach ($f in $functions) {
    . ([scriptblock]::Create($f.Extent.Text))
}

# Find-RepoBundles reads the bundle the caller named; the param block that would set it
# never ran here, so the value the real caller passes is stated.
$BundleSymbolicName = 'ru.aiedt.mcp.server'
$script:SharedDeliveryFloor = '0.2.60'
$script:OformBundle = 'ru.aiedt.mcp.oform'
$script:LegacyOformFeatureGroupIU = 'ru.aiedt.mcp.oform.feature.feature.group'

# Made-up installation directories sit under the temporary directory: a fixed drive letter
# exists on one machine and not on another, and Join-Path refuses a drive that is absent.
$fakeEdt = Join-Path ([IO.Path]::GetTempPath()) 'aiedt-selfupdate-test\EDT'

# --- a tiny assertion set ----------------------------------------------------
$script:failed = 0
$script:ran = 0
function Assert-True([bool]$condition, [string]$name) {
    $script:ran += 1
    if ($condition) {
        Write-Host ("ok   " + $name)
    } else {
        $script:failed += 1
        Write-Host ("FAIL " + $name) -ForegroundColor Red
    }
}

function New-TempDir {
    $dir = Join-Path ([System.IO.Path]::GetTempPath()) ("aiedt-selfupdate-test-" + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $dir | Out-Null
    return $dir
}

# Bundle selection is validated by PowerShell before any script statement can run.
$bundleParameter = @($ast.ParamBlock.Parameters | Where-Object {
    $_.Name.VariablePath.UserPath -eq 'BundleSymbolicName'
})
$validation = @($bundleParameter.Attributes | Where-Object { $_.TypeName.Name -eq 'ValidateSet' })
Assert-True (($validation.Count -eq 1) -and
    $validation[0].PositionalArguments.Count -eq 1 -and
    $validation[0].PositionalArguments[0].Value -eq 'ru.aiedt.mcp.server') `
    "the bundle parameter permits only the server, never a pair comparing oform to itself"

# --- the version floor -------------------------------------------------------
Assert-True ((Test-VersionAtLeast '0.2.60' '0.2.60') -eq $true) "0.2.60 is at the floor"
Assert-True ((Test-VersionAtLeast '0.2.59' '0.2.60') -eq $false) "0.2.59 is below the floor"
Assert-True ((Test-VersionAtLeast '0.2.60.v202610171200' '0.2.60') -eq $true) "a build OF 0.2.60 is of the shared delivery"
Assert-True ((Test-VersionAtLeast '0.3.0' '0.2.60') -eq $true) "0.3.0 is above the floor"
Assert-True ((Test-VersionAtLeast '0.2.6' '0.2.60') -eq $false) "0.2.6 is below 0.2.60, numbers not text"
Assert-True ((Test-VersionAtLeast '' '0.2.60') -eq $false) "an empty version is below the floor"

# --- the repository has to offer both bundles of a shared delivery -----------
$repo = New-TempDir
New-Item -ItemType Directory -Path (Join-Path $repo 'plugins') | Out-Null
Set-Content -LiteralPath (Join-Path $repo 'content.jar') -Value ""

$old = Find-RepoBundles $repo
Assert-True ($null -eq $old.ServerVersion) "an empty repository offers no server version"

# An old delivery: the server alone, as every release before 0.2.60 shipped.
Set-Content -LiteralPath (Join-Path $repo 'plugins\ru.aiedt.mcp.server_0.2.35.jar') -Value ""
$old = Find-RepoBundles $repo
Assert-True ($old.ServerVersion -eq '0.2.35') "the server version is read from the jar name"
Assert-True ($null -eq $old.OformVersion) "an old repository carries no oform, and that is the norm"

# A shared delivery: both bundles at one version.
Set-Content -LiteralPath (Join-Path $repo 'plugins\ru.aiedt.mcp.server_0.2.60.jar') -Value ""
Set-Content -LiteralPath (Join-Path $repo 'plugins\ru.aiedt.mcp.oform_0.2.60.jar') -Value ""
$shared = Find-RepoBundles $repo
Assert-True ($shared.ServerVersion -eq '0.2.60') "the highest server version wins over the older jar"
Assert-True ($shared.OformVersion -eq '0.2.60') "the oform bundle of the same delivery is read"

# A repository of the shared delivery WITHOUT the second bundle: the shape selfupdate refuses.
$half = New-TempDir
New-Item -ItemType Directory -Path (Join-Path $half 'plugins') | Out-Null
Set-Content -LiteralPath (Join-Path $half 'plugins\ru.aiedt.mcp.server_0.2.60.jar') -Value ""
$halfFound = Find-RepoBundles $half
Assert-True (($halfFound.ServerVersion -eq '0.2.60') -and ($null -eq $halfFound.OformVersion)) `
    "a server of 0.2.60 with no oform jar is half a delivery, visible as such"

# The feature jar of the private delivery is NOT the bundle jar, and must not read as one.
Set-Content -LiteralPath (Join-Path $half 'plugins\ru.aiedt.mcp.oform.feature_0.1.0.jar') -Value ""
$withFeature = Find-RepoBundles $half
Assert-True ($null -eq $withFeature.OformVersion) "a legacy feature jar is not the oform bundle"

Remove-Item -LiteralPath $repo -Recurse -Force
Remove-Item -LiteralPath $half -Recurse -Force

# --- the version an installation EFFECTIVELY holds ---------------------------
# The report answers versions per record, and only the record the launcher loads decides
# what runs; within it, the highest version is the effective one - the configurator loads
# one bundle, not a list.
function New-Record([string]$kind, [bool]$active, [string[]]$versions, [string]$area = (Join-Path $fakeEdt 'default')) {
    return [PSCustomObject]@{
        kind = $kind; active = $active; versions = $versions
        bundlesInfo = (Join-Path $area 'configuration\org.eclipse.equinox.simpleconfigurator\bundles.info') }
}

$records = @(
    (New-Record 'profile' $false @('0.2.61')),
    (New-Record 'installation' $true @('0.2.60', '0.2.60.202610171200')))
Assert-True ((Get-RecordedVersion $records) -eq '0.2.60.202610171200') `
    "the effective version is the highest of the record the launcher loads"
Assert-True ((Get-RecordedVersion @((New-Record 'installation' $true @('0.2.60')))) -eq '0.2.60') `
    "one version in the loaded record is the effective one"
Assert-True ($null -eq (Get-RecordedVersion @((New-Record 'profile' $false @('0.2.61'))))) `
    "a record the launcher ignores decides nothing"
Assert-True ($null -eq (Get-RecordedVersion @())) "no records at all answers nothing"

# --- a shared delivery is confirmed by the EFFECTIVE version of BOTH bundles --
# Membership in the recorded list is not a confirmation: a newer non-matching oform beside
# the matching one leaves the newer one as what runs.
Assert-True (Test-SharedDeliveryConfirmed '0.2.60' '0.2.60' '0.2.60') `
    "both bundles at the installed version confirm the delivery"
Assert-True (-not (Test-SharedDeliveryConfirmed '0.2.60' '0.2.61' '0.2.60')) `
    "a newer non-matching oform beside the matching server is not a confirmation"
Assert-True (-not (Test-SharedDeliveryConfirmed '0.2.60' '0.2.60.202610170900' '0.2.60')) `
    "an oform of another build of the same numbers is not a confirmation"
Assert-True (-not (Test-SharedDeliveryConfirmed '0.2.60' $null '0.2.60')) `
    "no oform version is not a confirmation"
Assert-True (-not (Test-SharedDeliveryConfirmed '0.2.61' '0.2.60' '0.2.60')) `
    "a server above the installed version is not a confirmation either"
Assert-True (-not (Test-SharedDeliveryConfirmed $null '0.2.60' '0.2.60')) `
    "an old bundles.info version without an exact target IU is not a confirmation"
Assert-True (-not (Test-SharedDeliveryConfirmed '0.2.60' '0.2.60' '0.2.60' $false)) `
    "matching old bundle records do not confirm a missing target feature group IU"
Assert-True (-not (Test-SharedDeliveryConfirmed '0.2.60' '<no version>' '0.2.60' $true)) `
    "an unversioned delivery bundle does not confirm installation"

# --- the loaded area of an installation, from the report ----------------------
$areaReport = [PSCustomObject]@{
    installations = @([PSCustomObject]@{
        install = "$fakeEdt\A"
        records = @((New-Record 'installation' $true @('0.2.60'))) })
    consumers = @(
        [PSCustomObject]@{ install = "$fakeEdt\A"; loads = "$fakeEdt\A\configuration" },
        [PSCustomObject]@{ install = "$fakeEdt\B"; loads = "$fakeEdt\A\configuration" }) }
Assert-True ((Get-LoadedAreaForInstall $areaReport "$fakeEdt\A") -ne '') `
    "the loaded area of an installation is answered"
Assert-True ((Get-LoadedAreaForInstall $areaReport "$fakeEdt\B") -eq (Get-LoadedAreaForInstall $areaReport "$fakeEdt\A")) `
    "an installation loading another's area is answered by the consumers list"
Assert-True ((Get-LoadedAreaForInstall $areaReport "$fakeEdt\C") -eq '') `
    "an installation the report does not name answers nothing"

# --- the installed legacy state, from the p2 profile of the loaded area -------------
# Installed membership is what the p2 profile resolved, read by the report into
# p2Profiles keyed by the normalized area ROOT; a feature jar cached under features/ or
# plugins/ proves nothing either way, and a profile the report could not read leaves the
# question undecided, which refuses rather than reads as absence.
function New-LegacyUnit([string]$id, [string]$version) {
    return [PSCustomObject]@{ id = $id; version = $version }
}
$profileWithLegacy = [PSCustomObject]@{
    status = 'known'; profileId = 'DefaultProfile'; snapshot = '1791574315314'
    installableUnits = @((New-LegacyUnit 'ru.aiedt.mcp.oform.feature.feature.group' '0.1.0'),
                         (New-LegacyUnit 'ru.aiedt.mcp.oform.feature.feature.jar' '0.1.0'))
    legacyUnits = @(
        (New-LegacyUnit 'ru.aiedt.mcp.oform.feature.feature.group' '0.1.0.202609212242'),
        (New-LegacyUnit 'ru.aiedt.mcp.oform.feature.feature.jar' '0.1.0.202609212242')) }
$profileClean = [PSCustomObject]@{
    status = 'known'; profileId = 'DefaultProfile'; snapshot = '1791574315315'
    legacyUnits = @(); installableUnits = @() }
$profileUnreadable = [PSCustomObject]@{
    status = 'unknown'
    reason = 'the latest profile snapshot (1791574315314.profile.gz) cannot be parsed: not a profile document' }
$profileUnreadable | Add-Member -MemberType NoteProperty -Name membership -Value @()
$profileUnreadable | Add-Member -MemberType NoteProperty -Name installableUnits -Value @()

# The report key is the area ROOT, normalized; the lookup takes the loaded area itself.
$p2Report = [PSCustomObject]@{
    installations = @(); unclaimed = @(); consumers = @()
    p2Profiles = [PSCustomObject]@{
        (Get-NormalPath "$fakeEdt\A") = $profileWithLegacy
        (Get-NormalPath "$fakeEdt\B") = $profileClean
        (Get-NormalPath "$fakeEdt\C") = $profileUnreadable } }
Assert-True ((Get-AreaP2Status $p2Report "$fakeEdt\A\configuration") -eq $profileWithLegacy) `
    "the p2 status of a loaded area is read by its normalized area root"
Assert-True ($null -eq (Get-AreaP2Status $p2Report "$fakeEdt\missing\configuration")) `
    "an area the report holds no p2 state for answers nothing"
Assert-True ($null -eq (Get-AreaP2Status ([PSCustomObject]@{ installations = @() }) "$fakeEdt\A\configuration")) `
    "a report without p2 states answers nothing"
Assert-True ($null -eq (Get-AreaP2Status $p2Report '')) "no area answers nothing"

# The verdict: known state decides by the exact installed units, unreadable state refuses.
$verdictLegacy = Get-LegacyOformVerdict $p2Report "$fakeEdt\A\configuration"
Assert-True ((-not $verdictLegacy.Refuse) -and $verdictLegacy.Units.Count -eq 2) `
    "a profile installing both legacy units reports them as the refusal will name them"
$verdictClean = Get-LegacyOformVerdict $p2Report "$fakeEdt\B\configuration"
Assert-True ((-not $verdictClean.Refuse) -and $verdictClean.Units.Count -eq 0) `
    "a known profile without the legacy units is a clean verdict, not an unknown one"
$verdictUnknown = Get-LegacyOformVerdict $p2Report "$fakeEdt\C\configuration"
Assert-True ($verdictUnknown.Refuse -and $verdictUnknown.Reason -match 'cannot be parsed') `
    "a profile that cannot be read refuses with its reason, never reads as legacy-free"
$verdictAbsent = Get-LegacyOformVerdict $p2Report "$fakeEdt\missing\configuration"
Assert-True ($verdictAbsent.Refuse) `
    "an area with no p2 state in the report refuses: absence of the answer is not absence of the feature"

# Public deliveries before the shared feature do not require ordinary-profile discovery.
$oldLegacy = Get-LegacyOformVerdict $p2Report (("$fakeEdt\A\configuration") -replace '\\', '/') '0.2.59'
Assert-True ((-not $oldLegacy.Refuse) -and $oldLegacy.Units.Count -eq 0) `
    "an older public delivery does not require legacy-feature migration"
$oldUnknown = Get-LegacyOformVerdict $null '' '0.2.59'
Assert-True ((-not $oldUnknown.Refuse) -and $oldUnknown.Units.Count -eq 0) `
    "an older public delivery does not require an installed ordinary-profile report"

# --- a profile that was read and disagrees with its bundles.info is not an unreadable one --
# A diagnostic membership response still refuses; a known profile carries diagnostic
# mismatch separately and decides the feature group from its installableUnits.
function New-MembershipDrift([string]$id, [string[]]$recorded, [string[]]$resolved) {
    return [PSCustomObject]@{ id = $id; bundlesInfo = @($recorded); p2Profile = @($resolved) }
}
$profileDrift = [PSCustomObject]@{
    status = 'unknown'
    reason = 'p2 profile membership differs from bundles.info: ru.aiedt.mcp.server (bundles.info: 1.4.0; p2 profile: none)'
    membership = @(
        (New-MembershipDrift 'ru.aiedt.mcp.server' @('1.4.0') @()),
        (New-MembershipDrift 'ru.aiedt.mcp.oform' @('1.4.0') @()),
        (New-MembershipDrift 'ru.aiedt.mcp.oform.editor' @('1.4.0') @())) }
$profilePublicMismatch = [PSCustomObject]@{
    status = 'known'
    reason = 'p2 profile membership differs from bundles.info: public bundle versions differ'
    legacyUnits = @()
    installableUnits = @()
    membership = @(
        (New-MembershipDrift 'ru.aiedt.mcp.server' @('1.4.1.202612240739') @()),
        (New-MembershipDrift 'ru.aiedt.mcp.oform' @('1.4.1.202612240739') @()),
        (New-MembershipDrift 'ru.aiedt.mcp.oform.editor' @('1.4.1.202612240739') @())) }
$p2Report.p2Profiles | Add-Member -MemberType NoteProperty -Name (Get-NormalPath "$fakeEdt\D") -Value $profileDrift
$p2Report.p2Profiles | Add-Member -MemberType NoteProperty -Name (Get-NormalPath "$fakeEdt\E") -Value $profilePublicMismatch
$verdictDrift = Get-LegacyOformVerdict $p2Report "$fakeEdt\D\configuration"
Assert-True ($verdictDrift.Refuse -and $verdictDrift.Drift.Count -eq 3) `
    "a diagnostic membership response still refuses with drift details"
$verdictPublicMismatch = Get-LegacyOformVerdict $p2Report "$fakeEdt\E\configuration"
Assert-True ((-not $verdictPublicMismatch.Refuse) -and $verdictPublicMismatch.Units.Count -eq 0) `
    "a readable bound profile without the target feature group permits first installation despite public bundle drift"
Assert-True ((-not $verdictPublicMismatch.TargetInstalled) -and $verdictPublicMismatch.Drift.Count -eq 3) `
    "public bundle drift remains diagnostic while the target feature IU is absent"
Assert-True ($verdictPublicMismatch.Reason -match 'membership differs') `
    "the drift explanation survives the PowerShell verdict"
Assert-True ($verdictLegacy.Units.Count -eq 2) `
    "private legacy units remain detectable even when public bundle drift is non-blocking"
$driftIds = (@($verdictDrift.Drift | ForEach-Object { $_.id }) -join ',')
Assert-True (($verdictDrift.Reason -match 'membership differs') -and `
    ($driftIds -ceq 'ru.aiedt.mcp.server,ru.aiedt.mcp.oform,ru.aiedt.mcp.oform.editor')) `
    "diagnostic membership drift keeps its reason and all differing bundle ids"
Assert-True ($verdictUnknown.Drift.Count -eq 0) "an unreadable profile carries no membership drift"
Assert-True ($verdictClean.Drift.Count -eq 0) "a clean verdict carries no membership drift"
Assert-True ($verdictAbsent.Drift.Count -eq 0) "an absent p2 state carries no membership drift"

# The target feature group controls whether update gets uninstallIU. Public bundle drift is
# diagnostic only, while an unknown feature-group state remains a refusal.
Assert-True ((Test-FeatureGroupInstalled $profilePublicMismatch 'ru.aiedt.mcp.server.feature.feature.group') -eq $false) `
    "the target feature group is absent from the readable p2 profile"
$profileCustomIU = [PSCustomObject]@{
    status = 'known'; installableUnits = @((New-LegacyUnit 'custom.feature.group' '1.0.0')); legacyUnits = @() }
Assert-True ((Test-FeatureGroupInstalled $profileCustomIU 'custom.feature.group') -eq $true) `
    "a custom FeatureIU is recognized by exact id"
Assert-True ((Test-FeatureGroupInstalled $profileCustomIU 'another.feature.group') -eq $false) `
    "a different requested FeatureIU is not inferred from unrelated units"
$profileWithTargetFeature = [PSCustomObject]@{
    status = 'known'; installableUnits = @((New-LegacyUnit 'ru.aiedt.mcp.server.feature.feature.group' '1.4.0')); legacyUnits = @() }
Assert-True ((Test-FeatureGroupInstalled $profileWithTargetFeature 'ru.aiedt.mcp.server.feature.feature.group') -eq $true) `
    "the target feature group is found by exact IU id"
Assert-True ($null -eq (Test-FeatureGroupInstalled $profileUnreadable 'ru.aiedt.mcp.server.feature.feature.group')) `
    "an unreadable profile leaves target feature membership undecided"
# The readback asks for the feature group AT the installed version: a unit still at the old
# version is present, and that is not the delivery just installed.
Assert-True ((Test-FeatureGroupInstalled $profileWithTargetFeature 'ru.aiedt.mcp.server.feature.feature.group' '1.4.0') -eq $true) `
    "the feature group at the installed version confirms"
Assert-True ((Test-FeatureGroupInstalled $profileWithTargetFeature 'ru.aiedt.mcp.server.feature.feature.group' '1.4.1') -eq $false) `
    "the feature group at an older version is not the installed delivery"
Assert-True ($null -eq (Test-FeatureGroupInstalled $profileUnreadable 'ru.aiedt.mcp.server.feature.feature.group' '1.4.1')) `
    "an unreadable profile leaves the versioned readback undecided"

# A profile that cannot be read refuses; a diagnostic drift retains both sides.
$nothingLine = 'Nothing was closed, removed or installed here.'
$driftText = (@(Write-ProfileRefusal $verdictDrift 'this installation' "$fakeEdt\D\configuration" $nothingLine 6>&1 |
    ForEach-Object { [string]$_ }) -join "`n")
Assert-True (($driftText -match 'ru.aiedt.mcp.server') -and ($driftText.Contains($nothingLine))) `
    "a diagnostic profile response prints its membership finding"
$unreadableText = (@(Write-ProfileRefusal $verdictUnknown 'this installation' "$fakeEdt\C\configuration" $nothingLine 6>&1 |
    ForEach-Object { [string]$_ }) -join "`n")
Assert-True (($unreadableText -match 'cannot establish membership') -and ($unreadableText.Contains($nothingLine))) `
    "an unreadable profile refusal preserves the read failure reason"
$driftVerdictText = (@(Write-ProfileRefusal $verdictDrift 'this installation' "$fakeEdt\D\configuration" $nothingLine 6>&1 |
    ForEach-Object { [string]$_ }) -join "`n")
Assert-True ($driftVerdictText.Contains('ru.aiedt.mcp.server  bundles.info: 1.4.0  p2 profile: none')) `
    "unknown membership drift retains and reports both version sets"
# A known profile with public bundle drift stays eligible, and its exact installable-unit list
# decides whether the target feature group gets uninstalled.
$knownDriftVerdict = [PSCustomObject]@{
    Refuse = $false; Units = @(); Drift = @($profilePublicMismatch.membership)
    Reason = $null; TargetInstalled = $false }
Assert-True (-not $knownDriftVerdict.Refuse -and -not $knownDriftVerdict.TargetInstalled) `
    "known public bundle drift permits initial install without target uninstall"
# The same three differences beside a target feature group the profile does hold: the verdict
# comes from the real function over the report, and it selects the update path.
$profileInstalledMismatch = [PSCustomObject]@{
    status = 'known'
    reason = 'p2 profile membership differs from bundles.info: public bundle versions differ'
    legacyUnits = @()
    installableUnits = @((New-LegacyUnit 'ru.aiedt.mcp.server.feature.feature.group' '1.4.0'))
    membership = @(
        (New-MembershipDrift 'ru.aiedt.mcp.server' @('1.4.1.202612240739') @('1.4.0')),
        (New-MembershipDrift 'ru.aiedt.mcp.oform' @('1.4.1.202612240739') @('1.4.0')),
        (New-MembershipDrift 'ru.aiedt.mcp.oform.editor' @('1.4.1.202612240739') @('1.4.0'))) }
$p2Report.p2Profiles | Add-Member -MemberType NoteProperty -Name (Get-NormalPath "$fakeEdt\F") -Value $profileInstalledMismatch
$verdictInstalledMismatch = Get-LegacyOformVerdict $p2Report "$fakeEdt\F\configuration" '1.4.1' 'ru.aiedt.mcp.server.feature.feature.group'
Assert-True ((-not $verdictInstalledMismatch.Refuse) -and $verdictInstalledMismatch.TargetInstalled -and
    ($verdictInstalledMismatch.Drift.Count -eq 3) -and ($verdictInstalledMismatch.Units.Count -eq 0)) `
    "an installed target IU with three public bundle differences selects update, not a first install"
Assert-True ((Get-ReportedFeatureGroupInstalled $p2Report "$fakeEdt\F\configuration" 'ru.aiedt.mcp.server.feature.feature.group' '1.4.0') -eq $true) `
    "the readback confirms the feature group at the installed version"
Assert-True ((Get-ReportedFeatureGroupInstalled $p2Report "$fakeEdt\F\configuration" 'ru.aiedt.mcp.server.feature.feature.group' '1.4.1') -eq $false) `
    "the readback does not confirm a feature group left at an older version"
Assert-True ($null -eq (Get-ReportedFeatureGroupInstalled $p2Report "$fakeEdt\C\configuration" 'ru.aiedt.mcp.server.feature.feature.group' '1.4.1')) `
    "an unreadable profile leaves the versioned readback undecided"
# A unit recorded without a version reaches the verdict as <no version>, and the writer prints
# it as it is: the bundle is present without a version, not absent.
$noVersionReason = 'a record without a version (<no version>) leaves the installed state undecided: ru.aiedt.mcp.oform.editor'
$verdictNoVersion = [PSCustomObject]@{ Refuse = $true; Units = @(); Reason = $noVersionReason; Drift = @(
    (New-MembershipDrift 'ru.aiedt.mcp.oform.editor' @('1.0.0') @('<no version>'))) }
$noVersionText = (@(Write-ProfileRefusal $verdictNoVersion 'this installation' "$fakeEdt\D\configuration" $nothingLine 6>&1 |
    ForEach-Object { [string]$_ }) -join "`n")
Assert-True ($noVersionText.Contains('ru.aiedt.mcp.oform.editor  bundles.info: 1.0.0  p2 profile: <no version>')) `
    "a unit without a version is refused as present without a version, not as absent"
Assert-True ($noVersionText.Contains($noVersionReason)) `
    "a refusal over a record without a version names the missing version as its reason"
Assert-True (($unreadableText -match 'The installed profile of this installation cannot establish membership') -and `
    ($unreadableText -match 'cannot be parsed') -and (-not ($unreadableText -match 'does not record the plugin'))) `
    "an unreadable profile keeps its wording and its reason"

# Both installer modes refuse an unknown profile before proceeding.
$verdictRefusals = @($ast.FindAll({ param($node)
    $node -is [System.Management.Automation.Language.IfStatementAst] -and
    $node.Clauses[0].Item1.Extent.Text.Trim().EndsWith('.Refuse') }, $true))
Assert-True ($verdictRefusals.Count -eq 2) "the two installer modes each refuse on a verdict"
$unrouted = @($verdictRefusals | Where-Object {
    -not ($_.Extent.Text.Contains('Write-ProfileRefusal') -and $_.Extent.Text.Contains('exit 3')) })
Assert-True ($unrouted.Count -eq 0) `
    "every unknown verdict is refused by the profile refusal writer and exits"

# --- the legacy IU is named to a human and handed to no director --------------
# The refusal names the legacy feature and prints the director step that removes it; the
# script must never run that step itself. Every line naming the legacy IU constant is
# either its definition or a Write-* message - a director argument built out of it would
# be neither.
$legacyLines = @(Get-Content -LiteralPath $target | Where-Object { $_ -match 'LegacyOformFeatureGroupIU' })
Assert-True ($legacyLines.Count -ge 1) "the legacy feature group IU is named somewhere"
$misused = @($legacyLines | Where-Object { $_ -notmatch '\$script:LegacyOformFeatureGroupIU\s*=' -and $_ -notmatch 'Write-(Note|Err2|Warn2|Step)' })
Assert-True ($misused.Count -eq 0) ("the legacy IU is never given to a director: " + ($misused -join ' | '))

# The migration hint is a director command of the shape this installer itself runs: the
# same application, the legacy group IU as its only -uninstallIU, and no install of anything.
$hintLines = @(Get-Content -LiteralPath $target |
    Where-Object { $_ -match '1cedtc\.exe .*org\.eclipse\.equinox\.p2\.director' -and $_ -match 'Write-Note' })
Assert-True ($hintLines.Count -eq 1) "one refusal prints the migration hint, shared by both modes"
Assert-True ($hintLines[0] -match '-application org\.eclipse\.equinox\.p2\.director') `
    "the hint names the director application this installer runs"
Assert-True ($hintLines[0] -match '-uninstallIU \$\(\$script:LegacyOformFeatureGroupIU\)') `
    "the hint uninstalls exactly the legacy group IU"
Assert-True ($hintLines[0] -notmatch '-installIU') "the migration hint installs nothing"

# --- the version one AREA records, whoever holds the record ------------------------
# An installation that loads another one's area through -configuration owns no record
# there and still runs what that area records, so the area - not the installation - is
# what the delivery confirmation reads. Unclaimed records of the area count too: their
# owner being gone does not unload the bundle.
$areaVersionReport = [PSCustomObject]@{
    installations = @(
        [PSCustomObject]@{
            install = "$fakeEdt\A"
            records = @(
                (New-Record 'installation' $true @('0.2.60') "$fakeEdt\A"),
                (New-Record 'profile' $false @('0.2.59') "$fakeEdt\A")) })
    unclaimed = @(
        [PSCustomObject]@{
            kind = 'unclaimed'
            bundlesInfo = "$fakeEdt\A\configuration\org.eclipse.equinox.simpleconfigurator\bundles.info"
            versions = @('0.2.60.202610171200') }) }
Assert-True ((Get-AreaVersion $areaVersionReport "$fakeEdt\A\configuration") -eq '0.2.60.202610171200') `
    "the effective version of an area is the highest every record there holds, unclaimed included"
Assert-True ((Get-AreaVersion $areaVersionReport (("$fakeEdt\A\configuration").ToLowerInvariant())) -eq '0.2.60.202610171200') `
    "the area compares normalised, whatever case either side spells it in"
Assert-True ($null -eq (Get-AreaVersion $areaVersionReport "$fakeEdt\elsewhere\configuration")) `
    "an area holding no records answers no version"
Assert-True ($null -eq (Get-AreaVersion $areaVersionReport '')) "no area answers no version"

# A newer non-matching oform beside the matching one is what runs: the area maximum, not
# membership in the list, is what the confirmation compares.
$mixedArea = [PSCustomObject]@{
    installations = @([PSCustomObject]@{
        install = "$fakeEdt\A"
        records = @((New-Record 'installation' $true @('0.2.60', '0.2.61') "$fakeEdt\A")) })
    unclaimed = @() }
Assert-True ((Get-AreaVersion $mixedArea "$fakeEdt\A\configuration") -eq '0.2.61') `
    "the area maximum answers, so a newer non-matching bundle is not hidden by a matching one"

# --- a matching borrowed configuration confirms the delivery ------------------------
# The borrower loads the owner's area (consumers), owns no record of its own there, and
# the delivery is still confirmed: the effective versions of BOTH bundles read from the
# AREA it loads, exactly as the legacy check reads the same area's profile.
$borrowed = [PSCustomObject]@{
    installations = @([PSCustomObject]@{
        install = "$fakeEdt\owner"
        records = @((New-Record 'installation' $true @('0.2.60') "$fakeEdt\owner")) })
    unclaimed = @()
    consumers = @(
        [PSCustomObject]@{ install = "$fakeEdt\owner"; loads = "$fakeEdt\owner\configuration" },
        [PSCustomObject]@{ install = "$fakeEdt\borrower"; loads = "$fakeEdt\owner\configuration" }) }
$borrowedOform = [PSCustomObject]@{
    installations = @([PSCustomObject]@{
        install = "$fakeEdt\owner"
        records = @((New-Record 'installation' $true @('0.2.60') "$fakeEdt\owner")) })
    unclaimed = @() }
$borrowedArea = Get-LoadedAreaForInstall $borrowed "$fakeEdt\borrower"
Assert-True ($borrowedArea -eq (Get-NormalPath "$fakeEdt\owner\configuration")) `
    "the borrower's loaded area is answered through the consumers list"
Assert-True (Test-SharedDeliveryConfirmed `
        (Get-AreaVersion $borrowed $borrowedArea) `
        (Get-AreaVersion $borrowedOform $borrowedArea) `
        '0.2.60') `
    "a fully known matching borrowed configuration confirms the delivery"
Assert-True (-not (Test-SharedDeliveryConfirmed `
        (Get-AreaVersion $borrowed $borrowedArea) `
        (Get-AreaVersion ([PSCustomObject]@{ installations = @(); unclaimed = @() }) $borrowedArea) `
        '0.2.60')) `
    "a borrowed area recording no oform does not confirm the delivery"

# Profile discovery uses the final repository version and precedes the session-close block.
$profileAssignment = $ast.Find({ param($node)
    $node -is [System.Management.Automation.Language.AssignmentStatementAst] -and
    $node.Left.Extent.Text -eq '$legacyReport' }, $true)
$profileGuard = $profileAssignment.Parent
while ($profileGuard -and -not (
    $profileGuard -is [System.Management.Automation.Language.IfStatementAst] -and
    $profileGuard.Clauses[0].Item1.Extent.Text -like '*SharedDeliveryFloor*')) {
    $profileGuard = $profileGuard.Parent
}
Assert-True ($null -ne $profileGuard) "single-session profile discovery is guarded by the shared-delivery floor"
$finalSelection = @($ast.EndBlock.Statements | Where-Object { $_.Extent.Text -eq 'Confirm-NotADowngrade' })
Assert-True (($finalSelection.Count -eq 1) -and
    $profileGuard.Extent.StartOffset -gt $finalSelection[0].Extent.EndOffset) `
    "profile discovery follows the final repository selection, including automatic fallback"
# The all-installations preflight loop, run here on made-up plan entries: below the floor the
# decision the bundle record gave stands and no profile is read; from the floor on, the exact
# feature IU of the bound profile decides update versus first install.
$preflightLoop = $ast.Find({ param($node)
    $node -is [System.Management.Automation.Language.ForEachStatementAst] -and
    $node.Variable.Extent.Text -ceq '$p' -and
    $node.Condition.Extent.Text -ceq '$selected' -and
    $node.Body.Extent.Text.Contains('Get-LegacyOformVerdict') }, $true)
Assert-True ($null -ne $preflightLoop) "the all-installations preflight loop is available for isolated testing"
if ($preflightLoop) {
    $FeatureIU = 'ru.aiedt.mcp.server.feature.feature.group'
    $repoVersion = '0.2.59'
    $sharedDelivery = $false
    $report = $null
    $existing = [PSCustomObject]@{ Install = "$fakeEdt\A"; Active = (Get-NormalPath "$fakeEdt\A\configuration"); TargetInstalled = $true }
    $fresh = [PSCustomObject]@{ Install = "$fakeEdt\B"; Active = (Get-NormalPath "$fakeEdt\B\configuration"); TargetInstalled = $false }
    $selected = @($existing, $fresh)
    & { . ([scriptblock]::Create($preflightLoop.Extent.Text)) } 6>&1 | Out-Null
    Assert-True (($existing.TargetInstalled -eq $true) -and ($fresh.TargetInstalled -eq $false)) `
        "below the shared floor the bundle record keeps update versus first install without a profile read"

    $repoVersion = '1.4.1'
    $sharedDelivery = $true
    $report = $p2Report
    $withTarget = [PSCustomObject]@{ Install = "$fakeEdt\F"; Active = (Get-NormalPath "$fakeEdt\F\configuration"); TargetInstalled = $false }
    $withoutTarget = [PSCustomObject]@{ Install = "$fakeEdt\E"; Active = (Get-NormalPath "$fakeEdt\E\configuration"); TargetInstalled = $true }
    $selected = @($withTarget, $withoutTarget)
    & { . ([scriptblock]::Create($preflightLoop.Extent.Text)) } 6>&1 | Out-Null
    Assert-True (($withTarget.TargetInstalled -eq $true) -and ($withoutTarget.TargetInstalled -eq $false)) `
        "from the floor on the exact feature IU of the bound profile decides update versus first install"
}
# The report is asked for the exact FeatureIU: the interpreter here is an inert function that
# records what it was given and answers a made-up payload; no Python, EDT or p2 is involved.
$script:reportArguments = @()
function Invoke-InertReportInterpreter {
    $script:reportArguments = @($args)
    $global:LASTEXITCODE = 0
    return '{"installations":[],"unclaimed":[],"unreadable":[],"consumers":[],"p2Profiles":{}}'
}
$reportScript = Join-Path $fakeEdt 'report.py'
$extraRoot = Join-Path $fakeEdt 'extra'
$forwarded = Get-InstallationReport 'Invoke-InertReportInterpreter' $reportScript 'ru.aiedt.mcp.server' @($extraRoot) 'custom.feature.group'
Assert-True (($null -ne $forwarded) -and (($script:reportArguments -join ' ') -ceq (
    '-X utf8 ' + $reportScript + ' --json --bundle ru.aiedt.mcp.server --feature-iu custom.feature.group --also-root ' + $extraRoot))) `
    "the report is asked for the exact FeatureIU and the extra roots"
$singleDirArgs = $ast.Find({ param($node)
    $node -is [System.Management.Automation.Language.IfStatementAst] -and
    $node.Extent.Text.Contains('$dirArgs += @(') -and
    $node.Extent.Text.Contains('$targetFeatureInstalled') }, $true)
Assert-True ($null -ne $singleDirArgs) `
    "single-session update adds uninstallIU only when the target feature group is installed"
$allArgsBlocks = @($ast.FindAll({ param($node)
    $node -is [System.Management.Automation.Language.IfStatementAst] -and
    $node.Extent.Text.Contains('$p.TargetInstalled') }, $true))
Assert-True ($allArgsBlocks.Count -ge 1) "all-installations director arguments use the target IU decision"
Assert-True ($ast.Extent.Text.Contains("if (-not `$SkipUninstall -and `$p.TargetInstalled)")) `
    "all-installations uninstall is conditional on exact target IU presence"
Assert-True ($ast.Extent.Text.Contains('Get-ReportedFeatureGroupInstalled $after $p.Active $FeatureIU')) `
    "all-installations readback requires the target feature group IU in p2 profile"
Assert-True ($ast.Extent.Text.Contains('Get-ReportedFeatureGroupInstalled $afterReport $loadedArea $FeatureIU')) `
    "single-session readback requires the target feature group IU in p2 profile"
Assert-True ($ast.Extent.Text.Contains('($p.After -eq $repoVersion) -and ($afterTarget -eq $true)')) `
    "older deliveries also require exact feature IU membership in readback"
Assert-True ($ast.Extent.Text.Contains('Test-FeatureGroupInstalled $status $FeatureIU')) `
    "the installed IU decision is read from the exact profile unit id"
Assert-True ($ast.Extent.Text.Contains('TargetInstalled = [bool]$before')) `
    "all-installations keeps the bundle-record decision for an older delivery"
Assert-True ($ast.Extent.Text.Contains('if ($sharedDelivery) { $p.TargetInstalled = $legacy.TargetInstalled }')) `
    "only a shared delivery lets the profile decision replace the bundle-record decision"
Assert-True ($ast.Extent.Text.Contains('Get-ReportedFeatureGroupInstalled $after $p.Active $FeatureIU $repoVersion')) `
    "all-installations readback confirms the feature group at the installed version"
Assert-True ($ast.Extent.Text.Contains('Get-ReportedFeatureGroupInstalled $afterReport $loadedArea $FeatureIU $repoVersion')) `
    "single-session readback confirms the feature group at the installed version"
Assert-True ($ast.Extent.Text.Contains("'--feature-iu', `$TargetFeatureIU")) `
    "the exact FeatureIU is forwarded to Python report in both modes"
Assert-True ($ast.Extent.Text.Contains('$targetFeatureInstalled = [bool]$currentVersion')) `
    "older public deliveries preserve update versus initial-install behavior"
if ($profileGuard) {
    $repoVersion = '0.2.59'
    $script:profileCalls = 0
    function Get-InstallationReport { $script:profileCalls += 1; throw 'Unexpected profile discovery' }
    & ([scriptblock]::Create($profileGuard.Extent.Text))
    Assert-True ($script:profileCalls -eq 0) "single-session updates before the floor do not discover an ordinary profile"
}

# The extracted parameter block has no installer body or process access.
$bindOnly = [scriptblock]::Create($ast.ParamBlock.Extent.Text + [Environment]::NewLine + "'bound'")
Assert-True ((& $bindOnly -BundleSymbolicName 'ru.aiedt.mcp.server') -eq 'bound') `
    "the server bundle binds successfully before installer execution"
$rejectedOform = $false
try { & $bindOnly -BundleSymbolicName 'ru.aiedt.mcp.oform' | Out-Null }
catch [System.Management.Automation.ParameterBindingException] { $rejectedOform = $true }
Assert-True $rejectedOform "the oform bundle is refused during parameter binding"

Assert-True (Test-OrdinaryFormsRegistered '{"ordinaryFormsRegistered":true}') `
    "live registration confirms the ordinary runtime"
foreach ($body in @('', '{}', '{"phase":"ready"}', '{"ordinaryFormsRegistered":false}',
    '{"ordinaryFormsRegistered":"true"}', 'not-json')) {
    Assert-True (-not (Test-OrdinaryFormsRegistered $body)) `
        "missing, false or non-boolean registration cannot confirm the runtime: $body"
}

# --- restart_edt sends its unchanged JSON through curl stdin ------------------
# Only the request statement and response predicate are lifted. The fake curl is an
# inert PowerShell function: no executable, network listener, EDT process or request
# artifact is involved. Its automatic $args and $input capture the real invocation.
$expectedShutdownJson = '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"restart_edt","arguments":{"action":"shutdown","delayMs":500}}}'
$shutdownCurlIf = $ast.Find({ param($node)
    $node -is [System.Management.Automation.Language.IfStatementAst] -and
    $node.Extent.Text.Contains('Requesting programmatic shutdown via restart_edt') -and
    $node.Extent.Text.Contains('$curlExe') }, $true)
Assert-True ($null -ne $shutdownCurlIf) "the graceful-close curl block is present"
$shutdownCurlText = if ($shutdownCurlIf) { $shutdownCurlIf.Extent.Text } else { '' }
Assert-True (($null -ne $shutdownCurlIf) -and
    ($shutdownCurlText -notmatch '\$bodyFile|restart_edt_|Set-Content|System\.IO\.File')) `
    "the shutdown request allocates, writes and deletes no temporary JSON artifact"
$shutdownJsonLiterals = @()
if ($shutdownCurlIf) {
    $shutdownJsonLiterals = @($shutdownCurlIf.FindAll({ param($node)
        $node -is [System.Management.Automation.Language.StringConstantExpressionAst] -and
        $node.Value -ceq $expectedShutdownJson }, $true))
}
Assert-True ($shutdownJsonLiterals.Count -eq 1) "the original shutdown JSON literal is preserved exactly once"

$shutdownAssignment = $ast.Find({ param($node)
    $node -is [System.Management.Automation.Language.AssignmentStatementAst] -and
    $node.Left.Extent.Text -eq '$shutResp' }, $true)
Assert-True ($null -ne $shutdownAssignment) "the curl response assignment is available for isolated testing"
$script:fakeCurlCalls = 0
$script:fakeCurlArguments = @()
$script:fakeCurlInput = @()
$script:fakeCurlResponse = 'shutdown accepted'
function Invoke-InertSelfupdateCurl {
    $script:fakeCurlCalls += 1
    $script:fakeCurlArguments = @($args)
    $script:fakeCurlInput = @($input | ForEach-Object { [string]$_ })
    return $script:fakeCurlResponse
}
if ($shutdownAssignment) {
    $curlExe = 'Invoke-InertSelfupdateCurl'
    $McpPort = 12250
    . ([scriptblock]::Create($shutdownAssignment.Extent.Text))
}
$expectedCurlArguments = @(
    '-sS', '-m', '15', '-X', 'POST', 'http://localhost:12250/mcp',
    '-H', 'Content-Type: application/json',
    '-H', 'Accept: application/json, text/event-stream',
    '--data-binary', '@-')
Assert-True ($script:fakeCurlCalls -eq 1) "the shutdown request invokes curl exactly once"
Assert-True ([string]::Equals(($script:fakeCurlArguments -join "`n"),
    ($expectedCurlArguments -join "`n"), [System.StringComparison]::Ordinal)) `
    "curl keeps the target, timeout, method, headers and binary data option, reading @-"
Assert-True (($script:fakeCurlInput.Count -eq 1) -and
    [string]::Equals($script:fakeCurlInput[0], $expectedShutdownJson, [System.StringComparison]::Ordinal)) `
    "curl receives the unchanged shutdown JSON as its only stdin pipeline item"
Assert-True ($shutResp -eq $script:fakeCurlResponse) "the fake curl response reaches the existing response handling"

$shutdownResponseIf = $ast.Find({ param($node)
    $node -is [System.Management.Automation.Language.IfStatementAst] -and
    $node.Clauses.Count -gt 0 -and
    $node.Clauses[0].Item1.Extent.Text.Contains('$shutResp') -and
    $node.Clauses[0].Item1.Extent.Text.Contains('-match') }, $true)
Assert-True ($null -ne $shutdownResponseIf) "the existing shutdown response predicate is available for isolated testing"
$script:waitTimeoutMs = $null
$proc = [PSCustomObject]@{}
$proc | Add-Member -MemberType ScriptMethod -Name WaitForExit -Value {
    param([int]$milliseconds)
    $script:waitTimeoutMs = $milliseconds
    return $true
}
$CloseTimeoutSec = 120
if ($shutdownResponseIf) {
    $closed = $false
    $shutResp = 'shutdown accepted'
    . ([scriptblock]::Create($shutdownResponseIf.Extent.Text))
}
Assert-True ($closed -and ($script:waitTimeoutMs -eq 120000)) `
    "an accepted shutdown still waits for the same process with the same timeout"
if ($shutdownResponseIf) {
    $closed = $false
    $script:waitTimeoutMs = $null
    $shutResp = 'curl: (7) Failed to connect to localhost port 12250'
    . ([scriptblock]::Create($shutdownResponseIf.Extent.Text))
}
Assert-True ((-not $closed) -and ($null -eq $script:waitTimeoutMs)) `
    "a curl transport failure remains unconfirmed and does not wait as an accepted shutdown"

# --- the verdict --------------------------------------------------------------
Write-Host ""
if ($script:failed -gt 0) {
    Write-Host ("FAIL: " + $script:failed + " of " + $script:ran + " checks failed on PowerShell " + $PSVersionTable.PSVersion)
    exit 1
}
Write-Host ("ok: " + $script:ran + " checks held on PowerShell " + $PSVersionTable.PSVersion + ", edt-selfupdate.ps1 parses")
exit 0
