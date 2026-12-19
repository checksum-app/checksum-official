#!/usr/bin/env bash
# Differential fuzzing: the Python simulator is the specification, the Rust core is the
# port. Generate conformance shards from large random runs of the simulator, then make the
# Rust replica replay every one of them. Any disagreement over a single receive() result or
# a single final balance fails the shard and leaves its file behind for inspection.
#
#   ./differential.sh [shards] [runs_per_shard] [steps]
#
# Shards are written to a temporary directory and deleted once they pass, so the disk does
# not fill during a long campaign.
set -u

SHARDS=${1:-20}
RUNS=${2:-40}
STEPS=${3:-120}
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
OUT=${FUZZ_OUT:-"$HERE/.fuzz-shards"}
PY="$HERE/.venv/Scripts/python.exe"
[ -x "$PY" ] || PY=python

export PATH="$HOME/.cargo/bin:/c/msys64/ucrt64/bin:$PATH"

mkdir -p "$OUT"
echo "generating $SHARDS shards x $RUNS runs x $STEPS steps"
"$PY" "$HERE/fuzz.py" shards "$SHARDS" "$RUNS" "$STEPS" "$OUT" || exit 1

echo
echo "replaying each shard through the Rust replica"
fail=0
for f in "$OUT"/shard-*.json; do
    name=$(basename "$f")
    if DAC_TRACES="$f" cargo test --release --manifest-path "$ROOT/Cargo.toml" -p ledger-core \
        --test conformance -- --exact rust_replica_reproduces_every_simulator_receive_and_state \
        >/dev/null 2>&1; then
        echo "  $name  match"
        rm -f "$f"
    else
        echo "  $name  MISMATCH (kept at $f)"
        fail=$((fail + 1))
    fi
done

echo
if [ "$fail" -eq 0 ]; then
    echo "all $SHARDS shards matched: the Rust port agrees with the specification"
    rmdir "$OUT" 2>/dev/null
else
    echo "$fail of $SHARDS shards MISMATCHED"
fi
exit "$fail"
