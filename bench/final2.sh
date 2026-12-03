#!/bin/bash
export JAVA_HOME="/c/Program Files/Java/jdk-25.0.3"
cd "$(dirname "$0")/.."
out=bench-results/final
for r in iris vesuvian; do
  timeout 480 ./gradlew ${r}Client -PbenchMode=quick --rerun --console=plain > "$out/plain2-$r.log" 2>&1
  echo "plain2 $r exit $?"
  grep -h '\[bench\] {' "$out/plain2-$r.log" | sed "s/.*\[bench\] //; s/\"scene\":\"/\"test\":\"plain2\",\"scene\":\"/" >> $out/results.jsonl
done
rm -rf bench/run-sodium/saves/benchworld
cp -r bench/world-template/benchworld bench/run-sodium/saves/benchworld
timeout 480 ./gradlew :bench:runSodium -PbenchMode=quick --console=plain > "$out/sodium-only.log" 2>&1
echo "sodium-only exit $?"
grep -h '\[bench\] {' "$out/sodium-only.log" | sed "s/.*\[bench\] //; s/\"scene\":\"/\"test\":\"sodiumonly\",\"scene\":\"/" >> $out/results.jsonl
echo all done
