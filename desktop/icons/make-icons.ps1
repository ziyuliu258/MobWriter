# 从 branding/mobwriter-app-icon.png 生成 windows.ico、icon.png、macos.icns。
# 只用 .NET 自带的 System.Drawing，在 Windows 上运行：
#   pwsh desktop/icons/make-icons.ps1
param([string]$Source = (Join-Path $PSScriptRoot '..\..\branding\mobwriter-app-icon.png'))
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$image = [System.Drawing.Image]::FromFile((Resolve-Path $Source).Path)

function New-Scaled([int]$Size) {
    $bitmap = [System.Drawing.Bitmap]::new($Size, $Size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $graphics.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
    # 边缘按镜像取样，缩小后不会出现一圈半透明
    $attributes = [System.Drawing.Imaging.ImageAttributes]::new()
    $attributes.SetWrapMode([System.Drawing.Drawing2D.WrapMode]::TileFlipXY)
    $target = [System.Drawing.Rectangle]::new(0, 0, $Size, $Size)
    $graphics.DrawImage($image, $target, 0, 0, $image.Width, $image.Height, [System.Drawing.GraphicsUnit]::Pixel, $attributes)
    $attributes.Dispose()
    $graphics.Dispose()
    return $bitmap
}

function Get-Png([int]$Size) {
    $bitmap = New-Scaled $Size
    $stream = [System.IO.MemoryStream]::new()
    $bitmap.Save($stream, [System.Drawing.Imaging.ImageFormat]::Png)
    $bitmap.Dispose()
    return , $stream.ToArray()
}

# ICO 里小尺寸用 DIB（老的编译器和资源管理器都认），256 用 PNG
function Get-Dib([int]$Size) {
    $bitmap = New-Scaled $Size
    $stream = [System.IO.MemoryStream]::new()
    $writer = [System.IO.BinaryWriter]::new($stream)
    $writer.Write([int]40)
    $writer.Write([int]$Size)
    $writer.Write([int]($Size * 2))
    $writer.Write([int16]1)
    $writer.Write([int16]32)
    foreach ($i in 1..6) { $writer.Write([int]0) }
    for ($y = $Size - 1; $y -ge 0; $y--) {
        for ($x = 0; $x -lt $Size; $x++) { $writer.Write([int]$bitmap.GetPixel($x, $y).ToArgb()) }
    }
    # 透明度在颜色里了，掩码全 0；每行按 4 字节对齐
    $maskRow = [int][Math]::Floor(($Size + 31) / 32) * 4
    $writer.Write([byte[]]::new($maskRow * $Size))
    $writer.Flush()
    $bitmap.Dispose()
    return , $stream.ToArray()
}

$sizes = 16, 20, 24, 32, 40, 48, 64, 128, 256
$frames = foreach ($size in $sizes) {
    [pscustomobject]@{ Size = $size; Data = $(if ($size -eq 256) { Get-Png $size } else { Get-Dib $size }) }
}
$ico = [System.IO.MemoryStream]::new()
$writer = [System.IO.BinaryWriter]::new($ico)
$writer.Write([int16]0)
$writer.Write([int16]1)
$writer.Write([int16]$frames.Count)
$offset = 6 + 16 * $frames.Count
foreach ($frame in $frames) {
    $side = [byte]($(if ($frame.Size -eq 256) { 0 } else { $frame.Size }))
    $writer.Write($side)
    $writer.Write($side)
    $writer.Write([byte]0)
    $writer.Write([byte]0)
    $writer.Write([int16]1)
    $writer.Write([int16]32)
    $writer.Write([int]$frame.Data.Length)
    $writer.Write([int]$offset)
    $offset += $frame.Data.Length
}
foreach ($frame in $frames) { $writer.Write([byte[]]$frame.Data) }
$writer.Flush()
[System.IO.File]::WriteAllBytes((Join-Path $PSScriptRoot 'windows.ico'), $ico.ToArray())

[System.IO.File]::WriteAllBytes((Join-Path $PSScriptRoot 'icon.png'), (Get-Png 512))

function Get-BigEndian([int]$Value) {
    $bytes = [System.BitConverter]::GetBytes($Value)
    [array]::Reverse($bytes)
    return , $bytes
}

$body = [System.IO.MemoryStream]::new()
foreach ($entry in @(@('ic07', 128), @('ic08', 256), @('ic09', 512), @('ic10', 1024))) {
    $png = Get-Png $entry[1]
    $body.Write([System.Text.Encoding]::ASCII.GetBytes($entry[0]), 0, 4)
    $body.Write((Get-BigEndian ($png.Length + 8)), 0, 4)
    $body.Write($png, 0, $png.Length)
}
$icns = [System.IO.MemoryStream]::new()
$icns.Write([System.Text.Encoding]::ASCII.GetBytes('icns'), 0, 4)
$icns.Write((Get-BigEndian ([int]$body.Length + 8)), 0, 4)
$body.WriteTo($icns)
[System.IO.File]::WriteAllBytes((Join-Path $PSScriptRoot 'macos.icns'), $icns.ToArray())

$image.Dispose()
Write-Host 'windows.ico、icon.png、macos.icns 已生成'
