#!/bin/sh
# Smoke-test the packaged app without mounting private data or publishing an image.
set -eu
cd "$(dirname "$0")"
docker build -q -t ato5:local .
id=$(docker run --rm -d -p 127.0.0.1::8080 ato5:local)
trap 'docker stop "$id" >/dev/null' EXIT
url=http://$(docker port "$id" 8080/tcp)
catalogue=$(curl -fs --retry 16 --retry-delay 1 --retry-connrefused --retry-all-errors --max-time 4 "$url/v1/cities") || { docker logs "$id"; exit 1; }
printf '%s' "$catalogue" | grep -q 'Sample town'
curl -fsS "$url/" | grep -q 'Five More Minutes'
curl -fsS -H 'Content-Type: application/json' -d '{"city":"demo","origin":"A","destination":"D"}' "$url/v1/simulations" | grep -q '"penaltySeconds":1260'
echo 'Docker smoke: UI, sample catalogue and F01 passed.'
