#!/usr/bin/env bash
set -euo pipefail
: "${SWR_REGISTRY:?}" "${SWR_NAMESPACE:?}" "${BUILD_SHA:?}"
[[ "$BUILD_SHA" =~ ^[0-9a-f]{40}$ ]]
export DOCKER_CONFIG
DOCKER_CONFIG=$(mktemp -d)
trap 'rm -rf "$DOCKER_CONFIG"' EXIT
printf '%s' "$SWR_PUSH_PASSWORD" | docker login "$SWR_REGISTRY" -u "$SWR_PUSH_USER" --password-stdin
auth="$DOCKER_CONFIG/config.json"
apps=(m1 m2 m3 web mysql mailpit)
images=()
for app in "${apps[@]}"; do
  repo="$SWR_REGISTRY/$SWR_NAMESPACE/campus-$app"
  tag="$repo:$BUILD_SHA"
  # SWR Basic accepts Docker schema 2, not OCI indexes. Keep the tested config and layers.
  docker save -o "$DOCKER_CONFIG/input.tar" "campus-resource-$app:latest"
  skopeo copy --format v2s2 --dest-authfile "$auth" --digestfile "$DOCKER_CONFIG/digest" \
    "docker-archive:$DOCKER_CONFIG/input.tar" "docker://$tag"
  rm "$DOCKER_CONFIG/input.tar"
  digest=$(cat "$DOCKER_CONFIG/digest")
  [[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]]
  images+=("$repo@$digest")
done

# Read every tag back from SWR before handing any manifest to the ECS job.
for i in "${!apps[@]}"; do
  app=${apps[$i]}
  ref=${images[$i]}
  raw="$DOCKER_CONFIG/manifest.json"
  skopeo inspect --authfile "$auth" --raw "docker://${ref%@*}:$BUILD_SHA" > "$raw"
  test "$(skopeo manifest-digest "$raw")" = "${ref#*@}"
  id=$(docker image inspect "campus-resource-$app:latest" --format '{{.Id}}')
  jq -e --arg id "$id" '.mediaType == "application/vnd.docker.distribution.manifest.v2+json"
    and .config.digest == $id' "$raw" >/dev/null
  echo "Verified registry tag campus-$app:$BUILD_SHA ${ref#*@}"
done
python3 scripts/cd/manifest.py "$BUILD_SHA" "$SWR_REGISTRY" "$SWR_NAMESPACE" "${images[@]}" > release.json
