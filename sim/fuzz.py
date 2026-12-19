"""Large-scale fuzzing of the simulator, which is the protocol's specification.

Two jobs, both parallel across CPU cores:

  invariants   Run ledger_sim.random_run over a large range of seeds. Each run builds a
               random history across several devices that go offline and merge, then
               replays everything into fresh replicas in shuffled orders with duplicates
               and a random subset of checkpoints mixed in. The run itself asserts that
               every replica agrees, that nothing is lost or left waiting, that balances
               sum to zero, that no honest device is accused of forking, and that the
               checkpoint bounds hold.

  shards       Emit conformance traces in batches, so the Rust port can be differentially
               tested against far more history than the checked-in traces.json holds.
               Each shard is replayed by core/tests/conformance.rs with DAC_TRACES set.

Run:
  python fuzz.py invariants [runs] [steps] [first_seed]
  python fuzz.py shards <count> <runs_each> <steps> <out_dir>
"""
import json
import os
import sys
import time
from concurrent.futures import ProcessPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)


def one(args):
    """One random run in a worker process. Returns stats, or the failure it hit."""
    seed, steps = args
    import ledger_sim as L
    t0 = time.time()
    try:
        entries, conflicts, duplicates, acks, kept = L.random_run(seed, steps=steps)
        return dict(seed=seed, ok=True, entries=entries, conflicts=conflicts,
                    duplicates=duplicates, acks=acks, kept=kept, secs=time.time() - t0)
    except AssertionError as e:
        return dict(seed=seed, ok=False, error=str(e))
    except Exception as e:                                  # noqa: BLE001 - report anything
        return dict(seed=seed, ok=False, error=f"{type(e).__name__}: {e}")


def invariants(runs, steps, first):
    print(f"fuzzing the simulator: seeds {first}..{first + runs - 1}, {steps} steps each")
    jobs = [(first + i, steps) for i in range(runs)]
    totals = dict(entries=0, conflicts=0, duplicates=0, acks=0, kept=0)
    failures, done, t0 = [], 0, time.time()
    with ProcessPoolExecutor() as pool:
        for r in pool.map(one, jobs, chunksize=4):
            done += 1
            if r["ok"]:
                for k in totals:
                    totals[k] += r[k]
            else:
                failures.append(r)
                print(f"  FAIL seed {r['seed']}: {r['error']}")
            if done % 200 == 0 or done == runs:
                rate = done / max(time.time() - t0, 1e-9)
                print(f"  {done}/{runs} runs ({rate:.0f}/s), {totals['entries']} entries, "
                      f"{totals['conflicts']} conflicts, {totals['duplicates']} duplicates")
    secs = time.time() - t0
    print(f"\n{runs - len(failures)}/{runs} runs passed in {secs:.1f}s")
    print(f"  entries   {totals['entries']}")
    print(f"  conflicts {totals['conflicts']}")
    print(f"  duplicates{totals['duplicates']:>6}")
    print(f"  checkpoints made {totals['acks']}, kept {totals['kept']}")
    if failures:
        print(f"\n{len(failures)} FAILURES: seeds {[f['seed'] for f in failures]}")
    return 1 if failures else 0


def shard(args):
    """Write one conformance shard in a worker process."""
    index, runs, steps, out_dir = args
    import traces
    path = os.path.join(out_dir, f"shard-{index:04d}.json")
    # each shard covers its own seed range; scenarios only go in the first
    traces.main(runs, out=path, steps=steps, first=index * runs, with_scenarios=(index == 0))
    size = os.path.getsize(path)
    with open(path, encoding="utf-8") as f:
        doc = json.load(f)
    return dict(index=index, path=path, mb=size / 1e6, events=len(doc["events"]),
                entries=len(doc["entries"]), replicas=len(doc["replicas"]))


def shards(count, runs_each, steps, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    print(f"writing {count} shards x {runs_each} runs x {steps} steps -> {out_dir}")
    jobs = [(i, runs_each, steps, out_dir) for i in range(count)]
    tot_events = tot_entries = tot_reps = 0
    t0 = time.time()
    with ProcessPoolExecutor() as pool:
        for r in pool.map(shard, jobs):
            tot_events += r["events"]
            tot_entries += r["entries"]
            tot_reps += r["replicas"]
            print(f"  {os.path.basename(r['path'])}: {r['replicas']} replicas, "
                  f"{r['entries']} entries, {r['events']} events, {r['mb']:.1f} MB")
    print(f"\n{count} shards in {time.time() - t0:.1f}s: "
          f"{tot_reps} replicas, {tot_entries} entries, {tot_events} receive() results to match")
    return 0


if __name__ == "__main__":
    a = sys.argv[1:]
    mode = a[0] if a else "invariants"
    if mode == "invariants":
        code = invariants(int(a[1]) if len(a) > 1 else 500,
                          int(a[2]) if len(a) > 2 else 60,
                          int(a[3]) if len(a) > 3 else 0)
    elif mode == "shards":
        code = shards(int(a[1]), int(a[2]), int(a[3]), a[4])
    else:
        print(__doc__)
        code = 2
    sys.exit(code)
