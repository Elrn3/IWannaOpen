#!/bin/bash
# Runs the GameMaker: Studio 1.4 reference test (OpenGMK/gmsref/reference.txt) in IWannaOpen's runner and compares
# its log with the real runner's (OpenGMK/gmsref/expected/), group by group. Prints how many of the real one's lines
# are missing from ours in each (11 are left: alpha9 6, blend9 4 and misc9 1; see docs/gamemaker-studio.md).
# The pictures the test draws (draw8_*.png) are compared with the real runner's too (see scripts/compare-pictures.ps1).
#
# The test game is testgames/gms_reference_test: data.win built by gmsref, next to a game's exe that holds the real
# runner (Crimson Needle 3's). Our runner is run on it with run-test.ps1; its logs go to results/reftest_ours/.
# To see one group's differences:  diff <(grep "^collide " OpenGMK/gmsref/expected/reftest.txt | sed "s/\r$//") \
#                                       <(grep "^collide " results/reftest_ours/reftest.txt | sed "s/\r$//")
#
# gms-reftest.sh real   runs the exe itself, the real runner, in the small PC that's made for YYC games (see docs/yyc.md)
#                       and compares that: no line is different, and 30 pixels are. It takes a bit more than a minute.
#                       What's added to the test can be tried this way, without having Windows run the exe. Its logs go
#                       to results/reftest_pc/.
cd "$(dirname "$0")/.." || exit 1
T=testgames/gms_reference_test
R=OpenGMK/gmsref/expected
if [ "$1" = real ]; then
  O=results/reftest_pc
  L=$T/AppData/Local/iwannaopen_reftest # where the real runner saves, as the small PC has it
  rm -f $L/* $O/draw8_*.png
  GM8DEV_PC=1 powershell -NoProfile -ExecutionPolicy Bypass -File scripts/run-test.ps1 -GameExe "$T/CrimsonNeedle3.exe" -Name reftest_pc -Shots 1 -Exit 1000000 -DummyDlls -DummyAudio -TimeoutSec 400 > /dev/null 2>&1
  mv -f $L/reftest.txt $L/reftest2.txt $L/reftest_time.txt $L/draw8_*.png $O/ 2>/dev/null
  rm -f $L/*
  (cd $T && rmdir -p AppData/Local/iwannaopen_reftest 2>/dev/null)
else
  O=results/reftest_ours
  rm -f $T/reftest.txt $T/reftest2.txt $T/reftest_restart.txt $T/reftest.ini $T/reftest_text.txt $T/reftest_time.txt $T/keys5.txt $T/secure9.dat $T/binary9.dat $T/draw8_*.png $O/draw8_*.png
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/run-test.ps1 -GameExe "$T/CrimsonNeedle3.exe" -Name reftest_ours -Shots 1 -Exit 1500 -DummyAudio > /dev/null 2>&1
  mv -f $T/reftest.txt $T/reftest2.txt $T/reftest_time.txt $T/draw8_*.png $O/ 2>/dev/null
fi
grep -v "^\s*>" $O/stderr.txt | grep -iv "launching game\|creating graphics\|devtest\]\|drawing with\|can't be opened" | head -5
total=0
for g in $(sed "s/\r$//" < $R/reftest.txt | awk '!seen[$1]++ {print $1}'); do
  n=$(diff <(grep "^$g " $R/reftest.txt | sed "s/\r$//") <(grep "^$g " $O/reftest.txt | sed "s/\r$//") | grep -c "^<")
  total=$((total + n))
  printf "%s:%s " $g $n
done
n2=$(diff <(sed "s/\r$//" < $R/reftest2.txt) <(sed "s/\r$//" < $O/reftest2.txt) | grep -c "^<")
extra=$(($(wc -l < $O/reftest.txt) - $(wc -l < $R/reftest.txt)))
echo; echo "differing lines: $total of $(wc -l < $R/reftest.txt) (+ $n2 in reftest2; $extra lines more than the real one)"
if [ "$1" = real ]; then
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/compare-pictures.ps1 -SmallPc | tail -n +2
else
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/compare-pictures.ps1 | tail -n +2
fi
