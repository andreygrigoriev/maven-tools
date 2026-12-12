<#
.SYNOPSIS
Installs the maven-tools CLI on Windows and links its agent skill (maven-pom-resolve) into the
skills folder of every coding agent found: Claude Code, Codex, Cursor, Gemini CLI, GitHub
Copilot, OpenCode, Windsurf, Goose and Amp.

.DESCRIPTION
  irm https://raw.githubusercontent.com/andreygrigoriev/maven-tools/main/install.ps1 | iex

With options:

  & ([scriptblock]::Create((irm https://raw.githubusercontent.com/andreygrigoriev/maven-tools/main/install.ps1))) -Agent codex

It downloads the latest Windows release, checks its SHA-256 checksum, unpacks it into
%LOCALAPPDATA%\maven-tools and adds that folder to your user PATH. The skill links are
directory junctions, which need no administrator rights. Run it again to upgrade.

Run from an extracted release or the Scoop package (maven-tools-install-skill), it links the
skill that sits next to it instead of downloading a release.

.PARAMETER Agent
Link the skill for these agents only: claude, codex, cursor, gemini, copilot, opencode,
windsurf, goose, amp, agents (the shared %USERPROFILE%\.agents\skills).

.PARAMETER AllAgents
Link the skill for every agent above, installed or not.

.PARAMETER Version
The release to download, such as 0.3.0. Default: the latest release.

.PARAMETER BinaryOnly
Install the binary without linking the skill anywhere.

.PARAMETER NoPath
Don't add the install folder to the user PATH.

.PARAMETER Force
Replace an existing skill folder that isn't a link.

.PARAMETER Uninstall
Remove the skill links, the PATH entry and the downloaded releases.
#>
[CmdletBinding()]
param(
    [string[]] $Agent = @(),
    [switch] $AllAgents,
    [string] $Version = '',
    [switch] $BinaryOnly,
    [switch] $NoPath,
    [switch] $Force,
    [switch] $Uninstall
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest is very slow with a progress bar
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12

$Repo = 'andreygrigoriev/maven-tools'
$Skill = 'maven-pom-resolve'
$DataDir = Join-Path $env:LOCALAPPDATA 'maven-tools'
$Current = Join-Path $DataDir 'current'
$UserHome = $env:USERPROFILE

# agent id -> its user-level skills folder, and a folder whose presence means it is installed
$Agents = [ordered]@{
    claude   = @('.claude\skills', '.claude')
    codex    = @('.agents\skills', '.codex')
    cursor   = @('.cursor\skills', '.cursor')
    gemini   = @('.gemini\skills', '.gemini')
    copilot  = @('.copilot\skills', '.copilot')
    opencode = @('.config\opencode\skills', '.config\opencode')
    windsurf = @('.codeium\windsurf\skills', '.codeium\windsurf')
    goose    = @('.config\goose\skills', '.config\goose')
    amp      = @('.config\agents\skills', '.config\amp')
    agents   = @('.agents\skills', '.agents')
}

function Get-SkillsDir([string] $id) { Join-Path $UserHome $Agents[$id][0] }

function Test-Junction([string] $path) {
    $item = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
    return $item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)
}

# Removes a junction or symbolic link without touching the folder it points to.
function Remove-Link([string] $path) {
    if (Test-Junction $path) { [IO.Directory]::Delete($path) }
}

function Set-UserPath([string] $dir, [bool] $add) {
    $path = [Environment]::GetEnvironmentVariable('Path', 'User')
    $parts = @(if ($path) { $path -split ';' | Where-Object { $_ -and ($_ -ne $dir) } })
    if ($add) { $parts += $dir }
    [Environment]::SetEnvironmentVariable('Path', ($parts -join ';'), 'User')
}

foreach ($id in $Agent) {
    if (-not $Agents.Contains($id)) { throw "unknown agent '$id' (known: $($Agents.Keys -join ', '))" }
}

if ($Uninstall) {
    foreach ($id in $Agents.Keys) {
        $link = Join-Path (Get-SkillsDir $id) $Skill
        if (Test-Junction $link) { Remove-Link $link; Write-Host "removed $link" }
    }
    Set-UserPath $Current $false
    if (Test-Path -LiteralPath $DataDir) {
        Remove-Link $Current
        Remove-Item -LiteralPath $DataDir -Recurse -Force
        Write-Host "removed $DataDir"
    }
    return
}

# A skill next to this script: an extracted release, a checkout, or the Scoop package. Scoop
# runs the script from apps\maven-tools\<version>; link through apps\maven-tools\current
# instead, which follows scoop update.
$localSkill = $null
if ($PSCommandPath) {
    $here = Split-Path -Parent $PSCommandPath
    $here = $here -replace '\\apps\\maven-tools\\[^\\]+$', '\apps\maven-tools\current'
    $candidate = Join-Path $here "skills\$Skill"
    if (Test-Path -LiteralPath (Join-Path $candidate 'SKILL.md')) { $localSkill = $candidate }
}

if ($localSkill -and -not $BinaryOnly) {
    $skillSource = $localSkill
} else {
    if (-not $Version) {
        $release = Invoke-RestMethod -UseBasicParsing "https://api.github.com/repos/$Repo/releases/latest"
        $Version = $release.tag_name -replace '^v', ''
    }
    $Version = $Version -replace '^v', ''
    # x86_64 only: Windows on ARM runs it through emulation
    $name = "maven-tools-$Version-windows-x86_64"
    $url = "https://github.com/$Repo/releases/download/v$Version/$name.zip"
    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("maven-tools-" + [guid]::NewGuid())
    New-Item -ItemType Directory -Path $tmp | Out-Null
    try {
        Write-Host "downloading $name"
        Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile "$tmp\$name.zip"
        Invoke-WebRequest -UseBasicParsing -Uri "$url.sha256" -OutFile "$tmp\$name.zip.sha256"
        $expected = ((Get-Content -Raw "$tmp\$name.zip.sha256").Trim() -split '\s+')[0]
        $actual = (Get-FileHash -Algorithm SHA256 "$tmp\$name.zip").Hash
        if ($actual -ne $expected) { throw "checksum mismatch for $name.zip" }
        Expand-Archive -Path "$tmp\$name.zip" -DestinationPath $tmp
        New-Item -ItemType Directory -Force -Path $DataDir | Out-Null
        $target = Join-Path $DataDir $Version
        if (Test-Path -LiteralPath $target) { Remove-Item -LiteralPath $target -Recurse -Force }
        Move-Item -LiteralPath "$tmp\$name" -Destination $target
    } finally {
        Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
    }
    Remove-Link $Current
    New-Item -ItemType Junction -Path $Current -Target $target | Out-Null
    Write-Host "installed maven-tools $Version`: $Current\maven-tools.exe"
    if (-not $NoPath) {
        Set-UserPath $Current $true
        if (-not (($env:Path -split ';') -contains $Current)) { $env:Path = "$env:Path;$Current" }
        Write-Host "added $Current to your user PATH (new terminals pick it up)"
    }
    $skillSource = Join-Path $Current "skills\$Skill"
}

if ($BinaryOnly) { return }

if ($AllAgents) {
    $Agent = @($Agents.Keys)
} elseif ($Agent.Count -eq 0) {
    $Agent = @($Agents.Keys | Where-Object { Test-Path -LiteralPath (Join-Path $UserHome $Agents[$_][1]) })
    # no agent found: the shared location that Codex and several other agents read
    if ($Agent.Count -eq 0) { $Agent = @('agents') }
}

$done = @{}
foreach ($id in $Agent) {
    $dir = Get-SkillsDir $id
    if ($done.ContainsKey($dir)) { continue }
    $done[$dir] = $true
    $link = Join-Path $dir $Skill
    if ((Test-Path -LiteralPath $link) -and -not (Test-Junction $link)) {
        if (-not $Force) {
            Write-Host "skipped ${link}: a folder that isn't a link is already there (use -Force to replace it)"
            continue
        }
        Remove-Item -LiteralPath $link -Recurse -Force
    }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    Remove-Link $link
    New-Item -ItemType Junction -Path $link -Target $skillSource | Out-Null
    Write-Host "linked $link"
}

Write-Host 'done. Ask your agent, for example: "Add Caffeine to this project at the latest version."'
