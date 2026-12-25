#!/usr/bin/env python3
"""Measures Cyprus Open on real data under the production JVM flags. Python 3 standard library and Docker only.

  bench.py load                      once: own Postgres container, filled from the official sources (about 3 min)
  bench.py up                        (re)start backend and frontend containers from the current build
  bench.py http NAME PATH...         time API paths (about 40 s each), save the result as NAME
  bench.py java NAME FILE.java       run a small timing program against the built classes, save the result as NAME
  bench.py compare BEFORE AFTER      keep or revert, for results of `http`, `java` and page.cjs
  bench.py sql DATABASE STATEMENT    run SQL as the admin, e.g. EXPLAIN (ANALYZE, BUFFERS) ...
  bench.py down [--data]             remove the containers; --data also removes the loaded database

Everything it creates in Docker is named cyprus-open-bench*, so the development database is never touched.
"""
import argparse
import gzip
import hashlib
import json
import os
import pathlib
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[4]
JAR = ROOT / "backend/app/target/backend-0.1.0-SNAPSHOT.jar"
RESULTS = pathlib.Path(os.environ.get("BENCH_RESULTS", pathlib.Path(tempfile.gettempdir()) / "cyprus-open-bench"))
NAME = "cyprus-open-bench"
DB, BACKEND, FRONTEND = NAME + "-db", NAME + "-backend", NAME + "-frontend"
DB_PORT, API_PORT, WEB_PORT = 55432, 18080, 13000
PASSWORD = "bench"  # A throwaway local database, published on 127.0.0.1 only.
MODULES = {"STATISTICS": "statistics", "PARKING": "parking", "PHARMACIES": "pharmacies"}
# Without NATURE_PHOTOS: thousands of requests to Wikimedia, one per second.
SYNCS = ["STATISTICS", "PARKING_DIRECTORY", "PHARMACY", "AIR_QUALITY", "BEACHES", "NATURE", "SERVICES", "RECYCLING"]


def docker(*args, check=True, quiet=True):
    done = subprocess.run(["docker", *args], text=True, encoding="utf-8", stdout=subprocess.PIPE if quiet else None,
                          stderr=subprocess.PIPE if quiet else None)
    if check and done.returncode:
        sys.exit(f"docker {' '.join(args[:3])} failed: {(done.stderr or '').strip()}")
    return (done.stdout or "").strip()


def running(name):
    return docker("ps", "-q", "-f", f"name=^{name}$") != ""


def production_flags():
    """The JVM flags of the deployed image, read from its Dockerfile so that they cannot drift apart."""
    found = re.search(r'^ENV JAVA_TOOL_OPTIONS="([^"]+)"', (ROOT / "backend/app/Dockerfile").read_text("utf-8"), re.M)
    if not found:
        sys.exit("JAVA_TOOL_OPTIONS not found in backend/app/Dockerfile")
    return found.group(1)


def variables(host, port, sync):
    env = {f"{job}_SYNC_ENABLED": str(sync).lower() for job in SYNCS}
    for prefix, database in MODULES.items():
        env[f"{prefix}_JDBC_URL"] = f"jdbc:postgresql://{host}:{port}/{database}?currentSchema={database}"
        env[f"{prefix}_DB_USER"], env[f"{prefix}_DB_PASSWORD"] = f"{database}_app", PASSWORD
    return env


def get(url, timeout=30):
    with urllib.request.urlopen(url, timeout=timeout) as response:
        return response.read()


def wait(url, seconds, alive=lambda: True):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline and alive():
        try:
            return get(url, 5)
        except (urllib.error.URLError, OSError):
            time.sleep(0.25)
    sys.exit(f"No answer from {url}")


def start_database():
    docker("network", "create", NAME, check=False)
    if not docker("ps", "-aq", "-f", f"name=^{DB}$"):
        env = [f for name in MODULES for f in ("-e", f"{name}_DB_PASSWORD={PASSWORD}")]
        docker("run", "-d", "--name", DB, "--network", NAME, "-p", f"127.0.0.1:{DB_PORT}:5432",
               "-e", f"POSTGRES_PASSWORD={PASSWORD}", *env, "-v",
               f"{ROOT / 'infra/postgres/001-databases.sql'}:/docker-entrypoint-initdb.d/001-databases.sql:ro",
               "postgres:17-bookworm")
    docker("start", DB)
    for _ in range(120):
        # Over TCP: during initialisation the server listens on its socket only.
        if "accepting" in docker("exec", DB, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", check=False):
            return
        time.sleep(0.5)
    sys.exit("Postgres did not start")


def load(_):
    """Starts from an empty database, so that every job runs, and follows the outcomes that RefreshScheduler logs."""
    need_jar()
    down(argparse.Namespace(data=True))
    start_database()
    java = pathlib.Path(os.environ["JAVA_HOME"], "bin", "java") if "JAVA_HOME" in os.environ else "java"
    log = results() / "load.log"
    env = {**os.environ, **variables("localhost", DB_PORT, True), "PORT": str(API_PORT)}
    done = {}
    # On the host and not in a container: here the JVM has the machine's proxy and certificates.
    with log.open("w", encoding="utf-8") as output:
        backend = subprocess.Popen([str(java), "-jar", str(JAR)], env=env, stdout=output, stderr=output)
        try:
            deadline = time.monotonic() + 600
            while time.monotonic() < deadline and backend.poll() is None:
                text = log.read_text("utf-8", errors="replace")
                for job, result, millis in re.findall(r": Refresh ([\w-]+): (\w+) in (\d+) ms", text):
                    if job not in done:
                        done[job] = result
                        print(f"{job:<20} {result:<12} {int(millis) / 1000:.1f} s", flush=True)
                jobs = set(re.findall(r": Refresh ([\w-]+): cron", text))
                if len(jobs) == len(SYNCS) and jobs <= done.keys():
                    break
                time.sleep(1)
        finally:
            backend.terminate()
            backend.wait(30)
    if len(done) < len(SYNCS) or set(done.values()) != {"UPDATED"}:
        sys.exit(f"Some data is missing; the reasons are in {log}")


def up(_):
    need_jar()
    if not (ROOT / "frontend/dist/index.html").exists():
        sys.exit("Build the frontend first: cd frontend && pnpm install --frozen-lockfile && pnpm build")
    if not docker("ps", "-aq", "-f", f"name=^{DB}$"):
        sys.exit("No data yet: run `load` first")
    start_database()
    docker("rm", "-f", BACKEND, FRONTEND, check=False)
    env = [f for k, v in variables(DB, 5432, False).items() for f in ("-e", f"{k}={v}")]
    # A copy, so that a rebuild does not change the jar under a running JVM.
    jar = results() / "app.jar"
    shutil.copyfile(JAR, jar)
    docker("run", "-d", "--name", BACKEND, "--network", NAME, "-p", f"127.0.0.1:{API_PORT}:8080", "-e", "PORT=8080",
           "-e", f"JAVA_TOOL_OPTIONS={production_flags()}", *env, "-v", f"{jar}:/app.jar:ro",
           "eclipse-temurin:25-jre", "java", "-jar", "/app.jar")
    upstream = f"http://{BACKEND}:8080"
    docker("run", "-d", "--name", FRONTEND, "--network", NAME, "-p", f"127.0.0.1:{WEB_PORT}:3000", "-e", "PORT=3000",
           "-e", "NODE_ENV=production", *[f for m in ("STATISTICS", "PARKING", "PHARMACIES")
                                          for f in ("-e", f"{m}_UPSTREAM={upstream}")],
           "-v", f"{ROOT / 'frontend'}:/app:ro", "-w", "/app", "node:24-alpine", "node", "server.mjs")
    wait(f"http://127.0.0.1:{API_PORT}/actuator/health/readiness", 90, lambda: running(BACKEND))
    wait(f"http://127.0.0.1:{WEB_PORT}/healthz", 30, lambda: running(FRONTEND))
    started = re.findall(r"Started \w+ in ([\d.]+) seconds", docker_logs())
    print(f"backend  http://127.0.0.1:{API_PORT}  started in {started[-1] if started else '?'} s, {memory():.0f} MiB")
    print(f"frontend http://127.0.0.1:{WEB_PORT}")


def docker_logs():
    done = subprocess.run(["docker", "logs", BACKEND], capture_output=True, text=True, encoding="utf-8")
    return done.stdout + done.stderr


def memory():
    """Memory of the backend container in MiB: what Railway bills."""
    used = docker("stats", "--no-stream", "--format", "{{.MemUsage}}", BACKEND).split("/")[0].strip()
    number, unit = re.match(r"([\d.]+)\s*(\w+)", used).groups()
    return float(number) * {"KiB": 1 / 1024, "MiB": 1, "GiB": 1024}[unit]


def http(args):
    """Restarts the JVM before each path of each round. Two starts differ more than two requests, and that is the
    noise to beat; a path measured after another one would also find shared code warm and look faster."""
    metrics, bodies = {}, {}
    base = f"http://127.0.0.1:{API_PORT}"
    for _ in range(args.rounds):
        for path in args.paths:
            docker("restart", BACKEND)
            wait(f"{base}/actuator/health/readiness", 90, lambda: running(BACKEND))
            first, body = timed(base + path)
            for _ in range(args.warmup):
                get(base + path)
            samples = [timed(base + path)[0] for _ in range(args.requests)]
            for metric, value in {"first ms": first, "median ms": statistics.median(samples),
                                  "bytes": len(body), "gzip bytes": len(gzip.compress(body, 6)),
                                  "backend MiB": memory()}.items():
                metrics.setdefault(f"{path} {metric}", []).append(round(value, 2))
            bodies[path] = hashlib.sha256(body).hexdigest()
    save(args.name, metrics, bodies, {"warmup": args.warmup, "requests": args.requests})


def timed(url):
    start = time.perf_counter()
    body = get(url)
    return (time.perf_counter() - start) * 1000, body


def save(name, metrics, bodies=None, settings=None):
    file = results() / f"{name}.json"
    file.write_text(json.dumps({"settings": settings or {}, "bodies": bodies or {}, "metrics": metrics}, indent=1),
                    encoding="utf-8")
    for metric, rounds in metrics.items():
        print(f"{metric:<60} {statistics.median(rounds):>10g}   rounds {min(rounds):g} - {max(rounds):g}")
    print(f"saved {file}")


def java(args):
    """Compiles FILE against the built jar and runs it in a new JVM per round. It prints lines of "metric value"."""
    need_jar()
    bin_dir = pathlib.Path(os.environ["JAVA_HOME"], "bin") if "JAVA_HOME" in os.environ else pathlib.Path()
    # No network here, so the machine's own JVM options only add noise.
    env = {k: v for k, v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
    file, work = pathlib.Path(args.file).resolve(), results() / "java"
    shutil.rmtree(work, ignore_errors=True)
    subprocess.run([bin_dir / "java", "-Djarmode=tools", "-jar", JAR, "extract", "--destination", work / "app"],
                   check=True, env=env, stdout=subprocess.DEVNULL)
    classpath = os.pathsep.join([str(work / "classes"), str(work / "app" / "lib" / "*")])
    subprocess.run([bin_dir / "javac", "-proc:none", "-cp", classpath, "-d", work / "classes", file],
                   check=True, env=env)
    package = re.search(r"^package ([\w.]+);", file.read_text("utf-8"), re.M)
    main_class = (package.group(1) + "." if package else "") + file.stem
    metrics = {}
    for _ in range(args.rounds):
        done = subprocess.run([bin_dir / "java", *production_flags().split(), "-cp", classpath, main_class], cwd=ROOT,
                              env=env, check=True, text=True, encoding="utf-8", stdout=subprocess.PIPE)
        for metric, value in re.findall(r"^(.+?)\s+([\d.]+)$", done.stdout, re.M):
            metrics.setdefault(metric, []).append(float(value))
    save(args.name, metrics)


def compare(args):
    """An improvement counts only when every round after is better than every round before, and the median by 10%.
    With 5 rounds each, unchanged code passes the first test once in 252 times; with 3 rounds, once in 20."""
    one, two = (json.loads((results() / f"{n}.json").read_text("utf-8")) for n in (args.before, args.after))
    before, after = one["metrics"], two["metrics"]
    if one["settings"] != two["settings"] or not before.keys() & after.keys():
        sys.exit("Not comparable: measured with different settings, or nothing in common")
    if min(len(rounds) for rounds in [*before.values(), *after.values()]) < 5:
        print("Fewer than 5 rounds: a verdict may be chance.")
    print(f"{'metric (lower is better)':<60} {'before':>10} {'after':>10} {'change':>8}  verdict")
    for metric in [m for m in before if m in after]:
        old, new = before[metric], after[metric]
        a, b = statistics.median(old), statistics.median(new)
        change = (b - a) / a * 100 if a else (0 if b == a else float("inf"))
        verdict = "within noise"
        if max(new) < min(old) and change <= -10:
            verdict = "BETTER"
        elif min(new) > max(old) and change >= 10:
            verdict = "WORSE"
        print(f"{metric:<60} {a:>10g} {b:>10g} {change:>+7.1f}%  {verdict}")
    for path in [p for p in one["bodies"] if p in two["bodies"] and one["bodies"][p] != two["bodies"][p]]:
        print(f"RESPONSE CHANGED: {path} no longer returns the same bytes. Explain why before keeping the change.")
    print("Keep the change only if the metric you set out to improve is BETTER and nothing that matters is WORSE.")


def sql(args):
    docker("exec", DB, "psql", "-U", "postgres", "-d", args.database, "-c",
           f"SET search_path TO {args.database}", "-c", args.statement, quiet=False)


def down(args):
    docker("rm", "-f", BACKEND, FRONTEND, check=False)
    if args.data:
        docker("rm", "-f", "-v", DB, check=False)
        docker("network", "rm", NAME, check=False)
    else:
        docker("stop", DB, check=False)


def results():
    RESULTS.mkdir(parents=True, exist_ok=True)
    return RESULTS


def need_jar():
    if not JAR.exists():
        sys.exit("Build the backend first: ./mvnw -B -ntp -T 1C -pl backend/app -am package -DskipTests")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(required=True)
    commands.add_parser("load").set_defaults(run=load)
    commands.add_parser("up").set_defaults(run=up)
    one = commands.add_parser("http")
    one.add_argument("name")
    one.add_argument("paths", nargs="+")
    one.add_argument("--rounds", type=int, default=5)
    one.add_argument("--warmup", type=int, default=50,
                     help="small on purpose: traffic is low, so users meet a barely warm JVM")
    one.add_argument("--requests", type=int, default=50)
    one.set_defaults(run=http)
    program = commands.add_parser("java")
    program.add_argument("name")
    program.add_argument("file")
    program.add_argument("--rounds", type=int, default=5)
    program.set_defaults(run=java)
    two = commands.add_parser("compare")
    two.add_argument("before")
    two.add_argument("after")
    two.set_defaults(run=compare)
    query = commands.add_parser("sql")
    query.add_argument("database", choices=list(MODULES.values()))
    query.add_argument("statement")
    query.set_defaults(run=sql)
    end = commands.add_parser("down")
    end.add_argument("--data", action="store_true")
    end.set_defaults(run=down)
    args = parser.parse_args()
    args.run(args)


if __name__ == "__main__":
    main()
