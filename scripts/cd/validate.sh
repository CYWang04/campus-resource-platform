#!/usr/bin/env bash
set -euo pipefail
for script in scripts/cd/*.sh; do bash -n "$script"; done
python3 -m unittest discover -s scripts/cd -v
node --check scripts/common-baseline.mjs
# Render both projects with disposable inputs, never print their environment.
for app in M1 M2 M3 WEB MYSQL MAILPIT; do
  export "${app}_IMAGE=swr.example/course/campus-${app,,}@sha256:$(printf '%064d' 1)"
done
for env in test production; do
  export WEB_PORT=18080
  if [[ "$env" == production ]]; then export WEB_PORT=28080; fi
  docker compose -p "campus-$env" --env-file .env -f infra/compose.deploy.yml config --format json |
    jq -e --arg name "campus-$env" --arg port "$WEB_PORT" '
      .name == $name and (.services | length == 6) and
      (.services.web.ports[0].published == $port) and
      (.volumes["mysql-data"].name == ($name + "_mysql-data")) and
      all(.services | to_entries[];
        (.value | has("build") | not) and
        (.value.image == ("swr.example/course/campus-" + .key + "@sha256:" + ("0" * 63) + "1")) ) and
      all(.services | to_entries[]; .key == "web" or (.value.ports == null))'
done
