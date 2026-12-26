#!/usr/bin/env python3
"""Exercise production audio owners with deterministic Android test doubles, without a device.

Run the Gradle unit tests first to populate the existing Kotlin compiler dependencies.
"""
from pathlib import Path
import subprocess
import os
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from host_tools.kotlin_toolchain import kotlin_toolchain

base = Path(__file__).resolve().parent
repo = base.parents[3]
compiler, runtime, _ = kotlin_toolchain(repo)
classpath = os.pathsep.join(map(str, runtime))
sources = [repo / line for line in (base / "sources.txt").read_text().splitlines() if line]
sources += sorted((base / "stubs").glob("*.kt")) + [base / "Regression.kt"]
output = repo / "build/host-audio"
output.mkdir(parents=True, exist_ok=True)
target = output / "regression.jar"
subprocess.run(["java", "-cp", os.pathsep.join(map(str, compiler)),
                "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
                "-classpath", classpath, "-d", str(target),
                *map(str, sources)], check=True)
subprocess.run(["java", "-cp", str(target) + os.pathsep + classpath,
                "com.lenid.zoh.decoder.audio.RegressionKt"], check=True, timeout=30)
