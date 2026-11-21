$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!(Test-Path -LiteralPath '.env.ai-local')) { throw 'Create .env.ai-local from .env.ai-local.example first.' }
foreach ($line in [IO.File]::ReadAllLines((Join-Path $PSScriptRoot '.env.ai-local'))) {
    if ($line -match '^(V2_DB_PASSWORD|V2_DB_ROOT_PASSWORD|JWT_SECRET_BASE64|ANTHROPIC_API_KEY|ANTHROPIC_MODEL|NEWS_ENABLED|NEWS_PREVIEW_ENABLED|NEWS_DAILY_IMPORT_ENABLED)=(.*)$') {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
    }
}
if (!$env:V2_DB_PASSWORD -or !$env:V2_DB_ROOT_PASSWORD -or !$env:JWT_SECRET_BASE64) { throw 'Local DB/JWT settings are missing.' }
$jdk21 = 'C:\Program Files\Java\jdk-21.0.10'
if (Test-Path -LiteralPath "$jdk21\bin\java.exe") { $env:JAVA_HOME = $jdk21 }
if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to a Java 21 JDK.' }
# Do not inherit deployment profile/config settings from the calling shell.
$env:SPRING_PROFILES_ACTIVE = 'ai-local'
$env:SPRING_PROFILES_INCLUDE = ''
$env:SPRING_CONFIG_LOCATION = 'classpath:/'
$env:SPRING_CONFIG_ADDITIONAL_LOCATION = ''
$env:SPRING_CONFIG_IMPORT = ''
$env:SPRING_DATASOURCE_PASSWORD = $env:V2_DB_PASSWORD
docker --context desktop-linux compose --env-file .env.ai-local -f compose.ai-local.yml up -d --wait mysql
if ($LASTEXITCODE -ne 0) { throw 'Local MySQL did not become ready.' }
# Pin profile and DB destination even if this shell has old deployment variables.
.\gradlew.bat bootRun --no-daemon '--args=--spring.profiles.active=ai-local --spring.datasource.url=jdbc:mysql://127.0.0.1:13306/sebu_ai_local?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul&characterEncoding=UTF-8 --spring.datasource.username=sebu_ai_local --spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver --spring.flyway.locations=classpath:db/migration,classpath:db/ai-local --server.address=127.0.0.1 --server.port=18080'
if ($LASTEXITCODE -ne 0) { throw 'Backend exited with an error.' }
