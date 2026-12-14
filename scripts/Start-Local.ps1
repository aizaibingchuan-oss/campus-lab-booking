param(
    [switch]$Experiments,
    [switch]$ServicesOnly,
    [switch]$Rebuild,
    [switch]$RedisOnly
)

# 在自己的端口启动 MySQL、Redis 和原生 RocketMQ，仓库里的 schema.sql 由 Spring 启动时导入。
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $project '.runtime'
New-Item -ItemType Directory -Path $runtime -Force | Out-Null
$java = (Get-Command java.exe).Source
$mysql = (Get-Command mysql.exe).Source
$referenceRuntime = Join-Path (Split-Path -Parent $project) 'lab-device-booking/.runtime'
$serviceRuntime = if (Test-Path (Join-Path $referenceRuntime 'mysql-data/mysql')) { $referenceRuntime } else { $runtime }
$mysqlData = Join-Path $serviceRuntime 'mysql-data'
$wslRedisDir = '/var/tmp/lab-device-booking-practice-redis'
$rocketVersion = '5.5.1'
$rocketHome = Join-Path $serviceRuntime "rocketmq/rocketmq-all-$rocketVersion-bin-release"
# 本机 D 盘接近 Broker 的磁盘保护阈值。消息文件使用 C 盘的项目专用目录。
$rocketStore = Join-Path $env:LOCALAPPDATA 'CampusLabBooking/rocketmq-5.5.1-store'
New-Item -ItemType Directory -Path $rocketStore -Force | Out-Null
$rocketStoreConfig = $rocketStore.Replace('\','/')

function Test-LocalPort([int]$Port) {
    $socket = [Net.Sockets.TcpClient]::new()
    try {
        $connection = $socket.ConnectAsync('127.0.0.1', $Port)
        return $connection.Wait(800) -and $socket.Connected
    } catch {
        return $false
    } finally {
        $socket.Dispose()
    }
}

function Wait-LocalPort([int]$Port, [string]$Name) {
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if (Test-LocalPort $Port) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "$Name did not open port $Port. Check .runtime logs."
}

function Start-Logged([string]$File, [string[]]$Arguments, [string]$Label, [string]$Directory) {
    $process = Start-Process -FilePath $File -ArgumentList $Arguments -WorkingDirectory $Directory `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runtime "$Label.stdout.log") `
        -RedirectStandardError (Join-Path $runtime "$Label.stderr.log")
    $process.Id | Set-Content -LiteralPath (Join-Path $runtime "$Label.pid") -Encoding ascii
}

function Start-PracticeRedis {
    $ping = (& wsl.exe -d Ubuntu-22.04 --cd /tmp -- sh -lc 'redis-cli -p 16380 ping 2>/dev/null || true') -join ''
    if ($ping.Trim() -ne 'PONG') {
        & wsl.exe -d Ubuntu-22.04 --cd /tmp -- mkdir -p $wslRedisDir
        if ($LASTEXITCODE -ne 0) { throw '无法创建跟练 Redis 数据目录' }
        Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'redis-practice.conf') |
            & wsl.exe -d Ubuntu-22.04 --cd /tmp -- sh -c 'cat > /var/tmp/lab-device-booking-practice-redis/redis.conf'
        if ($LASTEXITCODE -ne 0) { throw '无法复制跟练 Redis 配置' }
        # 关闭继承的输入输出，WSL 调用可在 Redis 后台运行时正常返回。
        Start-Logged (Get-Command wsl.exe).Source @('-d', 'Ubuntu-22.04', '--cd', '/tmp', '--', `
            'redis-server', "$wslRedisDir/redis.conf") 'redis-wsl' $runtime
        Wait-LocalPort 16380 'Redis'
    }
    $actual = & wsl.exe -d Ubuntu-22.04 --cd /tmp -- redis-cli -p 16380 --raw CONFIG GET dir
    if ($LASTEXITCODE -ne 0 -or $actual -notcontains $wslRedisDir) {
        throw '16380 上的 Redis 数据目录与跟练实例不同'
    }
}
if ($RedisOnly) {
    Start-PracticeRedis
    return
}

if (-not (Test-LocalPort 13306)) {
    $mysqld = (Get-Command mysqld.exe).Source
    if (-not (Test-Path (Join-Path $mysqlData 'mysql'))) {
        $init = Start-Process -FilePath $mysqld -ArgumentList @('--no-defaults','--initialize-insecure',
            ('"--datadir=' + $mysqlData + '"'),'--console') -WindowStyle Hidden -Wait -PassThru `
            -RedirectStandardError (Join-Path $runtime 'mysql-init.log')
        if ($init.ExitCode -ne 0) { throw 'MySQL 初始化失败，查看 .runtime/mysql-init.log' }
    }
    Start-Logged $mysqld @('--no-defaults', ('"--datadir=' + $mysqlData + '"'), '--bind-address=127.0.0.1',
        '--port=13306', '--mysqlx=OFF', '--console') 'mysql' $runtime
    Wait-LocalPort 13306 'MySQL'
}
$actualData = & $mysql --no-defaults --protocol=TCP -h 127.0.0.1 -P 13306 -u root --raw -N -s -e 'SELECT @@datadir'
$expectedData = [IO.Path]::GetFullPath($mysqlData).TrimEnd('\','/')
if ($LASTEXITCODE -ne 0 -or -not $actualData -or $actualData.Trim().TrimEnd('\','/') -ne $expectedData) {
    throw '13306 上的 MySQL 数据目录与本项目不同，先检查端口。'
}
& $mysql --no-defaults --protocol=TCP -h 127.0.0.1 -P 13306 -u root -e 'CREATE DATABASE IF NOT EXISTS campus_lab_booking_practice DEFAULT CHARACTER SET utf8mb4'
if ($LASTEXITCODE -ne 0) { throw '项目数据库创建失败' }

Start-PracticeRedis

if (-not (Test-Path (Join-Path $rocketHome 'lib'))) {
    # 使用 Apache 发布包，校验 SHA-512 后再解压。
    $artifact = "rocketmq-all-$rocketVersion-bin-release.zip"
    $zip = Join-Path $runtime $artifact
    $base = "https://downloads.apache.org/rocketmq/$rocketVersion/$artifact"
    & curl.exe -fLsS --retry 2 --max-time 180 -o $zip $base
    if ($LASTEXITCODE -ne 0) {
        $base = "https://archive.apache.org/dist/rocketmq/$rocketVersion/$artifact"
        & curl.exe -fLsS --retry 2 --max-time 180 -o $zip $base
    }
    if ($LASTEXITCODE -ne 0) { throw 'RocketMQ 下载失败' }
    & curl.exe -fLsS --max-time 25 -o "$zip.sha512" "$base.sha512"
    if ($LASTEXITCODE -ne 0) { throw 'RocketMQ 校验文件下载失败' }
    $checksum = ((Get-Content "$zip.sha512" -Raw) -replace '\s','')
    if ($checksum -notmatch '[a-fA-F0-9]{128}' -or (Get-FileHash $zip -Algorithm SHA512).Hash -ne $Matches[0]) {
        throw 'RocketMQ SHA-512 校验失败'
    }
    Expand-Archive -LiteralPath $zip -DestinationPath (Join-Path $serviceRuntime 'rocketmq') -Force
}
$env:ROCKETMQ_HOME = $rocketHome
$classPath = "$rocketHome\conf;$rocketHome\lib\*"
$javaHome = $runtime.Replace('\','/')
$rocketArgs = @('-Xms128m','-Xmx384m','-XX:ActiveProcessorCount=4',
    '--add-opens=java.base/java.lang=ALL-UNNAMED','--add-opens=java.base/java.nio=ALL-UNNAMED',
    '--add-opens=java.base/sun.nio.ch=ALL-UNNAMED',('"-Duser.home=' + $javaHome + '"'),'-cp',('"' + $classPath + '"'))
$namesrvConfig = Join-Path $runtime 'namesrv.properties'
$brokerConfig = Join-Path $runtime 'broker.properties'
@('listenPort=19876','bindAddress=127.0.0.1') | Set-Content $namesrvConfig -Encoding ascii
@('brokerClusterName=LabCluster','brokerName=lab-broker','brokerId=0','brokerIP1=127.0.0.1',
    'brokerIP2=127.0.0.1','bindAddress=127.0.0.1','listenPort=10931','haListenPort=10932',
    'namesrvAddr=127.0.0.1:19876','brokerRole=ASYNC_MASTER','flushDiskType=SYNC_FLUSH',
    'autoCreateTopicEnable=true','autoCreateSubscriptionGroup=true','mapedFileSizeCommitLog=16777216',
    'mapedFileSizeConsumeQueue=300000','transactionTimeOut=3000','transactionCheckInterval=2000',
    'transactionCheckMax=8','enableAcl=false',"storePathRootDir=$rocketStoreConfig",
    "storePathCommitLog=$rocketStoreConfig/commitlog") | Set-Content $brokerConfig -Encoding ascii
if (-not (Test-LocalPort 19876)) {
    Start-Logged $java ($rocketArgs + @('org.apache.rocketmq.namesrv.NamesrvStartup','-c',
        ('"' + $namesrvConfig + '"'))) 'namesrv' $rocketHome
    Wait-LocalPort 19876 'RocketMQ NameServer'
}
if (-not (Test-LocalPort 10931)) {
    Start-Logged $java ($rocketArgs + @('org.apache.rocketmq.broker.BrokerStartup','-c',
        ('"' + $brokerConfig + '"'))) 'broker' $rocketHome
    Wait-LocalPort 10931 'RocketMQ Broker'
}

$topicsMarker = Join-Path $rocketStore 'lab-practice-topics.ready'
if (-not (Test-Path $topicsMarker)) {
    foreach ($topic in @('lab-booking-practice-commands','lab-booking-practice-results')) {
        & $java "-Duser.home=$javaHome" -cp $classPath org.apache.rocketmq.tools.command.MQAdminStartup updateTopic `
            -n 127.0.0.1:19876 -b 127.0.0.1:10931 -t $topic -r 4 -w 4 *> (Join-Path $runtime "topic-$topic.log")
        if ($LASTEXITCODE -ne 0 -or -not (Select-String 'create topic .* success' -Path (Join-Path $runtime "topic-$topic.log"))) {
            throw "RocketMQ topic $topic 初始化失败，检查 .runtime/topic 日志。"
        }
    }
    New-Item -ItemType File -Path $topicsMarker | Out-Null
}
if ($ServicesOnly) {
    Write-Output 'MySQL 13306，Redis 16380，RocketMQ NameServer 19876 / Broker 10931 已就绪。'
    return
}

$jar = Join-Path $project 'target/lab-device-booking-practice-0.0.1-SNAPSHOT.jar'
if (Test-LocalPort 18082) {
    if ($Rebuild) { throw '18082 上已有应用。先运行 Stop-Local.ps1，再重新构建。' }
    Write-Output '应用已运行：http://127.0.0.1:18082/swagger-ui/index.html'
    return
}
if ($Rebuild -or -not (Test-Path $jar)) {
    Push-Location $project
    try {
        mvn -B -ntp package
        if ($LASTEXITCODE -ne 0) { throw 'Maven 构建失败' }
    } finally { Pop-Location }
}

$envPath = Join-Path $runtime 'app.env.json'
if (-not (Test-Path $envPath)) {
    [ordered]@{
        LAB_PRACTICE_JWT_SECRET = [Guid]::NewGuid().ToString('N') + [Guid]::NewGuid().ToString('N')
        LAB_PRACTICE_ADMIN_PASSWORD = [Guid]::NewGuid().ToString('N')
    } | ConvertTo-Json | Set-Content -LiteralPath $envPath -Encoding utf8
}
$settings = Get-Content $envPath -Raw | ConvertFrom-Json
$env:LAB_PRACTICE_JWT_SECRET = $settings.LAB_PRACTICE_JWT_SECRET
$env:LAB_PRACTICE_ADMIN_PASSWORD = $settings.LAB_PRACTICE_ADMIN_PASSWORD
$env:LAB_PRACTICE_MQ_ENABLED = 'true'
$env:LAB_PRACTICE_EXPERIMENTS = $Experiments.IsPresent.ToString().ToLowerInvariant()
$env:LAB_PRACTICE_PENDING_TIMEOUT_MS = if ($Experiments) { '15000' } else { '120000' }
try {
    Start-Logged $java @('-Dfile.encoding=UTF-8',('"-Duser.home=' + $javaHome + '"'),
        '-XX:ActiveProcessorCount=6','-Xmx512m','-jar',('"' + $jar + '"')) 'app' $project
} finally {
    Remove-Item Env:LAB_PRACTICE_JWT_SECRET, Env:LAB_PRACTICE_ADMIN_PASSWORD -ErrorAction SilentlyContinue
}
$appProcessId = [int](Get-Content (Join-Path $runtime 'app.pid') -Raw).Trim()
$deadline = [DateTime]::UtcNow.AddSeconds(45)
while ([DateTime]::UtcNow -lt $deadline -and (Get-Process -Id $appProcessId -ErrorAction SilentlyContinue)) {
    try {
        $health = Invoke-RestMethod 'http://127.0.0.1:18082/api/health' -TimeoutSec 2
        if ($health.status -eq 'UP') {
            Write-Output 'Swagger http://127.0.0.1:18082/swagger-ui/index.html'
            return
        }
    } catch {
        # 应用正在初始化。等本进程就绪，退出时由日志提供具体原因。
    }
    Start-Sleep -Milliseconds 500
}
throw 'Spring Boot 初始化失败，检查 .runtime/app.stdout.log'
