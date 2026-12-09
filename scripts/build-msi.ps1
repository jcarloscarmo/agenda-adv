param(
    [string]$Version = "1.0.1",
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
    Write-Output "[1/4] Compilando e empacotando JAR (Edicao Cliente v$Version)..."
    $mvnArgs = @("package")
    if ($SkipTests) { $mvnArgs += "-DskipTests" }
    & $mvn @mvnArgs
    if ($LASTEXITCODE -ne 0) { throw "Build Maven falhou com codigo $LASTEXITCODE" }

    $jarFile = Join-Path $projectRoot "target\agenda-adv-javafx-1.0.0.jar"
    if (-not (Test-Path $jarFile)) { throw "JAR nao encontrado: $jarFile" }

    $stageInput = Join-Path $projectRoot "target\jpackage-input"
    $stageImage = Join-Path $projectRoot "target\jpackage-image"
    $distDir = Join-Path $projectRoot "dist"

    if (Test-Path $stageInput) { Remove-Item $stageInput -Recurse -Force }
    if (Test-Path $stageImage) { Remove-Item $stageImage -Recurse -Force }
    New-Item -ItemType Directory -Path $stageInput, $stageImage, $distDir -Force | Out-Null

    Copy-Item $jarFile (Join-Path $stageInput "agenda-adv-javafx-1.0.0.jar")

    Write-Output "[2/4] Gerando app-image limpo..."
    & $jpackage `
        --type app-image `
        --name "AgendaAdv" `
        --app-version $Version `
        --vendor "AgendaAdv Advocacia" `
        --description "AgendaAdv - Gestao de Clientes e Credenciais Gov.br" `
        --icon (Join-Path $projectRoot "src\main\resources\icons\app_icon.ico") `
        --input $stageInput `
        --main-jar "agenda-adv-javafx-1.0.0.jar" `
        --main-class "br.adv.agenda.Launcher" `
        --java-options "--enable-native-access=ALL-UNNAMED" `
        --dest $stageImage
    if ($LASTEXITCODE -ne 0) { throw "jpackage app-image falhou com codigo $LASTEXITCODE" }

    Write-Output "[3/4] Aplicando win.norestart=true (UTF-8 sem BOM)..."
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

    Write-Output "[4/4] Gerando instalador MSI (Edicao Cliente)..."
    & $jpackage `
        --type msi `
        --name "AgendaAdv" `
        --app-version $Version `
        --vendor "AgendaAdv Advocacia" `
        --description "AgendaAdv - Gestao de Clientes e Credenciais Gov.br" `
        --icon (Join-Path $projectRoot "src\main\resources\icons\app_icon.ico") `
        --app-image (Join-Path $stageImage "AgendaAdv") `
        --win-per-user-install `
        --win-dir-chooser `
        --win-menu `
        --win-menu-group "AgendaAdv" `
        --win-shortcut `
        --win-upgrade-uuid "8F4B2C9A-5D1E-4A7B-9C3F-1E2D3C4B5A6F" `
        --dest $tempInstallerDir
    if ($LASTEXITCODE -ne 0) { throw "jpackage msi falhou com codigo $LASTEXITCODE" }

    $finalMsi = Join-Path $distDir "AgendaAdv-Cliente-$Version.msi"
    Copy-Item $generatedMsi $finalMsi -Force
    Write-Output "SUCESSO! Instalador do cliente gerado em: $finalMsi"
} finally {
    Pop-Location
}
