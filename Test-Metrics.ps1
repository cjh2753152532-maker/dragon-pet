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
    Write-Event @{type='task_started';turn_id='third'}
    Write-Usage 500
    Write-Usage 500
    Assert-Scan 100 2
    Write-Event @{type='turn_aborted';turn_id='other'}
    Write-Usage 600
    Write-Event @{type='turn_aborted';turn_id='third'}
    Write-Event @{type='task_complete';turn_id='third'}
    Assert-Scan 200 3
    if (!$latest.Aborted -or $records.third.Cached -ne 140) {throw 'aborted usage'}
    Write-Event @{type='task_started';turn_id='empty'}
    Write-Event @{type='turn_aborted'}
    Assert-Scan 200 3
    Write-Event @{type='task_started';turn_id='fourth'}
    Write-Usage 700
    Write-Event @{type='turn_aborted'}
    Assert-Scan 100 4
    $full=Read-Metrics (Get-Item $file) -Full
    if ($full.Rounds.Count -ne 4 -or !$full.Round.Aborted -or $full.Round.Input -ne 90) {throw 'full import'}
    # A busy interval with only review activity used to push real usage out.
    foreach ($i in 1..40) {
        $review=Join-Path $sessions "rollout-review-$i.jsonl"
        $event=@{timestamp=[datetimeoffset]::UtcNow.ToString('o');type='event_msg';payload=@{type='task_started';turn_id="review-$i";turn_attribution=@{turn_trigger='guardian_review'}}}
        [IO.File]::WriteAllText($review,($event|ConvertTo-Json -Depth 6 -Compress)+"`n")
        [IO.File]::SetLastWriteTimeUtc($review,[datetime]::UtcNow.AddMinutes(1))
    }
    $cache=@{}
    $scan=Get-Metrics
    if ($scan.Round.Id -ne 'fourth') {throw 'background logs hid the latest user turn'}
    Write-Event @{type='task_started';turn_id='fifth'}
    Write-Usage 800
    $scan=Get-Metrics
    if ($scan.Round.Id -ne 'fifth' -or $scan.Round.Input -ne 90) {throw 'missed live turn outside newest 24'}
    'OK user turn visible behind 40 newer background files'
} finally {
    foreach ($i in 1..40) {
        $review=Join-Path $sessions "rollout-review-$i.jsonl"
        if (Test-Path -LiteralPath $review) {Remove-Item -LiteralPath $review}
    }
    if ($live.Worker) {$live.Worker.Dispose()}
    if (Test-Path -LiteralPath $file) {Remove-Item -LiteralPath $file}
    Remove-Item -LiteralPath $sessions
}
