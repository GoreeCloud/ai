#!/usr/bin/env bash
# One bounded retry for evidence-backed Maven Central throttling; never change repositories or pins.
set -euo pipefail
[[ "$#" -gt 0 ]] || exit 2
log="$(mktemp)"
headers="$(mktemp)"
trap 'rm -f "$log" "$headers"' EXIT

if gradle "$@" 2>&1 | tee "$log"; then
  exit 0
else
  status=$?
fi

version="$(sed -n "s/.*id 'org.jetbrains.kotlin.plugin.compose' version '\([^']*\)'.*/\1/p" build.gradle)"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit "$status"
grep -Fq "could not resolve plugin artifact 'org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin:$version'" "$log" ||
  exit "$status"

delay=0
for path in \
  "org/jetbrains/kotlin/plugin/compose/org.jetbrains.kotlin.plugin.compose.gradle.plugin/$version/org.jetbrains.kotlin.plugin.compose.gradle.plugin-$version.pom" \
  "org/jetbrains/kotlin/compose-compiler-gradle-plugin/$version/compose-compiler-gradle-plugin-$version.pom"
do
  : > "$headers"
  code="$(curl --silent --proto '=https' --connect-timeout 5 --max-time 12 \
    --dump-header "$headers" --output /dev/null --write-out '%{http_code}' \
    "https://repo.maven.apache.org/maven2/$path")" || continue
  [[ "$code" == 429 ]] || continue
  retry="$(awk 'tolower($1)=="retry-after:" {$1=""; sub(/^ +/,""); sub(/\r$/,""); print; exit}' "$headers")"
  wait_for=60
  if [[ "$retry" =~ ^[0-9]{1,3}$ ]]; then
    wait_for=$((10#$retry))
  elif [[ "$retry" =~ ^[0-9]+$ ]]; then
    exit "$status"
  elif [[ -n "$retry" ]]; then
    when="$(date -u -d "$retry" +%s 2>/dev/null)" || exit "$status"
    now="$(date -u +%s)"
    wait_for=$((when-now))
  fi
  # Respect longer server cooldowns by leaving the job failed rather than retrying early.
  (( wait_for <= 180 )) || exit "$status"
  (( wait_for >= 60 )) || wait_for=60
  if (( wait_for > delay )); then delay="$wait_for"; fi
done
(( delay > 0 )) || exit "$status"
printf 'Maven Central confirmed HTTP 429; waiting %s seconds before one identical Gradle retry.\n' "$delay"
sleep "$delay"
gradle "$@"
