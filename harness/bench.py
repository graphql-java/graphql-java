#!/usr/bin/env python3
"""Compare JMH results of two builds of graphql-java.

    harness/bench.py --base baseline-jmh.jar --cand candidate-jmh.jar 'EngineBenchmark' -- -p query=nested

Runs the selected benchmarks from both jars on the same reserved cores, one after the other, and prints time and
allocation per operation side by side. Everything after "--" goes to JMH. Use --base-json/--cand-json to reuse a run.
"""
import argparse, fcntl, json, os, subprocess, sys, tempfile, time

# Each slot is three physical cores plus their hyper-threads. Builds run elsewhere (see README).
SLOTS = ["0-2,32-34", "3-5,35-37", "6-8,38-40", "9-11,41-43"]


def acquire_slot():
    lock_dir = os.path.join(tempfile.gettempdir(), "gj-bench-locks")
    os.makedirs(lock_dir, exist_ok=True)
    while True:
        for index, cores in enumerate(SLOTS):
            handle = open(os.path.join(lock_dir, f"slot-{index}"), "w")
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return handle, cores
            except OSError:
                handle.close()
        time.sleep(1)


def run(jar, pattern, extra, cores, java, out, jvm_args):
    # the slot already keeps runs apart, so JMH does not need its own machine-wide lock
    command = ["taskset", "-c", cores, java, f"-Djava.io.tmpdir={tempfile.gettempdir()}", "-Djmh.ignoreLock=true", "-jar", jar, pattern,
               "-bm", "avgt", "-prof", "gc", "-rf", "json", "-rff", out, "-foe", "true",
               "-jvmArgsAppend", f"-Djava.io.tmpdir={tempfile.gettempdir()} -Xms4g -Xmx4g {jvm_args}".strip()] + extra
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if result.returncode != 0:
        sys.exit(f"JMH failed for {jar}\n{result.stdout[-6000:]}")


def load(path):
    rows = {}
    for entry in json.load(open(path)):
        params = ",".join(f"{k}={v}" for k, v in sorted(entry.get("params", {}).items()))
        name = ".".join(entry["benchmark"].split(".")[-2:]) + (f" [{params}]" if params else "")
        metric = entry["primaryMetric"]
        alloc = entry["secondaryMetrics"].get("gc.alloc.rate.norm") or entry["secondaryMetrics"].get("·gc.alloc.rate.norm")
        # JMH writes "NaN" as a string if there are too few iterations for an error
        rows[name] = (metric["score"], float(metric["scoreError"]), metric["scoreUnit"], alloc["score"] if alloc else float("nan"))
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("pattern", nargs="?", default="")
    parser.add_argument("--base")
    parser.add_argument("--cand")
    parser.add_argument("--base-json")
    parser.add_argument("--cand-json")
    parser.add_argument("--base-args", default="", help="extra JVM arguments for the base side only, e.g. a feature switch")
    parser.add_argument("--cand-args", default="")
    parser.add_argument("--out", default=tempfile.mkdtemp(prefix="gj-bench-"))
    parser.add_argument("--java", default=os.path.join(os.environ["JAVA_HOME"], "bin/java") if "JAVA_HOME" in os.environ else "java")
    argv = sys.argv[1:]
    extra = argv[argv.index("--") + 1:] if "--" in argv else []
    args = parser.parse_args(argv[:argv.index("--")] if "--" in argv else argv)

    os.makedirs(args.out, exist_ok=True)
    slot, cores = (None, None) if (args.base_json and args.cand_json) else acquire_slot()
    paths = []
    for side in ("base", "cand"):
        path = getattr(args, f"{side}_json")
        if not path:
            path = os.path.join(args.out, f"{side}.json")
            run(getattr(args, side), args.pattern, extra, cores, args.java, path, getattr(args, f"{side}_args"))
        paths.append(path)
    if slot:
        slot.close()

    base, cand = map(load, paths)
    print(f"{'benchmark':<78}{'base':>12}{'cand':>12} {'unit':<6}{'speedup':>8}{'base B/op':>14}{'cand B/op':>14}{'alloc':>7}")
    for name in [n for n in base if n in cand]:
        b, c = base[name], cand[name]
        noise = " ?" if b[1] + c[1] != b[1] + c[1] else " ~" if abs(b[0] - c[0]) <= b[1] + c[1] else ""
        print(f"{name[:77]:<78}{b[0]:>12.3f}{c[0]:>12.3f} {b[2]:<6}{b[0] / c[0]:>7.2f}x{b[3]:>14.0f}{c[3]:>14.0f}{c[3] / b[3] if b[3] else 0:>7.2f}{noise}")
    print(f"('~' = difference within the combined 99.9% error, '?' = error unknown; json in {args.out})")


if __name__ == "__main__":
    main()
