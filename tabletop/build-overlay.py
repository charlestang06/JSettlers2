#!/usr/bin/env python3
"""Build the Practice rules from this checkout against the exact upstream release."""

import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile


BASE = "c5141056d8e3fff548817b3a1712eb66085e897b"
JAR_SHA256 = "88d31577d12242cccf5b44ba378ec70a8ac51fac1359d89ed471c1e0068c2844"
ROOT = Path(__file__).resolve().parents[1]
JAVA = Path("src/main/java")
RESOURCES = Path("src/main/resources")


def git_paths(*args):
    data = subprocess.check_output(["git", *args, "--", JAVA, RESOURCES], cwd=ROOT)
    return {Path(path.decode()) for path in data.split(b"\0") if path}


def build(base_jar, output):
    with base_jar.open("rb") as source:
        digest = hashlib.sha256()
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
        if digest.hexdigest() != JAR_SHA256:
            raise SystemExit("The build requires the official JSettlers 2.6.10 full JAR.")
    changed = git_paths("diff", "--name-only", "--diff-filter=ACMRT", "-z", BASE)
    changed |= git_paths("ls-files", "--others", "--exclude-standard", "-z")
    sources = sorted(ROOT / path for path in changed if path.is_relative_to(JAVA) and path.suffix == ".java")
    if not sources:
        raise SystemExit("No Java changes found relative to JSettlers 2.6.10.")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        classes = Path(tmp) / "classes"
        classes.mkdir()
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-classpath", base_jar,
                        "-d", classes, *sources], check=True)
        for path in changed:
            if path.is_relative_to(RESOURCES):
                destination = classes / path.relative_to(RESOURCES)
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(ROOT / path, destination)
        artifact = Path(tmp) / "tabletop.jar"
        subprocess.run(["jar", "cf", artifact, "-C", classes, "."], check=True)
        artifact.replace(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("upstream_jar", type=Path)
    parser.add_argument("output_jar", type=Path)
    args = parser.parse_args()
    build(args.upstream_jar.resolve(), args.output_jar.resolve())
