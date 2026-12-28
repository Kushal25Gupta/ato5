#!/bin/sh
# Run from any directory. Requires pnpm, Node 24, Maven, JDK 25+ and Playwright Chromium.
set -eu
cd "$(dirname "$0")"
(cd frontend && pnpm install --frozen-lockfile --ignore-scripts && pnpm run build && pnpm test)
mvn -B -f backend/pom.xml package
(cd frontend && pnpm run e2e)
