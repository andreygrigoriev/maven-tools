<#
Runs the maven-tools CLI on Windows from PowerShell. The counterpart of maven-tools.sh.
Lookup order:
  1. $env:MAVEN_TOOLS_BIN
  2. maven-tools.exe on PATH (Scoop, install.ps1)
  3. the release this skill was shipped in, or a checkout's cli\target build
  4. %LOCALAPPDATA%\maven-tools\current, where install.ps1 puts downloads
  5. otherwise, download the latest release with install.ps1 -BinaryOnly (checksum verified).
     Set MAVEN_TOOLS_NO_DOWNLOAD=1 to prevent this.
--which prints the executable that would run; --update downloads the latest release.
Adds a default --cache-dir (%USERPROFILE%\.cache\maven-tools) to resolve commands.
#>
$ErrorActionPreference = 'Stop'
$Repo = 'andreygrigoriev/maven-tools'
$skillRoot = Split-Path -Parent $PSScriptRoot
# an agent's skills folder links here with a junction: continue from the folder it points to
$skillItem = Get-Item -LiteralPath $skillRoot -Force
if ($skillItem.Attributes -band [IO.FileAttributes]::ReparsePoint) {
    $target = @($skillItem.Target)[0]
    if ($target) { $skillRoot = $target }
}
$releaseRoot = if ($env:MAVEN_TOOLS_HOME) { $env:MAVEN_TOOLS_HOME } else { Split-Path -Parent (Split-Path -Parent $skillRoot) }
$dataDir = Join-Path $env:LOCALAPPDATA 'maven-tools'

function Find-MavenTools {
    if ($env:MAVEN_TOOLS_BIN -and (Test-Path -LiteralPath $env:MAVEN_TOOLS_BIN)) { return $env:MAVEN_TOOLS_BIN }
    $onPath = Get-Command maven-tools.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($onPath) { return $onPath.Source }
    foreach ($candidate in @(
            (Join-Path $releaseRoot 'maven-tools.exe'),
            (Join-Path $releaseRoot 'cli\target\maven-tools.exe'),
            (Join-Path $dataDir 'current\maven-tools.exe'))) {
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    return $null
}

function Install-MavenTools {
    [Console]::Error.WriteLine("maven-tools: downloading the latest release from github.com/$Repo (one time)")
    $local = Join-Path $releaseRoot 'install.ps1'
    if (Test-Path -LiteralPath $local) {
        & $local -BinaryOnly -NoPath | Out-Null
    } else {
        $script = Invoke-RestMethod -UseBasicParsing "https://raw.githubusercontent.com/$Repo/main/install.ps1"
        & ([scriptblock]::Create($script)) -BinaryOnly -NoPath | Out-Null
    }
}

$argv = @($args)
if ($argv.Count -gt 0 -and $argv[0] -eq '--update') {
    Install-MavenTools
    exit 0
}

$exe = Find-MavenTools
if (-not $exe -and $env:MAVEN_TOOLS_NO_DOWNLOAD -ne '1') {
    try { Install-MavenTools } catch { [Console]::Error.WriteLine("maven-tools: download failed: $_") }
    $exe = Find-MavenTools
}
if (-not $exe) {
    [Console]::Error.WriteLine(@"
maven-tools executable not found. Install it with one of:
  scoop bucket add andreygrigoriev https://github.com/andreygrigoriev/homebrew-tap; scoop install maven-tools
  irm https://raw.githubusercontent.com/$Repo/main/install.ps1 | iex
then open a new terminal, or set MAVEN_TOOLS_BIN to the path of maven-tools.exe.
"@)
    exit 127
}

if ($argv.Count -gt 0 -and $argv[0] -eq '--which') {
    Write-Output $exe
    exit 0
}

if ($argv.Count -gt 0 -and $argv[0] -like 'resolve*' -and -not ($argv -contains '--cache-dir') -and -not $env:MAVEN_TOOLS_CACHE_DIR) {
    $cache = Join-Path $env:USERPROFILE '.cache\maven-tools'
    $argv = @($argv[0], '--cache-dir', $cache) + @($argv | Select-Object -Skip 1)
}
& $exe @argv
exit $LASTEXITCODE
