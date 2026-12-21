#!/usr/bin/env bash
# Package existing verify/build outputs once. Use Compose's local names for the fault tests.
set -euo pipefail
[[ ${BUILD_SHA:?} =~ ^[0-9a-f]{40}$ ]]
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
for app in m1 m2 m3; do
  cp backend/"$app"/target/"$app"-*.jar "$stage/app.jar"
  docker build -f infra/runtime.Dockerfile --build-arg BUILD_SHA="$BUILD_SHA" \
    -t "campus-resource-$app" "$stage"
done
rm "$stage/app.jar"
cp -r web/dist infra/nginx.conf "$stage/"
printf '%s\n' "$BUILD_SHA" > "$stage/dist/build-sha.txt"
chmod -R a+rX "$stage/dist" "$stage/nginx.conf"
docker build -f infra/static.Dockerfile -t campus-resource-web "$stage"
