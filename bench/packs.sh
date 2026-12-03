#!/bin/bash
export JAVA_HOME="/c/Program Files/Java/jdk-25.0.3"
cd "$(dirname "$0")/.."
mkdir -p bench-results/packs
mv bench-results/results.jsonl "bench-results/invalid/before-packs-$(date +%s).jsonl" 2>/dev/null
for pack in "Sildur's Vibrant Shaders v2.02 Extreme.zip" "BSL_v10.1.8.zip" "ComplementaryReimagined_r5.9.3.zip" "ComplementaryUnbound_r5.9.3.zip" "Bliss_v2.1.2_(Chocapic13_Shaders_edit).zip"; do
  short=$(echo "$pack" | sed 's/[^A-Za-z]//g' | cut -c1-24)
  for r in vesuvian iris; do
    rm -rf "bench-results/shots/$r"
    timeout 420 ./gradlew ${r}Client -PbenchMode=pack "-PbenchPack=$pack" -PbenchWait=12 --console=plain > "bench-results/packs/$short-$r.log" 2>&1
    echo "$short $r exit $?"
    mkdir -p "bench-results/packs/$short/$r"
    cp bench-results/shots/$r/pack_*.png "bench-results/packs/$short/$r/" 2>/dev/null
    grep -h '\[bench\] {' "bench-results/packs/$short-$r.log" | sed "s/.*\[bench\] //; s/\"scene\":\"/\"pack\":\"$short\",\"scene\":\"/" >> bench-results/packs/results.jsonl
  done
done
echo all done
