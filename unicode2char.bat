@echo off
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -Command "iex ((Get-Content -LiteralPath '%~f0' -Raw) -split ('#PS' + 'START#'))[1]"
exit /b

#PSSTART#
$pairRe   = '\\u([dD][89abAB][0-9a-fA-F]{2})\\u([dD][cdefCDEF][0-9a-fA-F]{2})'
$singleRe = '\\u([0-9a-fA-F]{4})'
$utf8 = New-Object System.Text.UTF8Encoding($false)
$count = 0
Get-ChildItem -Path . -Recurse -Filter *.java -File | ForEach-Object {
  $t = [IO.File]::ReadAllText($_.FullName, [Text.Encoding]::UTF8)
  $new = [regex]::Replace($t, $pairRe,   { param($m) [char]::ConvertFromUtf32([Convert]::ToInt32($m.Groups[1].Value + $m.Groups[2].Value, 16)) })
  $new = [regex]::Replace($new, $singleRe, { param($m) [char]::ConvertFromUtf32([Convert]::ToInt32($m.Groups[1].Value, 16)) })
  if ($new -ne $t) {
    Copy-Item -LiteralPath $_.FullName -Destination ($_.FullName + '.bak') -Force
    [IO.File]::WriteAllText($_.FullName, $new, $utf8)
    $count++
    Write-Host ("[OK] " + $_.FullName)
  }
}
Write-Host ""
Write-Host ("done, modified files: " + $count)
