"""Locate the same JVM Kotlin compiler and runtime for the standalone host test suites."""
import os
from pathlib import Path
import re
import shutil


def kotlin_toolchain(repo):
    kotlin = re.search(r"kotlin-gradle-plugin:([0-9.]+)", (repo / "build.gradle.kts").read_text()).group(1)
    gradle_home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    cache = gradle_home / "caches/modules-2/files-2.1"

    def cached(group, artifact, version):
        paths = sorted((cache / group / artifact / version).glob(f"*/{artifact}-{version}.jar"))
        if not paths:
            raise FileNotFoundError(artifact)
        return paths[0]

    try:
        runtime = [
            cached("org.jetbrains.kotlin", "kotlin-stdlib", kotlin),
            cached("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0"),
            cached("org.jetbrains", "annotations", "13.0"),
        ]
        compiler = [
            cached("org.jetbrains.kotlin", "kotlin-compiler-embeddable", kotlin),
            cached("org.jetbrains.kotlin", "kotlin-reflect", "1.6.10"),
            cached("org.jetbrains.kotlin", "kotlin-script-runtime", kotlin),
            *runtime,
        ]
        return compiler, runtime, f"Gradle cache: Kotlin {kotlin} / kotlinx-coroutines 1.8.0"
    except FileNotFoundError:
        pass

    home = os.environ.get("KOTLIN_HOME")
    executable = shutil.which("kotlinc")
    if not home and not executable:
        raise SystemExit(f"Run Gradle tests to cache Kotlin {kotlin}, or set KOTLIN_HOME to a Kotlin distribution.")
    lib = (Path(home) if home else Path(executable).resolve().parents[1]) / "lib"
    runtime = [lib / name for name in ("kotlin-stdlib.jar", "kotlinx-coroutines-core-jvm.jar", "annotations-13.0.jar")]
    compiler = [lib / "kotlin-compiler.jar", lib / "kotlin-reflect.jar", lib / "kotlin-script-runtime.jar", *runtime]
    for jar in compiler:
        if not jar.is_file():
            raise SystemExit(f"Missing dependency: {jar}")
    return compiler, runtime, f"Installed Kotlin distribution: {lib.parent}"
