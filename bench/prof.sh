#!/bin/bash
export JAVA_HOME="/c/Program Files/Java/jdk-25.0.3"
cd "$(dirname "$0")/.."
out=bench-results/${1:-prof}
mkdir -p $out
rm -f $out/results.jsonl
run() {
  local mode=$1 pack=$2 tag=$3
  local args=(-PbenchMode=$mode --rerun --console=plain "-Pvargs=-Dvesuvian.profile=true")
  [ -n "$pack" ] && args+=("-PbenchPack=$pack" -PbenchWait=10)
  timeout 480 ./gradlew vesuvianClient "${args[@]}" > "$out/$tag.log" 2>&1
  echo "$tag exit $?"
  grep -h '\[bench\] {' "$out/$tag.log" | sed "s/.*\[bench\] //; s/\"scene\":\"/\"test\":\"$tag\",\"scene\":\"/" >> $out/results.jsonl
}
run quick "" plain
run pack "BSL_v10.1.8.zip" bsl
run pack "ComplementaryReimagined_r5.9.3.zip" complementary
echo all done
