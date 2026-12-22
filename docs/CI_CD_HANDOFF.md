# 给接手人的 CI/CD 清单

本次改动基于 `main` 的 `0231e77`，已获负责人授权提交到 `feat/ci-cd` 供组员评审。#8 已合入 main。本分支同步前不包含它的代码。首次配置见[华为云部署与验收](DEPLOYMENT.md)。

## 本地复核

直接拉取任务分支，无需再应用旧的审阅包。遇到冲突保留现场交给人处理。ECS 不用安装 Codex CLI。

```bash
git clone --branch feat/ci-cd https://github.com/CYWang04/campus-resource-platform.git
cd campus-resource-platform
git status --short --branch
git rev-parse HEAD
git diff --stat origin/main...HEAD
```

可复制给本地 Codex 的任务如下。

> 读 AGENTS.md、docs/DEPLOYMENT.md、docs/CI_CD_HANDOFF.md。核对最新 main、#8 和工作区基线，审查分支差异，按 check.yml 在独立 Docker 环境复验。重点核对齐套镜像、三库升级、SWR 网络、SSH 主机身份、test 自动更新和 production 的人工审批。报告检查结果和待配置项。不要索要明文密钥，不改生产，不直接提交或合并。发现冲突交给人处理。

## 提交前在 Codex 工作区完成的验证

本地测试以基线 SHA 为标识。GitHub 上的结果请查看 PR 最新提交的 Checks。未产生正式发布版本。

- Java 21 Maven verify 通过，M1 10 项、M2 35 项、M3 45 项。时间脚本 4 项通过。Vue 类型检查与构建通过，Vite 仍提示部分文件偏大。
- 四个运行镜像打包完成。六容器联调跑过主流程 190 次检查、M1 专项 95 次检查和故障恢复。统计包含轮询。新增公共层基础回归验证了三个服务、权限与退出。#8 的新增接口未进入本次代码。
- 云端 Docker 使用 VFS 且总磁盘约 8 GB。测试用同版本 MySQL 8.4.11 去掉未使用的 Shell 等文件，以本地覆盖文件运行。发布 Compose 用本地应用镜像和同版 Mailpit 替代远端拉取。实际执行停写、备份、应用重启、版本探针。将压缩备份恢复到独立空库，M1/M2/M3 分别读到 5/4/3 条成功迁移和 M2 的 3 个用户。调整后的 TCP 健康检查也已验证。
- 使用一次性本地 Registry 验证 Docker 导出、加载、推送和四个摘要对应的配置 ID 一致。未连接华为云 SWR。
- actionlint、Ansible 语法、临时本地目录上的 Ansible 文件传送与清理、两套 Compose 渲染通过。11 项部署逻辑测试模拟 Docker/探针故障与回退，不能代替真实的生产回退演示。

复验时向探针传错 SHA，检查正常拦截。在独立副本里禁用迁移比较，预期的两项用例失败，原版 11 项通过。停写前、重启后、从新备份恢复到另一个空库后均查到 17 条预约、3 个用户和 4 张工单。生产审批条件仅用 6 组模拟输入验证。

## 12 月 22 日补充验证

针对 ECS 连接 Docker Hub 超时，部署清单改为六个 SWR 摘要。13 项单测、actionlint、两套 Compose 渲染通过。使用六个临时容器验证取镜像 ID 的流程，停掉一项后能拦截。用已有本地应用镜像和精简版 MySQL 跑过六镜像导出、加载和临时 Registry 推送，逐项确认清单摘要对应的配置 ID 与本地一致。临时仓库另用 Skopeo 按 Docker Schema 2 逐项推送并回读标签，六项均匹配。单测模拟 Mailpit 摘要在本机缺失，验证旧服务未被停止。未访问真实 SWR 或 ECS。

#8 已合并。保留 M2 评审中的旧 M1 路径历史回执问题，需在不重放时也显示 CANCELLATION_RECEIVED，重放后按事件去重并保留首次接收时间。首次演示使用全新测试库。同步 main 时三份文档冲突由人处理，保留双方记录。

## 还要验证

先看 [部署手册](DEPLOYMENT.md)。准备 GitHub 环境、SWR、SSH 网络后，验证官方完整镜像、GitHub 运行器、Ubuntu 22.04 实机初始化及重复执行、SWR 真推拉、test 更新、生产独立审批与回退。Ubuntu 24.04 也需空机实测。#8 合入后补跑专项脚本及两种旧库路径的真实升级。测试用服务只在本地短暂运行，未改 ECS 或生产环境。

本地 Bash 复验可用下列命令。需 JDK 21、Node 24、Python 3.11+、Docker Compose v2、jq 和 Maven。务必用独立空白目录与隔离 Docker 环境，脚本有停服务及写测试数据操作。

```bash
set -euo pipefail
bash scripts/init-local.sh
bash scripts/maven.sh -B verify
node --test scripts/test-slots.test.mjs
(cd web && npm ci && npm run build)
bash scripts/cd/validate.sh
export BUILD_SHA="$(git rev-parse HEAD)"
bash scripts/cd/build.sh
dc() { docker compose --env-file .env -f infra/compose.yml "$@"; }
trap 'dc down' EXIT
dc up --no-build -d --wait
python3 scripts/cd/probe.py "$BUILD_SHA"
node scripts/smoke.mjs
bash scripts/cd/common.sh
node scripts/m1-regression.mjs
node scripts/resilience.mjs
```
