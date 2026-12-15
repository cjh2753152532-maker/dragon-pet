$ErrorActionPreference='Stop'
$source = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'pet.ps1'))
foreach ($pair in @(@('function Read-Metrics','$historyPath ='),@('function Get-Metrics','[Windows.Media.RenderOptions]'))) {
    $start=$source.IndexOf($pair[0])
    . ([scriptblock]::Create($source.Substring($start,$source.IndexOf($pair[1],$start)-$start)))
}
$sessions = Join-Path $env:TEMP ("pet-test-"+[guid]::NewGuid())
[void](New-Item -ItemType Directory -Path $sessions)
$file=Join-Path $sessions 'rollout-test.jsonl'
$cache=@{}
$records=@{}
function Add-TokenHistory($entry) { $records[$entry.Id]=$entry }
function Update-Bubble($data) { $script:latest=$data.Round }
function Write-Event($payload) {
    $line=@{timestamp=[datetimeoffset]::UtcNow.ToString('o');type='event_msg';payload=$payload}|ConvertTo-Json -Depth 6 -Compress
    [IO.File]::AppendAllText($file,$line+"`n")
}
function Write-Usage($total) {
    Write-Event @{type='token_count';info=@{total_token_usage=@{total_tokens=$total};last_token_usage=@{total_tokens=100;input_tokens=90;cached_input_tokens=70;output_tokens=10}}}
}
function Assert-Scan($expected,$saved) {
    Request-Metrics
    if (!$live.Pending.AsyncWaitHandle.WaitOne(10000)) {throw 'timeout'}
    Request-Metrics
    if ($live.Worker.HadErrors) {throw $live.Worker.Streams.Error[0]}
    if (($latest.Input+$latest.Output) -ne $expected -or $records.Count -ne $saved) {throw "expected $expected/$saved got $($latest.Input+$latest.Output)/$($records.Count)"}
    "OK $expected tokens, $saved saved"
}
try {
    Write-Event @{type='task_started';turn_id='first'}
    Write-Usage 100
    Write-Event @{type='task_complete';turn_id='first'}
    Write-Event @{type='task_started';turn_id='second'}
    Write-Usage 100
    Write-Usage 200
    [IO.File]::AppendAllText($file,('x'*9MB)+"`n")
    Write-Usage 300
    Assert-Scan 200 1
    Write-Usage 300
    Write-Usage 400
    Assert-Scan 300 1
    Write-Event @{type='task_complete';turn_id='second'}
    Assert-Scan 300 2
    if ($latest.Seen -or $latest.Cached -ne 210) {throw 'wrong phase or cache'}
} finally {
    if ($live.Worker) {$live.Worker.Dispose()}
    if (Test-Path -LiteralPath $file) {Remove-Item -LiteralPath $file}
    Remove-Item -LiteralPath $sessions
}
