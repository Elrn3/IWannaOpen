# Compares the pictures that the GameMaker: Studio 1.4 reference test draws in IWannaOpen's runner
# (results/reftest_ours/draw8_*.png) with the real runner's (OpenGMK/gmsref/expected/). Prints how many pixels differ
# in each one, and how many did when they were last looked at one by one. scripts/gms-reftest.sh runs this at its end.
#
# The pixels that are left are ones where the picture depends on the graphics card, not on GameMaker: a point exactly
# between two pixels of a sprite, a pixel exactly on a slanted edge, a colour rounded up or down. The real pictures
# were drawn by an NVIDIA GeForce RTX 4060 with Direct3D. On another card, the numbers for ours can be a bit different.
#
#   -Picture draw8_1   lists the cells (40x40 pixels, numbered from the top left, row by row) that differ in one picture.
#                      What's drawn in each is in OpenGMK/gmsref/reference.txt
#   -SmallPc           compares the pictures that the real runner drew in the small PC (results/reftest_pc)
param([string]$Picture = '', [switch]$SmallPc)

$root = Split-Path -Parent $PSScriptRoot
$real = Join-Path $root 'OpenGMK\gmsref\expected'
$ours = Join-Path $root 'results\reftest_ours'
$known = @{
    draw8_1 = 615; draw8_2 = 99; draw8_3 = 15; draw8_4 = 147; draw8_5 = 16; draw8_6 = 116; draw8_tiled1 = 2722
    draw8_tiled2 = 667; draw8_tiled4 = 66; draw8_view2 = 66; draw8_view3 = 122; draw8_view4 = 15; draw8_view6 = 133
    draw8_9ages1 = 6; draw8_9colours = 869; draw8_9ortho1 = 3; draw8_9window1 = 2; draw8_9window2 = 67
}
if ($SmallPc) {
    $ours = Join-Path $root 'results\reftest_pc'
    $known = @{ draw8_4 = 6; draw8_9colours = 22; draw8_9ortho1 = 2 }
}

Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

public static class Pictures {
    static int[] Load(string path, out int width, out int height) {
        using (var bitmap = new Bitmap(path)) {
            width = bitmap.Width;
            height = bitmap.Height;
            var pixels = new int[width * height];
            var data = bitmap.LockBits(new Rectangle(0, 0, width, height), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
            Marshal.Copy(data.Scan0, pixels, 0, pixels.Length);
            bitmap.UnlockBits(data);
            return pixels;
        }
    }

    /// The pixels that differ in each cell, by its number; null if the sizes differ
    public static SortedDictionary<int, int> Compare(string first, string second, int cell) {
        int width, height, width2, height2;
        var a = Load(first, out width, out height);
        var b = Load(second, out width2, out height2);
        if (width != width2 || height != height2) return null;
        var cells = new SortedDictionary<int, int>();
        int columns = (width + cell - 1) / cell;
        for (int i = 0; i < a.Length; i++) {
            if (a[i] == b[i]) continue;
            int at = i / width / cell * columns + i % width / cell;
            int count;
            cells.TryGetValue(at, out count);
            cells[at] = count + 1;
        }
        return cells;
    }
}
'@

$total = 0
$more = @()
$line = @()
foreach ($file in Get-ChildItem -LiteralPath $real -Filter 'draw8_*.png' | Sort-Object Name) {
    $name = $file.BaseName
    if ($Picture -and $name -ne $Picture) { continue }
    $mine = Join-Path $ours $file.Name
    if (-not (Test-Path -LiteralPath $mine)) { $line += "${name}:missing"; $more += $name; continue }
    $cells = [Pictures]::Compare($file.FullName, $mine, 40)
    if ($null -eq $cells) { $line += "${name}:another size"; $more += $name; continue }
    $count = [int]($cells.Values | Measure-Object -Sum).Sum
    $total += $count
    $line += "$($name.Substring(6)):$count"
    if ($count -gt [int]$known[$name]) { $more += "$name ($count pixels, $([int]$known[$name]) before)" }
    if ($Picture) { ($cells.GetEnumerator() | ForEach-Object { "cell $($_.Key): $($_.Value) pixels" }) -join "`n" }
}
$line -join ' '
"differing pixels: $total ($(($known.Values | Measure-Object -Sum).Sum) before)"
if ($more) { "MORE DIFFERENT THAN BEFORE: $($more -join ', ')" }
