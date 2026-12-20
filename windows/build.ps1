param(
    [ValidateSet("Debug", "Release")]
    [string]$Configuration = "Release",
    [switch]$Test,
    [switch]$Publish
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$app = Join-Path $root "src\NovaPilot.Windows\NovaPilot.Windows.csproj"
$tests = Join-Path $root "tests\NovaPilot.Tests\NovaPilot.Tests.csproj"

if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) {
    throw "未找到 dotnet 命令。请先安装 .NET 8 SDK，并把 dotnet 加入 PATH。"
}

Write-Host "== 构建星控 Nova Windows ($Configuration) =="
dotnet build $app -c $Configuration --nologo -v:minimal
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if ($Test) {
    Write-Host "== 运行自动化测试 =="
    dotnet run --project $tests -c $Configuration
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

if ($Publish) {
    Write-Host "== 发布 win-x64（依赖 .NET 8 Desktop Runtime）=="
    dotnet publish $app -c $Configuration -r win-x64 --self-contained false -o (Join-Path $root "publish\win-x64") --nologo -v:minimal
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

Write-Host "完成。"