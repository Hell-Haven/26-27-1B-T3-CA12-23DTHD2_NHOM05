[CmdletBinding(PositionalBinding=$false)]
param(
    [Parameter(Position=0)][ValidateSet('build','setup','init','start','stop','kill','status','client','monitor','board','loadtest','verify','test')][string]$Command='status',
    [Parameter(Position=1)][string]$N='',
    [string[]]$Hosts=@('127.0.0.1','127.0.0.1','127.0.0.1'),
    [string]$ConfigDir='config', [string]$DataDir='data',
    [string]$BuildDir='build/classes', [string]$LogDir='logs',
    [int]$ClientPort=7000, [int]$PeerPort=7100,
    [Parameter(ValueFromRemainingArguments=$true)][string[]]$Extra
)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
[Console]::OutputEncoding=New-Object Text.UTF8Encoding($false)
$utf8=New-Object System.Text.UTF8Encoding($false)
if ($Command -notin @('kill','stop','status')) {
$candidates=@()
if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
$candidates += @(Get-ChildItem 'C:\Program Files\Java\jdk-21*' -Directory -ErrorAction SilentlyContinue | Select-Object -ExpandProperty FullName)
$jdk=$null
foreach ($candidate in $candidates) {
    if ((Test-Path "$candidate/release") -and ((Get-Content "$candidate/release") -match '^JAVA_VERSION="21[.\"]')) { $jdk=$candidate; break }
}
if (!$jdk) { throw 'Không tìm thấy JDK 21. Hãy đặt JAVA_HOME tới JDK 21.' }
$java=Join-Path $jdk 'bin/java.exe'
}
function Run-Java([string[]]$Arguments) { & $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' @Arguments; if ($LASTEXITCODE -ne 0) { throw "Java thất bại (mã $LASTEXITCODE)." } }
function Build {
    New-Item $BuildDir -ItemType Directory -Force | Out-Null
    $sources=@(Get-ChildItem src -Recurse -Filter '*.java' | ForEach-Object { '"'+($_.FullName.Replace('\','/'))+'"' })
    $list=Join-Path $BuildDir 'sources.txt'
    [IO.File]::WriteAllLines($list,$sources,$utf8)
    & "$jdk/bin/javac.exe" -encoding UTF-8 -d $BuildDir "@$list"
    if ($LASTEXITCODE -ne 0) { throw 'Biên dịch thất bại.' }
    Write-Host 'Đã biên dịch bằng JDK 21.'
}
function Setup {
    if ($Hosts.Count -eq 1) { $script:Hosts=$Hosts[0].Split(',') }
    if ($Hosts.Count -ne 3) { throw '-Hosts cần đúng 3 địa chỉ.' }
    New-Item $ConfigDir -ItemType Directory -Force | Out-Null
    $properties=Join-Path $ConfigDir 'cluster.properties'
    $store=Join-Path $ConfigDir 'cluster.p12'
    $created=$false
    if (!(Test-Path $properties)) {
        if (Test-Path $store) { throw 'Có khóa nhưng thiếu cluster.properties; khôi phục cấu hình cũ, không tạo đè khóa.' }
        $random=New-Object byte[] 24
        $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
        $rng.GetBytes($random)
        $password=[Convert]::ToBase64String($random)
        do { $rng.GetBytes($random); $adminPassword=[Convert]::ToBase64String($random) } while ($adminPassword -eq $password)
        $rng.Dispose()
        $lines=@(('keystore.password='+$password),('admin.password='+$adminPassword),'extendSeconds=30','demo=true','multicast=230.5.5.5:7400')
        foreach ($i in 1..3) { $lines += "server.$i=$($Hosts[$i-1]):$($ClientPort+$i):$($PeerPort+$i)" }
        # keytool đọc mật khẩu từ môi trường để không lộ trong dòng lệnh hay log.
        $env:AUCTION_STORE_PASSWORD=$password
        try {
            $ErrorActionPreference='Continue'; & "$jdk/bin/keytool.exe" -genkeypair -alias cluster -keyalg RSA -keysize 2048 -storetype PKCS12 -keystore $store -storepass:env AUCTION_STORE_PASSWORD -dname 'CN=Auction Nhom 05' -validity 3650 2> $null | Out-Null
            $ErrorActionPreference='Stop'; if ($LASTEXITCODE -ne 0) { throw 'Không tạo được khóa.' }
            [IO.File]::WriteAllLines($properties,$lines,$utf8)
            $created=$true
        } finally { Remove-Item Env:AUCTION_STORE_PASSWORD -ErrorAction SilentlyContinue }
    }
    if (!(Test-Path $store)) { throw 'Thiếu cluster.p12; cần khôi phục khóa cũ.' }
    $p=Read-Properties $properties
    if (!(Test-Path "$ConfigDir/server.crt")) {
        $env:AUCTION_STORE_PASSWORD=$p['keystore.password']
        try {
            $ErrorActionPreference='Continue'; & "$jdk/bin/keytool.exe" -exportcert -rfc -alias cluster -keystore $store -storepass:env AUCTION_STORE_PASSWORD -file "$ConfigDir/server.crt" 2> $null | Out-Null
            $ErrorActionPreference='Stop'; if ($LASTEXITCODE -ne 0) { throw 'Không xuất được chứng chỉ.' }
        } finally { Remove-Item Env:AUCTION_STORE_PASSWORD -ErrorAction SilentlyContinue }
    }
    if (!(Test-Path "$ConfigDir/client.properties")) {
        $lines=@('multicast='+$p['multicast'])
        foreach ($i in 1..3) { $parts=$p["server.$i"].Split(':'); $lines += "server.$i=$($parts[0]):$($parts[1])" }
        [IO.File]::WriteAllLines((Join-Path $ConfigDir 'client.properties'),$lines,$utf8)
    }
    $existing=@(1..3 | Where-Object { Test-Path "$DataDir/server$_" })
    # Chỉ lần tạo cấu hình cụm mới được cấp phiếu tự động; mất dữ liệu không phải là cụm mới.
    if ($created -and $existing.Count -eq 0) { Initialize-Data }
    Write-Host 'Cấu hình sẵn sàng; khóa và dữ liệu cũ được giữ nguyên. Mật khẩu admin nằm trong cluster.properties.'
}
function Initialize-Data {
    foreach ($i in 1..3) { Run-Java @('-cp',$BuildDir,'vn.nhom05.auction.server.AuctionServer',"$i",$ConfigDir,"$DataDir/server$i",'--init') }
}
function Init-NewCluster {
    if ($N) { throw 'Dùng init không kèm số server; lệnh này chỉ dành cho cụm mới hoàn toàn.' }
    if (!(Test-Path "$ConfigDir/cluster.properties")) { throw 'Cần cấu hình cụm trước khi init.' }
    foreach ($i in 1..3) {
        if ((Test-Path "$DataDir/server$i") -and @(Get-ChildItem "$DataDir/server$i" -Force).Count) { throw "Đã có dữ liệu tại $DataDir/server$i; từ chối init." }
    }
    Write-Host 'CHỈ dùng khi dựng cụm mới hoàn toàn. KHÔNG dùng để khôi phục máy bị mất dữ liệu.'
    if ((Read-Host 'Gõ TAO CUM MOI để xác nhận cấp quyền bỏ phiếu') -cne 'TAO CUM MOI') { throw 'Đã hủy init.' }
    if (!(Test-Path "$BuildDir/vn/nhom05/auction/server/AuctionServer.class")) { Build }
    Initialize-Data
    Write-Host 'Đã khởi tạo quyền bỏ phiếu cho cụm mới.'
}
function Read-Properties([string]$Path) {
    $result=@{}
    foreach ($line in Get-Content $Path) { if ($line -match '^([^#=]+)=(.*)$') { $result[$matches[1].Trim()]=$matches[2].Trim() } }
    return $result
}
function Owned-Process([int]$IdNumber) {
    $file="$LogDir/server$IdNumber.pid.json"
    if (!(Test-Path $file)) { return $null }
    $saved=Get-Content $file -Raw | ConvertFrom-Json
    $process=Get-Process -Id $saved.pid -ErrorAction SilentlyContinue
    if ($process -and $process.StartTime.ToUniversalTime().Ticks.ToString() -eq $saved.started) { return $process }
    return $null
}
function Start-Servers {
    if (!(Test-Path "$BuildDir/vn/nhom05/auction/server/AuctionServer.class")) { Build }
    Setup
    New-Item $LogDir -ItemType Directory -Force | Out-Null
    $p=Read-Properties "$ConfigDir/cluster.properties"
    foreach ($i in $ids) {
        if (Owned-Process $i) { Write-Host "Server $i đã chạy."; continue }
        if (!(Test-Path "$DataDir/server$i/vote.properties")) { Write-Host "Server $i thiếu nhật ký: khởi động để chép lại dữ liệu, chưa có quyền bỏ phiếu; không tự --init." }
        $arguments=@('-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',('"'+[IO.Path]::GetFullPath($BuildDir)+'"'),'vn.nhom05.auction.server.AuctionServer',"$i",('"'+[IO.Path]::GetFullPath($ConfigDir)+'"'),('"'+[IO.Path]::GetFullPath("$DataDir/server$i")+'"'))
        $process=Start-Process $java -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput "$LogDir/server$i.out.log" -RedirectStandardError "$LogDir/server$i.err.log"
        @{pid=$process.Id;started=$process.StartTime.ToUniversalTime().Ticks.ToString()} | ConvertTo-Json | Set-Content "$LogDir/server$i.pid.json"
        $parts=$p["server.$i"].Split(':'); $ready=$false
        foreach ($attempt in 1..60) {
            if ($process.HasExited) { throw "Server $i dừng; xem $LogDir/server$i.err.log" }
            $socket=New-Object Net.Sockets.TcpClient
            try { $task=$socket.ConnectAsync($parts[0],[int]$parts[1]); if ($task.Wait(300) -and $socket.Connected) { $ready=$true; break } } catch {} finally { $socket.Dispose() }
            Start-Sleep -Milliseconds 200
        }
        if (!$ready) { throw "Server $i chưa sẵn sàng; xem log." }
        Write-Host "Server $i sẵn sàng, PID $($process.Id)."
    }
}
if ($Command -in @('start','stop','kill','status') -and $N -and $N -notmatch '^[1-3]$') { throw 'Số server phải từ 1 đến 3.' }
$ids=if (!$N) { @(1,2,3) } else { @($N) }
switch ($Command) {
    build { Build }
    setup { if (!(Test-Path "$BuildDir/vn/nhom05/auction/server/AuctionServer.class")) { Build }; Setup }
    init { Init-NewCluster }
    start { Start-Servers }
    stop { foreach ($i in $ids) { $process=Owned-Process $i; if ($process) { Stop-Process -Id $process.Id; Write-Host "Đã dừng server $i." } else { Write-Host "Server $i không có tiến trình khớp hồ sơ." } } }
    kill { if (!$N) { throw 'Dùng kill N, N từ 1 đến 3.' }; $process=Owned-Process $N; if ($process) { Stop-Process -Id $process.Id -Force; Write-Host "Đã tắt đột ngột server $N." } }
    status { foreach ($i in $ids) { $process=Owned-Process $i; if ($process) { Write-Host "Server $i đang chạy, PID $($process.Id)." } else { Write-Host "Server $i đã tắt hoặc không do script quản lý." } } }
    test {
        Build
        $tests=@(Get-ChildItem test -Recurse -Filter '*.java')
        if ($tests.Count) {
            $list=Join-Path $BuildDir 'tests.txt'; [IO.File]::WriteAllLines($list,@($tests | ForEach-Object { '"'+($_.FullName.Replace('\','/'))+'"' }),$utf8)
            & "$jdk/bin/javac.exe" -encoding UTF-8 -cp $BuildDir -d $BuildDir "@$list"
            if ($LASTEXITCODE -ne 0) { throw 'Biên dịch test thất bại.' }
            $failed=@()
            $results=@()
            foreach ($file in $tests) {
                $text=Get-Content $file.FullName -Raw
                if ($file.BaseName -notlike '*Test' -or ($N -and $file.BaseName -ne $N) -or $text -notmatch 'static\s+void\s+main\s*\(') { continue }
                $package=[regex]::Match($text,'package\s+([\w.]+)').Groups[1].Value
                $watch=[Diagnostics.Stopwatch]::StartNew()
                $passed=$true
                try { Run-Java @('-ea',('-Dtest.work='+(Join-Path (Split-Path ([IO.Path]::GetFullPath($BuildDir)) -Parent) 'tests')),'-cp',$BuildDir,"$package.$($file.BaseName)") }
                catch { $passed=$false; $failed += $file.BaseName; Write-Host $_ }
                $watch.Stop()
                $seconds=[Math]::Round($watch.Elapsed.TotalSeconds,3)
                $results += [pscustomobject]@{Class=$file.BaseName;Passed=$passed;Seconds=$seconds}
                Write-Host "TEST $($file.BaseName): đạt=$passed, $seconds giây."
            }
            $results | Export-Csv -LiteralPath (Join-Path (Split-Path ([IO.Path]::GetFullPath($BuildDir)) -Parent) 'test-results.csv') -NoTypeInformation -Encoding UTF8
            if ($N -and !($tests | Where-Object { $_.BaseName -eq $N })) { throw "Không tìm thấy lớp test $N." }
            if ($failed.Count) { throw ('Test thất bại: '+($failed -join ', ')) }
        }
    }
    default {
        if (!(Test-Path "$BuildDir/vn/nhom05/auction/server/AuctionServer.class")) { Build }
        $class=@{client='client.ClientApp';monitor='client.MonitorApp';board='client.PriceBoardApp';loadtest='tools.LoadTest';verify='tools.VerifyLog'}[$Command]
        $arguments=@('-cp',$BuildDir,"vn.nhom05.auction.$class")
        if ($Command -in @('client','monitor','board')) { $arguments += "$ConfigDir/client.properties" }
        if ($Command -eq 'client') { $arguments += "$ConfigDir/server.crt" }
        if ($Command -eq 'loadtest' -and !$N -and !$Extra) { $arguments += @('300','5',$ConfigDir) }
        if ($Command -eq 'verify' -and !$N -and !$Extra) { foreach ($i in 1..3) { $arguments += "$DataDir/server$i" } }
        if ($N) { $arguments += $N }
        $arguments += $Extra
        if ($Command -eq 'verify') {
            # Công cụ đã báo lỗi bằng tiếng Việt; chỉ chuyển mã thoát, không thêm lỗi PowerShell.
            & $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' @arguments
            exit $LASTEXITCODE
        }
        if ($Command -eq 'loadtest') {
            $self=[Diagnostics.Process]::GetCurrentProcess()
            $previousPriority=$self.PriorityClass
            try {
                # Java con kế thừa ưu tiên thấp hơn, để cửa sổ điều khiển còn phản hồi khi giữ tải.
                $self.PriorityClass=[Diagnostics.ProcessPriorityClass]::BelowNormal
                Run-Java $arguments
            } finally { $self.PriorityClass=$previousPriority }
        } else { Run-Java $arguments }
    }
}
