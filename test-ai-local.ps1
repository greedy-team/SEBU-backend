$ErrorActionPreference = 'Stop'
$jdk21 = 'C:\Program Files\Java\jdk-21.0.10'
if (Test-Path -LiteralPath "$jdk21\bin\java.exe") { $env:JAVA_HOME = $jdk21 }
if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to a Java 21 JDK.' }
# An ASCII drive alias avoids this PC's Gradle test-worker Unicode path issue.
$letter = @('S','T','U','V','W','X','Y','Z') | Where-Object { !(Test-Path "${_}:\") } | Select-Object -First 1
if (!$letter) { throw 'No free drive letter for the temporary test path.' }
$drive = "${letter}:"
subst $drive $PSScriptRoot
if ($LASTEXITCODE -ne 0) { throw 'Could not create the temporary test path.' }
try {
    Push-Location "${drive}\"
    try {
        .\gradlew.bat test --tests com.sebu.backend.global.local.AiLocalConfigurationTest --tests 'com.sebu.backend.news.News*Test' --no-daemon
        if ($LASTEXITCODE -ne 0) { throw 'Local isolation tests failed.' }
    } finally { Pop-Location }
} finally { subst $drive /D }
