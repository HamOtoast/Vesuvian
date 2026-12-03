#!/bin/bash
export JAVA_HOME="/c/Program Files/Java/jdk-25.0.3"
cd "$(dirname "$0")/.."
out_name=${1:-prof}
out=bench-results/$out_name
shift
mkdir -p $out
for spec in "$@"; do
  r=${spec%%:*}; rest=${spec#*:}; tag=${rest%%:*}; pack=${rest#*:}; mode=${MODE:-pack}
  args=(--rerun --console=plain "-Pvargs=-Dvesuvian.profile=true ${VARGS:-}")
  if [ "$pack" = "-" ]; then args+=(-PbenchMode=${MODE:-quick}); else args+=(-PbenchMode=$mode "-PbenchPack=$pack" -PbenchWait=10); fi
  rm -rf bench-results/shots/$r
  timeout 900 ./gradlew ${r}Client "${args[@]}" > "$out/$r-$tag.log" 2>&1
  echo "$r $tag exit $?"
  rm -rf "bench-results/shots/$out_name-$r-$tag"; [ -d bench-results/shots/$r ] && mv bench-results/shots/$r "bench-results/shots/$out_name-$r-$tag"
done
echo all done
