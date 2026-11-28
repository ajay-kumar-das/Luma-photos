#!/usr/bin/env bash
set -euo pipefail

scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT

cat > "$scratch/forbidden.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def data = gradle.rootProject.project(':data')
    data.dependencies.add('implementation', data.dependencies.project(path: ':engine'))
}
GRADLE

if ./gradlew --console=plain -I "$scratch/forbidden.gradle" verifyArchitecture > "$scratch/output" 2>&1; then
    echo 'Architecture gate accepted :data -> :engine' >&2
    exit 1
fi
if ! grep -Fq 'Forbidden dependency: :data -> :engine (implementation)' "$scratch/output"; then
    cat "$scratch/output" >&2
    exit 1
fi
echo 'Architecture gate rejects :data -> :engine'
