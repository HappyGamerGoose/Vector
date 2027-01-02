# Installs the latest Vector on an Android phone that is connected to this computer by USB, or updates it.
# Nothing is changed on the phone besides that. It uses adb, Google's own tool, and fetches it from Google if it isn't here.
param([string]$Adb)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue' # Downloads are very slow with the progress bar.
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$folder = Join-Path ([IO.Path]::GetTempPath()) 'vector-install'
New-Item -ItemType Directory -Force $folder | Out-Null

if (-not $Adb) { $Adb = (Get-Command adb -ErrorAction SilentlyContinue).Source }
if (-not $Adb) { $Adb = Join-Path $folder 'platform-tools\adb.exe' }
if (-not (Test-Path $Adb)) {
    Write-Host 'Getting adb from Google...'
    $zip = Join-Path $folder 'platform-tools.zip'
    Invoke-WebRequest -UseBasicParsing 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' -OutFile $zip
    Expand-Archive -Force $zip $folder
}

# Lines such as "R58M123ABC  device". The first line is a heading.
function Get-Phones {
    & $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '^(\S+)\s+(\S+)' } | ForEach-Object { [pscustomobject]@{ Id = $Matches[1]; State = $Matches[2] } }
}

& $Adb start-server
$phones = Get-Phones
if ($phones | Where-Object { $_.State -eq 'unauthorized' }) {
    Write-Host 'Unlock the phone and accept "Allow USB debugging?" on it.'
    for ($i = 0; $i -lt 30 -and ($phones | Where-Object { $_.State -eq 'unauthorized' }); $i++) { Start-Sleep 2; $phones = Get-Phones }
}
$ready = @($phones | Where-Object { $_.State -eq 'device' })
if ($ready.Count -ne 1) {
    if ($ready.Count) { Write-Host 'More than one device is connected. Leave only the phone connected, and close any emulator.' }
    else { Write-Host 'No phone found. Connect it by USB, switch on USB debugging in Developer options, and run this again.' }
    exit 1
}

$release = Invoke-RestMethod 'https://api.github.com/repos/HappyGamerGoose/Vector/releases/latest'
$asset = $release.assets | Where-Object { $_.name -like 'Vector-*.apk' } | Select-Object -First 1
$apk = Join-Path $folder $asset.name
Write-Host "Getting $($release.name)..."
Invoke-WebRequest -UseBasicParsing $asset.browser_download_url -OutFile $apk
if ($asset.digest -ne 'sha256:' + (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower()) {
    Write-Host 'The download is damaged. Run this again.'
    exit 1
}

& $Adb -s $ready[0].Id install -r $apk
if ($LASTEXITCODE) {
    Write-Host 'Android did not install it. The reason is above.'
    exit 1
}
Write-Host "$($release.name) is installed. You can switch USB debugging off again."
