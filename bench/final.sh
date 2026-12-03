#!/bin/bash
export JAVA_HOME="/c/Program Files/Java/jdk-25.0.3"
cd "$(dirname "$0")/.."
out=bench-results/final
mkdir -p $out
rm -f $out/results.jsonl
run() {
  local r=$1 mode=$2 pack=$3 tag=$4
  local args=(-PbenchMode=$mode --console=plain)
  [ -n "$pack" ] && args+=("-PbenchPack=$pack" -PbenchWait=10)
  timeout 480 ./gradlew ${r}Client "${args[@]}" > "$out/$tag-$r.log" 2>&1
  echo "$tag $r exit $?"
  grep -h '\[bench\] {' "$out/$tag-$r.log" | sed "s/.*\[bench\] //; s/\"scene\":\"/\"test\":\"$tag\",\"scene\":\"/" >> $out/results.jsonl
}
run vesuvian quick "" plain1
run iris quick "" plain1
run iris quick "" plain2
run vesuvian quick "" plain2
run vesuvian pack "BSL_v10.1.8.zip" bsl
run iris pack "BSL_v10.1.8.zip" bsl
run iris pack "ComplementaryReimagined_r5.9.3.zip" complementary
run vesuvian pack "ComplementaryReimagined_r5.9.3.zip" complementary
echo all done
