param([string]$Root = "bench-results\packs")
Add-Type -AssemblyName System.Drawing
$shots = 'pack_view', 'pack_down', 'pack_arena'
foreach ($dir in Get-ChildItem $Root -Directory) {
	$w = 640; $h = 360
	$img = New-Object System.Drawing.Bitmap ($w * 2 + 10), (($h + 4) * $shots.Count + 30)
	$g = [System.Drawing.Graphics]::FromImage($img)
	$g.Clear([System.Drawing.Color]::Black)
	$font = New-Object System.Drawing.Font 'Arial', 14
	$g.DrawString("Vesuvian - $($dir.Name)", $font, [System.Drawing.Brushes]::White, 8, 4)
	$g.DrawString("Iris + Sodium", $font, [System.Drawing.Brushes]::White, ($w + 18), 4)
	$row = 0
	foreach ($s in $shots) {
		$col = 0
		foreach ($r in 'vesuvian', 'iris') {
			$f = Join-Path $dir.FullName "$r\$s.png"
			if (Test-Path $f) {
				$src = [System.Drawing.Bitmap]::FromFile($f)
				$g.DrawImage($src, (New-Object System.Drawing.Rectangle ($col * ($w + 10)), (30 + $row * ($h + 4)), $w, $h))
				$src.Dispose()
			}
			$col++
		}
		$row++
	}
	$img.Save((Join-Path $Root "$($dir.Name).png"))
	$g.Dispose(); $img.Dispose()
}
"ok"
