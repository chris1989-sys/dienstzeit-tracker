<#
.SYNOPSIS
  Baut die signierte Release-APK und veroeffentlicht sie als GitHub-Release.

.DESCRIPTION
  Ablauf:
    1. Versionsnummer bestimmen (version.properties). Ist die aktuelle Version schon
       veroeffentlicht, wird automatisch hochgezaehlt (1.0 -> 1.1, versionCode +1).
    2. Tests laufen lassen, signierte APK bauen, Signatur gegen den erwarteten
       Fingerabdruck pruefen (signing-cert-sha256.txt).
    3. Versions-Commit + Tag pushen, GitHub-Release anlegen, APK anhaengen.

  Was neu ist, steht in NEUES.md (Abschnitt "## <Version>" mit Punkten "- ..."). Fehlt der
  Abschnitt fuer die neue Version, bricht das Skript vor dem Bauen ab. Die Punkte erscheinen
  in der App unter "Was ist neu?" und - ohne -Notes/-NotesFile - auf der Release-Seite.

  Der Signatur-Schluessel liegt ausserhalb des Projekts
  (Standard: %USERPROFILE%\keystores\dienstzeit-tracker\keystore.properties).
  Der GitHub-Zugang kommt aus dem Git-Anmeldespeicher (oder aus GITHUB_TOKEN).

  Hinweis: Diese Datei ist absichtlich reines ASCII (Windows PowerShell 5.1).

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File release.ps1
  powershell -NoProfile -ExecutionPolicy Bypass -File release.ps1 -Version 2.0 -NotesFile notizen.md
  powershell -NoProfile -ExecutionPolicy Bypass -File release.ps1 -BuildOnly
#>
param(
    # Gewuenschte Versionsnummer (z. B. 1.1). Ohne Angabe wird automatisch hochgezaehlt.
    [string]$Version,
    # Text fuer die Release-Seite (ohne Umlaute, sonst -NotesFile benutzen).
    [string]$Notes,
    # UTF-8-Datei mit dem Text fuer die Release-Seite.
    [string]$NotesFile,
    # Nur bauen und pruefen, nichts veroeffentlichen und nichts hochzaehlen.
    [switch]$BuildOnly
)

$ErrorActionPreference = 'Stop'
$Repo = 'chris1989-sys/dienstzeit-tracker'
$Root = $PSScriptRoot
Set-Location $Root
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function Write-Step([string]$Text) { Write-Host "`n== $Text" -ForegroundColor Cyan }

function Invoke-Git {
    & git @args
    if ($LASTEXITCODE -ne 0) { throw "git $($args -join ' ') ist fehlgeschlagen ($LASTEXITCODE)" }
}

function Get-JavaMajor([string]$JavaHome) {
    $release = Join-Path $JavaHome 'release'
    if (-not (Test-Path $release)) { return 0 }
    $line = Get-Content $release | Where-Object { $_ -match '^JAVA_VERSION="?(\d+)' } | Select-Object -First 1
    if ($line -and $line -match '^JAVA_VERSION="?(\d+)') { return [int]$Matches[1] }
    return 0
}

function Use-Java17 {
    if ($env:JAVA_HOME -and (Get-JavaMajor $env:JAVA_HOME) -ge 17) { return }
    $candidates = @(
        'C:\Program Files\Android\Android Studio\jbr',
        (Join-Path $env:LOCALAPPDATA 'Programs\Android Studio\jbr')
    )
    foreach ($c in $candidates) {
        if ((Get-JavaMajor $c) -ge 17) { $env:JAVA_HOME = $c; return }
    }
    throw 'Kein Java 17+ gefunden. JAVA_HOME auf ein JDK 17 oder neuer setzen (z. B. das von Android Studio).'
}

function Get-SdkDir {
    $local = Join-Path $Root 'local.properties'
    if (Test-Path $local) {
        $line = Get-Content $local | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($line) {
            $dir = ($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\'
            if (Test-Path $dir) { return $dir }
        }
    }
    foreach ($c in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk'))) {
        if ($c -and (Test-Path $c)) { return $c }
    }
    throw 'Android-SDK nicht gefunden (local.properties / ANDROID_HOME).'
}

function Get-GitHubToken {
    if ($env:GITHUB_TOKEN) { return $env:GITHUB_TOKEN }
    if ($env:GH_TOKEN) { return $env:GH_TOKEN }
    # Die Anfrage geht ueber eine kleine Datei an git (enthaelt nichts Geheimes). Eine direkte
    # Pipe aus Windows PowerShell stellt ein unsichtbares Zeichen voran, das git nicht versteht.
    $request = [IO.Path]::GetTempFileName()
    $oldPrompt = $env:GIT_TERMINAL_PROMPT
    $oldGcm = $env:GCM_INTERACTIVE
    try {
        [IO.File]::WriteAllText($request, "protocol=https`nhost=github.com`n`n", (New-Object Text.ASCIIEncoding))
        $env:GIT_TERMINAL_PROMPT = '0'
        $env:GCM_INTERACTIVE = 'never'
        $out = & cmd /c "git credential fill < `"$request`""
    } finally {
        $env:GIT_TERMINAL_PROMPT = $oldPrompt
        $env:GCM_INTERACTIVE = $oldGcm
        Remove-Item $request -Force -ErrorAction SilentlyContinue
    }
    foreach ($line in $out) {
        if ($line -like 'password=*') { return $line.Substring(9).Trim() }
    }
    throw 'Kein GitHub-Zugang im Git-Anmeldespeicher gefunden. Einmal "git push" von Hand ausfuehren und anmelden, oder GITHUB_TOKEN setzen.'
}

function Get-GitHubHeaders {
    return @{
        Authorization          = "Bearer $script:Token"
        Accept                 = 'application/vnd.github+json'
        'User-Agent'           = 'dienstzeit-tracker-release-script'
        'X-GitHub-Api-Version' = '2022-11-28'
    }
}

function Invoke-GitHub([string]$Method, [string]$Url, $Body) {
    $headers = Get-GitHubHeaders
    if ($null -ne $Body) {
        $json = [Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Depth 6))
        return Invoke-RestMethod -Method $Method -Uri $Url -Headers $headers -ContentType 'application/json; charset=utf-8' -Body $json
    }
    return Invoke-RestMethod -Method $Method -Uri $Url -Headers $headers
}

function Test-ReleaseExists([string]$Tag) {
    try {
        Invoke-GitHub 'GET' "https://api.github.com/repos/$Repo/releases/tags/$Tag" $null | Out-Null
        return $true
    } catch {
        $response = $_.Exception.Response
        if ($response -and [int]$response.StatusCode -eq 404) { return $false }
        throw
    }
}

function Read-VersionProps {
    $map = @{}
    foreach ($line in Get-Content (Join-Path $Root 'version.properties')) {
        if ($line -match '^\s*([A-Za-z]+)\s*=\s*(.+?)\s*$') { $map[$Matches[1]] = $Matches[2] }
    }
    if (-not $map['versionName'] -or -not $map['versionCode']) { throw 'version.properties ist unvollstaendig.' }
    return $map
}

function Write-VersionProps([string]$Name, [int]$Code) {
    $text = "versionCode=$Code`nversionName=$Name`n"
    [IO.File]::WriteAllText((Join-Path $Root 'version.properties'), $text, (New-Object Text.ASCIIEncoding))
}

# Die Punkte "- ..." unter "## <Version>" in NEUES.md (leer, wenn der Abschnitt fehlt).
function Get-WhatsNew([string]$Name) {
    $points = @()
    $inside = $false
    foreach ($line in [IO.File]::ReadAllLines((Join-Path $Root 'NEUES.md'), [Text.Encoding]::UTF8)) {
        if ($line.StartsWith('## ')) {
            if ($inside) { break }
            $inside = ($line.Trim() -eq "## $Name")
        } elseif ($inside -and $line.Trim().StartsWith('- ')) {
            $points += $line.Trim()
        }
    }
    return ,$points
}

function Get-NextVersion([string]$Name) {
    $parts = $Name.Split('.')
    if ($parts.Count -lt 2) { return "$Name.1" }
    $parts[1] = [string]([int]$parts[1] + 1)
    if ($parts.Count -gt 2) { for ($i = 2; $i -lt $parts.Count; $i++) { $parts[$i] = '0' } }
    return ($parts -join '.')
}

# ---------------------------------------------------------------------------

Use-Java17
$props = Read-VersionProps
$curName = $props['versionName']
$curCode = [int]$props['versionCode']
$newName = $curName
$newCode = $curCode

if (-not $BuildOnly) {
    Write-Step 'Vorbereitung'
    $branch = (& git rev-parse --abbrev-ref HEAD).Trim()
    if ($branch -ne 'main') { throw "Aktueller Zweig ist '$branch', erwartet wird 'main'." }
    $dirty = & git status --porcelain
    if ($dirty) { throw "Es gibt nicht committete Aenderungen. Erst committen, dann veroeffentlichen:`n$($dirty -join "`n")" }

    $script:Token = Get-GitHubToken
    $released = Test-ReleaseExists "v$curName"

    if ($Version) {
        if ($Version -notmatch '^\d+(\.\d+){1,2}$') { throw "Ungueltige Versionsnummer '$Version' (erwartet z. B. 1.1)." }
        if ($Version -ne $curName) {
            $newName = $Version
            if ($released) { $newCode = $curCode + 1 }
        } elseif ($released) {
            throw "Version $Version ist bereits veroeffentlicht."
        }
    } elseif ($released) {
        $newName = Get-NextVersion $curName
        $newCode = $curCode + 1
    }
    if ($newName -ne $curName -and (Test-ReleaseExists "v$newName")) { throw "Version $newName ist bereits veroeffentlicht." }
    Write-Host "Version: $newName (versionCode $newCode)"
    $whatsNew = Get-WhatsNew $newName
    if ($whatsNew.Count -eq 0) {
        throw "NEUES.md hat keinen Abschnitt '## $newName' mit Punkten ('- ...'). Erst eintragen und committen, dann veroeffentlichen."
    }
}

$bumped = ($newName -ne $curName) -or ($newCode -ne $curCode)
try {
    if ($bumped) { Write-VersionProps $newName $newCode }

    Write-Step "Tests und signierte APK bauen ($newName)"
    & (Join-Path $Root 'gradlew.bat') --console=plain clean testDebugUnitTest assembleRelease
    if ($LASTEXITCODE -ne 0) { throw "Der Build ist fehlgeschlagen ($LASTEXITCODE)." }

    $apk = Join-Path $Root 'app\build\outputs\apk\release\app-release.apk'
    if (-not (Test-Path $apk)) {
        throw 'Keine signierte APK entstanden. Liegt der Signatur-Schluessel unter %USERPROFILE%\keystores\dienstzeit-tracker\ ?'
    }

    Write-Step 'Signatur pruefen'
    $buildTools = Get-ChildItem (Join-Path (Get-SdkDir) 'build-tools') -Directory |
        Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -Descending | Select-Object -First 1
    $apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
    $verify = & $apksigner verify --print-certs $apk
    if ($LASTEXITCODE -ne 0) { throw 'apksigner: Die Signatur der APK ist ungueltig.' }
    $digestLine = $verify | Where-Object { $_ -match 'certificate SHA-256 digest:\s*([0-9a-fA-F]+)' } | Select-Object -First 1
    if (-not ($digestLine -match 'certificate SHA-256 digest:\s*([0-9a-fA-F]+)')) { throw 'Fingerabdruck der Signatur nicht gefunden.' }
    $actual = $Matches[1].ToLower()
    $expected = ((Get-Content (Join-Path $Root 'signing-cert-sha256.txt') | Where-Object { $_ -match '^[0-9a-fA-F:]{64,}' } | Select-Object -First 1) -replace ':', '').Trim().ToLower()
    if ($actual -ne $expected) {
        throw "FALSCHER SCHLUESSEL: Die APK ist nicht mit dem bekannten Schluessel signiert.`n  erwartet: $expected`n  gefunden: $actual`nSo ein Paket koennte die installierte App nicht aktualisieren - Abbruch."
    }
    Write-Host "Signatur in Ordnung ($actual)"

    $outDir = Join-Path $Root 'release-out'
    New-Item -ItemType Directory -Force $outDir | Out-Null
    $apkName = "DienstzeitTracker-$newName.apk"
    $apkOut = Join-Path $outDir $apkName
    Copy-Item $apk $apkOut -Force
    Write-Host ("APK: $apkOut ({0:N1} MB)" -f ((Get-Item $apkOut).Length / 1MB))
} catch {
    if ($bumped) { Write-VersionProps $curName $curCode }
    throw
}

if ($BuildOnly) {
    Write-Host "`nNur gebaut, nichts veroeffentlicht." -ForegroundColor Yellow
    exit 0
}

Write-Step 'Quellcode und Tag zu GitHub schieben'
if ($bumped) {
    Invoke-Git add version.properties
    Invoke-Git commit -m "Version $newName"
}
$tag = "v$newName"
$existingTag = & git tag --list $tag
if (-not $existingTag) { Invoke-Git tag -a $tag -m "Version $newName" }
Invoke-Git push origin main
Invoke-Git push origin $tag

Write-Step 'GitHub-Release anlegen'
if ($NotesFile) {
    # Nicht Get-Content: dessen Text traegt in Windows PowerShell 5.1 Zusatzangaben (Pfad usw.),
    # die ConvertTo-Json mit verschickt - GitHub lehnt die Anfrage dann ab.
    $notesText = [IO.File]::ReadAllText((Resolve-Path -LiteralPath $NotesFile).ProviderPath, [Text.Encoding]::UTF8)
} elseif ($Notes) {
    $notesText = $Notes
} else {
    $points = $whatsNew | ForEach-Object { $_ -replace '^- \[App\] ', '- ' -replace '^- \[Web\] ', '- Web-App: ' }
    $notesText = "Version $newName der App Dienstzeit Tracker.`n`n**Neu:**`n" + ($points -join "`n") + "`n`n" +
        "**Erstinstallation:** Unten unter *Assets* die Datei ``$apkName`` antippen, herunterladen und installieren.`n`n" +
        "**Update:** In der App auf *Nach Updates suchen* tippen."
}
# Erst als Entwurf anlegen, APK anhaengen, dann freischalten - so sieht die App nie ein Release ohne APK.
$release = Invoke-GitHub 'POST' "https://api.github.com/repos/$Repo/releases" @{
    tag_name   = $tag
    name       = "Dienstzeit Tracker $newName"
    body       = $notesText
    draft      = $true
    prerelease = $false
}
$uploadUrl = "https://uploads.github.com/repos/$Repo/releases/$($release.id)/assets?name=$apkName"
Invoke-RestMethod -Method Post -Uri $uploadUrl -Headers (Get-GitHubHeaders) `
    -ContentType 'application/vnd.android.package-archive' -InFile $apkOut | Out-Null
$published = Invoke-GitHub 'PATCH' "https://api.github.com/repos/$Repo/releases/$($release.id)" @{
    draft       = $false
    make_latest = 'true'
}

Write-Host "`nFertig: Version $newName ist veroeffentlicht." -ForegroundColor Green
Write-Host "Release-Seite: $($published.html_url)"
Write-Host "Direkter Download: https://github.com/$Repo/releases/download/$tag/$apkName"
