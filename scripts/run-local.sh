#!/usr/bin/env bash
set -euo pipefail

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

die() {
  echo "错误：$*" >&2
  exit 1
}

command -v java >/dev/null 2>&1 || die "未找到 Java 21。请先安装 JDK 21 并重新打开终端。"
java_output="$(java -version 2>&1 || true)"
java_version="$(awk -F'[\".]' '/version/ {print $2; exit}' <<<"$java_output")"
[[ "$java_version" == "21" ]] || die "需要 Java 21，当前检测到 ${java_version:-未知版本}。"
command -v node >/dev/null 2>&1 || die "未找到 Node.js 24。"
command -v docker >/dev/null 2>&1 || die "未找到 Docker CLI。请安装并启动 Docker Desktop 或 Colima。"
docker info >/dev/null 2>&1 || die "Docker 引擎未运行。请先启动 Docker Desktop 或 Colima。"
docker compose version >/dev/null 2>&1 || die "未找到 Docker Compose。"

if [[ ! -e .env ]]; then
  bash scripts/init-local.sh
fi

echo "==> 验证后端"
bash scripts/maven.sh -B verify
echo "==> 构建前端"
npm --prefix web ci
npm --prefix web run build
echo "==> 启动完整环境"
COMPOSE_PARALLEL_LIMIT="${COMPOSE_PARALLEL_LIMIT:-1}" \
  docker compose --env-file .env -f infra/compose.yml up --build -d --wait

echo
echo "平台已启动： http://127.0.0.1:8080"
echo "邮件捕获：   http://127.0.0.1:8025"
echo "停止命令：   docker compose --env-file .env -f infra/compose.yml down"
