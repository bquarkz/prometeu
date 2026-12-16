#!/usr/bin/env python3
"""Compile the experimental PBS with the existing integration-test compiler harness."""
from pathlib import Path
import subprocess, sys
root = Path(__file__).resolve().parents[3]
studio = root / 'studio'
modules = sorted(studio.glob('**/build/classes/java/main'))
resources = sorted(studio.glob('**/build/resources/main'))
test_classes = studio / 'prometeu-architecture-tests/build/classes/java/test'
libs = studio / 'prometeu-app/build/install/prometeu-app/lib/*'
cache = Path.home() / '.gradle/caches/modules-2/files-2.1'
junit = sorted(p for group in ('org.junit.jupiter/junit-jupiter-api', 'org.junit.platform/junit-platform-commons', 'org.opentest4j/opentest4j', 'org.apiguardian/apiguardian-api') for p in (cache / group).glob('**/*.jar') if not p.name.endswith(('-sources.jar', '-javadoc.jar')))
classpath = ':'.join(str(p) for p in [test_classes, *modules, *resources, *junit, libs])
out = Path(sys.argv[1]).resolve(); out.mkdir(parents=True, exist_ok=True)
subprocess.run(['javac', '-cp', classpath, '-d', str(out), str(Path(__file__).with_name('CompileFixture.java'))], check=True)
subprocess.run(['java', '-cp', str(out) + ':' + classpath, 'p.studio.compiler.backend.irvm.CompileFixture',
                str(Path(sys.argv[2]).resolve() if len(sys.argv) > 2 else Path(__file__).with_name('fixture.pbs')), str(out)], check=True)
