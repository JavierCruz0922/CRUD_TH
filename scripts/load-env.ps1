$ErrorActionPreference = 'Stop'

$repositoryRoot = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $repositoryRoot '.env'
$allowedNames = @(
    'RH_DB_URL',
    'RH_DB_USER',
    'RH_DB_PASSWORD',
    'RH_SERVER_HOST',
    'RH_SERVER_PORT',
    'RH_CLIENT_HOST',
    'RH_CLIENT_PORT',
    'RH_CONFIG_FILE',
    'RH_CLIENT_CONFIG_FILE'
)

if (-not (Test-Path -LiteralPath $envFile -PathType Leaf)) {
    throw 'No existe .env. Copia .env.example a .env y completa los valores locales.'
}

$loadedCount = 0
foreach ($line in Get-Content -LiteralPath $envFile) {
    $trimmedLine = $line.Trim()
    if ($trimmedLine.Length -eq 0 -or $trimmedLine.StartsWith('#')) {
        continue
    }

    $separator = $trimmedLine.IndexOf('=')
    if ($separator -le 0) {
        throw 'Formato .env no válido; se esperaba NOMBRE=valor.'
    }

    $name = $trimmedLine.Substring(0, $separator).Trim()
    if ($allowedNames -notcontains $name) {
        throw "Variable no permitida en .env: $name"
    }

    $value = $trimmedLine.Substring($separator + 1).Trim()
    if ($value.Length -ge 2) {
        $startsQuoted = $value[0] -eq '"' -and $value[$value.Length - 1] -eq '"'
        $startsSingleQuoted = $value[0] -eq "'" -and $value[$value.Length - 1] -eq "'"
        if ($startsQuoted -or $startsSingleQuoted) {
            $value = $value.Substring(1, $value.Length - 2)
        }
    }

    Set-Item -Path "Env:$name" -Value $value
    $loadedCount++
}

Write-Output "Loaded $loadedCount allowed environment settings; values were not displayed."
