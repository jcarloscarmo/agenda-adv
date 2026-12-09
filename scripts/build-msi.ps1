param(
    [string]$Version = "2.0.0",
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path

function Find-Maven {
    $mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue
    if ($mvnCmd) { return $mvnCmd.Source }
    $candidates = @(
        "C:\Program Files\JetBrains\IntelliJ IDEA Community Edition 2025.2.3\plugins\maven\lib\maven3\bin\mvn.cmd",
        "C:\Program Files\JetBrains\IntelliJ IDEA Community Edition 2022.1.4\plugins\maven\lib\maven3\bin\mvn.cmd"
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return $c }
    }
    throw "Maven (mvn) nao encontrado no PATH nem nas instalacoes padrao do IntelliJ."
}

function Find-JPackage {
    $jp = Get-Command jpackage -ErrorAction SilentlyContinue
    if ($jp) { return $jp.Source }
    $candidates = @(
        "C:\Program Files\Java\jdk-25\bin\jpackage.exe",
        "$env:USERPROFILE\.jdks\ms-21.0.9\bin\jpackage.exe"
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return $c }
    }
    throw "jpackage.exe nao encontrado."
}

$mvn = Find-Maven
$jpackage = Find-JPackage

Push-Location $projectRoot
try {
    $preCleanImage = Join-Path $projectRoot "target\jpackage-image"
    if (Test-Path $preCleanImage) {
        & attrib -R "$preCleanImage\*" /S /D 2>$null | Out-Null
        Remove-Item $preCleanImage -Recurse -Force
    }

    Write-Output "[1/5] Compilando e empacotando JAR (Edicao Open Source v$Version)..."
    $mvnArgs = @("clean", "package")
    if ($SkipTests) { $mvnArgs += "-DskipTests" }
    & $mvn @mvnArgs
    if ($LASTEXITCODE -ne 0) { throw "Build Maven falhou com codigo $LASTEXITCODE" }

    $jarName = "agenda-adv-javafx-$Version.jar"
    $jarFile = Join-Path $projectRoot "target\$jarName"
    if (-not (Test-Path $jarFile)) { throw "JAR nao encontrado: $jarFile" }

    Write-Output "[2/5] Auditoria anti-vazamento do JAR publico..."
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($jarFile)
    try {
        $leaks = $zip.Entries | Where-Object {
            $_.FullName -match "(^|/)security\.properties$|^seed/|\.xlsx$|\.xls$|\.pdf$|\.db$"
        }
        if ($leaks) {
            $leakList = ($leaks | ForEach-Object { $_.FullName }) -join ", "
            throw "ABORTADO! Arquivos sensiveis detectados dentro do JAR publico: $leakList"
        }
        Write-Output "OK: Nenhum arquivo privado/sensivel encontrado no JAR publico."
    } finally {
        $zip.Dispose()
    }

    $stageInput = Join-Path $projectRoot "target\jpackage-input"
    $stageImage = Join-Path $projectRoot "target\jpackage-image"
    $distDir = Join-Path $projectRoot "dist"

    if (Test-Path $stageInput) { Remove-Item $stageInput -Recurse -Force }
    if (Test-Path $stageImage) { Remove-Item $stageImage -Recurse -Force }
    New-Item -ItemType Directory -Path $stageInput, $stageImage, $distDir -Force | Out-Null

    Copy-Item $jarFile (Join-Path $stageInput $jarName)

    Write-Output "[3/5] Gerando app-image limpo..."
    & $jpackage `
        --type app-image `
        --name "AgendaAdv" `
        --app-version $Version `
        --vendor "AgendaAdv Open Source" `
        --description "AgendaAdv - Cofre-CRM Criptografado para Escritorios de Advocacia" `
        --icon (Join-Path $projectRoot "src\main\resources\icons\app_icon.ico") `
        --input $stageInput `
        --main-jar $jarName `
        --main-class "br.adv.agenda.Launcher" `
        --java-options "--enable-native-access=ALL-UNNAMED" `
        --dest $stageImage
    if ($LASTEXITCODE -ne 0) { throw "jpackage app-image falhou com codigo $LASTEXITCODE" }

    Write-Output "[4/5] Aplicando win.norestart=true (UTF-8 sem BOM)..."
    $cfgPath = Join-Path $stageImage "AgendaAdv\app\AgendaAdv.cfg"
    $cfgText = [System.IO.File]::ReadAllText($cfgPath).TrimStart([char]0xFEFF)
    if ($cfgText -notmatch "win\.norestart=true") {
        $cfgText = $cfgText -replace "\[Application\]", "[Application]`r`nwin.norestart=true"
    }
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($cfgPath, $cfgText, $utf8NoBom)

    $tempInstallerDir = Join-Path $projectRoot "target\installer"
    New-Item -ItemType Directory -Path $tempInstallerDir -Force | Out-Null
    $generatedMsi = Join-Path $tempInstallerDir "AgendaAdv-$Version.msi"
    if (Test-Path $generatedMsi) { Remove-Item $generatedMsi -Force }

    Write-Output "[5/5] Gerando instalador MSI (Edicao Open Source)..."
    & $jpackage `
        --type msi `
        --name "AgendaAdv" `
        --app-version $Version `
        --vendor "AgendaAdv Open Source" `
        --description "AgendaAdv - Cofre-CRM Criptografado para Escritorios de Advocacia" `
        --icon (Join-Path $projectRoot "src\main\resources\icons\app_icon.ico") `
        --app-image (Join-Path $stageImage "AgendaAdv") `
        --win-per-user-install `
        --win-dir-chooser `
        --win-menu `
        --win-menu-group "AgendaAdv" `
        --win-shortcut `
        --win-upgrade-uuid "4E9C7A2D-8B15-4F36-A9D2-7C6E5B4A3D10" `
        --dest $tempInstallerDir
    if ($LASTEXITCODE -ne 0) { throw "jpackage msi falhou com codigo $LASTEXITCODE" }

    $finalMsi = Join-Path $distDir "AgendaAdv-$Version.msi"
    Copy-Item $generatedMsi $finalMsi -Force
    Write-Output "SUCESSO! Instalador Open Source gerado em: $finalMsi"
} finally {
    Pop-Location
}
