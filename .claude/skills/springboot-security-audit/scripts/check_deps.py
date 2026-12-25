#!/usr/bin/env python3
"""Checks Maven or Gradle dependencies against the OSV vulnerability database (https://osv.dev).

Usage: check_deps.py deps.txt [--project ROOT] [--exclude-group GROUP] [--dry-run]

deps.txt is the output of "mvn dependency:list" or "gradle dependencies". Only group, artifact and version of
third-party libraries are sent; the groups declared in the project's own build files are left out.
Exit codes: 0 nothing known, 1 vulnerabilities found, 2 not checked.
"""
import argparse
import json
import re
import sys
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

API = "https://api.osv.dev/v1"
BATCH = 500
MAVEN = re.compile(r"([\w.-]+):([\w.-]+):(?:jar|war|pom|bundle|test-jar)(?::[\w.-]+)?:([\w.-]+):(?:compile|runtime|provided|system|test)\b")
GRADLE = re.compile(r"--- ([\w.-]+):([\w.-]+)(?::(?:\{strictly )?([\w.-]+)\}?)?(?: -> (?:[\w.-]+:[\w.-]+:)?([\w.-]+))?")


def dependencies(text):
    found = {(group, artifact, version) for group, artifact, version in MAVEN.findall(text)}
    for group, artifact, declared, resolved in GRADLE.findall(text):
        if resolved or declared:
            found.add((group, artifact, resolved or declared))
    return found


def own_groups(root):
    """groupId of the project's own modules: the parent's groupId (such as org.springframework.boot) does not count."""
    groups = set()
    for path in root.rglob("pom.xml"):
        if "target" in path.parts or "node_modules" in path.parts:
            continue
        text = re.sub(r"(?s)<!--.*?-->|<(parent|dependencies|dependencyManagement|build|profiles|reporting)>.*?</\1>", "",
                      path.read_text(encoding="utf-8", errors="replace"))
        found = re.search(r"<groupId>\s*([\w.-]+)\s*</groupId>", text)
        if found:
            groups.add(found[1])
    for path in [*root.rglob("build.gradle"), *root.rglob("build.gradle.kts"), *root.rglob("gradle.properties")]:
        found = re.search(r"(?m)^\s*group\s*=\s*[\"']?([\w.-]+)", path.read_text(encoding="utf-8", errors="replace"))
        if found:
            groups.add(found[1])
    return groups


def call(path, body=None):
    request = urllib.request.Request(API + path, data=None if body is None else json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response)


def vulnerable(items):
    """Vulnerability ids by dependency. OSV pages long results, so follow the page tokens."""
    result = {}
    queries = [{"package": {"ecosystem": "Maven", "name": f"{group}:{artifact}"}, "version": version}
               for group, artifact, version in items]
    pending = list(zip(items, queries))
    while pending:
        part, pending = pending[:BATCH], pending[BATCH:]
        answers = call("/querybatch", {"queries": [query for _, query in part]})["results"]
        if len(answers) != len(part):
            raise ValueError("OSV answered a different number of queries")
        for (item, query), answer in zip(part, answers):
            result.setdefault(item, set()).update(vuln["id"] for vuln in answer.get("vulns", []))
            if answer.get("next_page_token"):
                pending.append((item, {**query, "page_token": answer["next_page_token"]}))
    return {item: ids for item, ids in result.items() if ids}


def describe(details, name):
    severity = details.get("database_specific", {}).get("severity") \
        or next((entry["score"] for entry in details.get("severity", [])), "severity not given")
    fixed = sorted({event["fixed"] for affected in details.get("affected", [])
                    if affected.get("package", {}).get("name") == name
                    for span in affected.get("ranges", []) for event in span.get("events", []) if "fixed" in event})
    names = [alias for alias in details.get("aliases", []) if alias.startswith("CVE-")] or [details["id"]]
    summary = details.get("summary") or details.get("details", "").strip().split("\n")[0][:160]
    return f"  {severity}: {', '.join(names)}: {summary}\n    fixed in: {', '.join(fixed) or 'no fix listed'}" \
           f" | https://osv.dev/vulnerability/{details['id']}"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("list", type=Path)
    parser.add_argument("--project", type=Path, help="project folder, to leave its own modules out")
    parser.add_argument("--exclude-group", action="append", default=[], help="another groupId to leave out")
    parser.add_argument("--dry-run", action="store_true", help="show what would be sent and stop")
    options = parser.parse_args()
    try:
        found = dependencies(options.list.read_text(encoding="utf-8", errors="replace"))
    except OSError as failed:
        print(f"NOT CHECKED: {failed}")
        return 2
    private = set(options.exclude_group) | (own_groups(options.project) if options.project else set())
    items = sorted(item for item in found
                   if not any(item[0] == group or item[0].startswith(group + ".") for group in private))
    print(f"{len(items)} libraries, {len(found) - len(items)} of the project's own modules left out"
          f" (groups: {', '.join(sorted(private)) or 'none, pass --project'})")
    if not items:
        print("NOT CHECKED: no dependencies recognized in the list")
        return 2
    if options.dry_run:
        print("\n".join(":".join(item) for item in items))
        return 0
    try:
        hits = vulnerable(items)
        ids = sorted({vuln for found_ids in hits.values() for vuln in found_ids})
        with ThreadPoolExecutor(8) as pool:
            details = dict(zip(ids, pool.map(lambda vuln: call(f"/vulns/{vuln}"), ids)))
    except (urllib.error.URLError, OSError, ValueError, KeyError) as failed:
        print(f"NOT CHECKED: api.osv.dev did not answer properly: {failed}")
        return 2
    for item in sorted(hits):
        print("\n" + ":".join(item))
        for vuln in sorted(hits[item]):
            if not details[vuln].get("withdrawn"):
                print(describe(details[vuln], f"{item[0]}:{item[1]}"))
    print(f"\n{len(hits)} of {len(items)} libraries have known vulnerabilities")
    return 1 if hits else 0


if __name__ == "__main__":
    sys.exit(main())
