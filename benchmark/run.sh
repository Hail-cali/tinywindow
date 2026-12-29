#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
echo "Benchmark builds and Redis log: $work" >&2
export JAVA_HOME="${JAVA_HOME:?Set JAVA_HOME to a JDK 17 installation}"
port=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
# Replay the historical lock-order experiment against its original baseline.
for variant in current moved; do
    dest="$work/$variant"
    mkdir "$dest"
    git archive "${REVISION:-5080297}" core kotlin | tar -x -C "$dest"
    mkdir "$dest/benchmark"
    cp -R benchmark/src benchmark/*.gradle.kts "$dest/benchmark/"
    if [[ "$variant" == moved ]]; then
        patch -d "$dest" -p1 <benchmark/dispatch.patch >&2
    fi
    "$dest/kotlin/gradlew" -p "$dest/benchmark" installDist >"$work/$variant.log" 2>&1 || {
        tail -40 "$work/$variant.log" >&2
        exit 1
    }
done
redis-server --bind 127.0.0.1 --port "$port" --dir "$work" --save '' --appendonly no >"$work/redis.log" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true' EXIT
for _ in {1..100}; do
    grep -q "Ready to accept connections" "$work/redis.log" && break
    sleep 0.05
done
grep -q "Ready to accept connections" "$work/redis.log" || exit 1
echo "fork,round,workload,variant,requests,accepted,mismatches,ops_s,p50_ns,p99_ns"
for fork in 1 2 3 4 5; do
    order=(current moved)
    if ((fork % 2 == 0)); then order=(moved current); fi
    for variant in "${order[@]}"; do
        "$work/$variant/benchmark/build/install/tinywindow-benchmark/bin/tinywindow-benchmark" "$fork" "$variant" "$port"
    done
done
