#!/bin/sh
# Build the UI before Maven packages it into the same-origin Spring Boot app.
set -eu
cd "$(dirname "$0")"
for program in java javac mvn node pnpm; do
  if ! command -v "$program" >/dev/null 2>&1; then
    echo "Missing $program. See the prerequisites in README.md." >&2
    exit 1
  fi
done
if [ -n "${JAVA_HOME:-}" ] && [ ! -x "$JAVA_HOME/bin/javac" ]; then
  echo 'JAVA_HOME must point to a full JDK (25 or later), not a runtime-only installation.' >&2
  exit 1
fi
port=${PORT:-8080}
case "$port" in
  *[!0-9]*|0) echo 'Set PORT to a number from 1 to 65535.' >&2; exit 1 ;;
esac
if ! [ "$port" -ge 1 ] || ! [ "$port" -le 65535 ]; then
  echo 'Set PORT to a number from 1 to 65535.' >&2
  exit 1
fi
(
  cd frontend
  pnpm install --frozen-lockfile --ignore-scripts
  pnpm run build
)
mvn -B -ntp -f backend/pom.xml -DskipTests package
echo "Open http://127.0.0.1:$port/ when the server has started. Stop with Ctrl+C."
exec java -Xmx768m -jar backend/service/target/ato5-service-0.1.0-SNAPSHOT.jar \
  --server.address=127.0.0.1 --server.port="$port"
