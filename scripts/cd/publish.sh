#!/usr/bin/env bash
set -euo pipefail
: "${SWR_REGISTRY:?}" "${SWR_NAMESPACE:?}" "${BUILD_SHA:?}"
[[ "$BUILD_SHA" =~ ^[0-9a-f]{40}$ ]]
export DOCKER_CONFIG
DOCKER_CONFIG=$(mktemp -d)
trap 'rm -rf "$DOCKER_CONFIG"' EXIT
printf '%s' "$SWR_PUSH_PASSWORD" | docker login "$SWR_REGISTRY" -u "$SWR_PUSH_USER" --password-stdin
images=()
for app in m1 m2 m3 web mysql mailpit; do
  repo="$SWR_REGISTRY/$SWR_NAMESPACE/campus-$app"
  tag="$repo:$BUILD_SHA"
  docker tag "campus-resource-$app" "$tag"
  docker push "$tag" | tee "$DOCKER_CONFIG/push.log"
  digest=$(awk '/digest: sha256:/ {print $3}' "$DOCKER_CONFIG/push.log" | tail -1)
  [[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]]
  images+=("$repo@$digest")
done
python3 scripts/cd/manifest.py "$BUILD_SHA" "$SWR_REGISTRY" "$SWR_NAMESPACE" "${images[@]}" > release.json
