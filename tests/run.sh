#!/bin/bash
# Compile and run the advisor unit tests with a standalone Kotlin compiler (no Android, no Soong).
# KOTLIN_JARS: directory with kotlin-compiler-embeddable, kotlin-stdlib, kotlin-script-runtime,
# kotlin-reflect, kotlin-daemon-embeddable, kotlinx-coroutines-core-jvm, annotations and trove4j jars.
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
jars=${KOTLIN_JARS:?set KOTLIN_JARS to a directory with the Kotlin compiler jars}
out=$(mktemp -d); trap 'rm -rf "$out"' EXIT
cp=$(ls "$jars"/*.jar | tr '\n' ':')
java -cp "$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn \
  -cp "$jars/kotlin-stdlib-2.2.0.jar" -d "$out" \
  "$here"/src/com/fakhrads/zeroengine/advisor/{SessionFacts,Rulebook,AppLabel,Template,SentenceValidator,PromptBuilder,Advisor}.kt \
  "$here"/tests/advisor/AdvisorTests.kt
java -cp "$out:$jars/kotlin-stdlib-2.2.0.jar" com.fakhrads.zeroengine.advisor.AdvisorTestsKt
