# 华为云部署与验收

先用你们的 Ubuntu Server 22.04。24.04 也在支持范围，均选择 x86_64。第一次上线先只配 test。用一台 ECS 也能演示两套环境，内存紧张时把 production 放到第二台。部署会短暂停服，提前通知正在联调的同学。

## 1. 先准备云资源

1. 在华为云控制台确认 ECS 是 x86_64，系统盘建议 80 GB，单套建议 4 核 8 GB。准备允许密钥登录、有免密 sudo 权限的部署账号。默认 SSH 端口 22。空白机无需安装 JDK、Node、MySQL、Docker、Ansible 或 Codex。
2. 确认 Ubuntu 已启用 updates 和 universe，能访问软件源。Ansible 自动检查系统、安装 Python、docker.io、docker-compose-v2，设置 Docker 开机启动，创建环境目录。每次发布都会检查，首次部署由同一流水线完成。若机器已有其他 Docker 发行包或业务，先评估兼容性，选干净机器演示。
3. 先确定部署运行器到 ECS 的网络路径。默认 GitHub 托管 ubuntu-24.04。建议使用有固定出口的受信任运行器，或能访问 ECS 内网的隔离运行器，在仓库变量 DEPLOY_RUNNER 填对应标签。仅允许部署出口和管理员的受信任地址访问 SSH。普通托管运行器公网出口会变，单独放行自己的电脑无法让它连接。公开仓库不要把处理外部 PR 的机器接入内网，部署运行器须隔离、限制到受信任的 main 工作流并尽量一次性使用。构建始终用 GitHub 托管机。
4. 华为云 SWR 基础版选择华东-上海一（cn-east-3）。创建组织后，由 GitHub Actions 首次推送六个镜像。组织 `campus-platform` 初始显示 0 个镜像正常，无需手动预建仓库。确认 GitHub 发布运行器能通过公网推送，ECS 使用相同域名和独立只读身份拉取。MySQL 8.4.11 和 Mailpit v1.27.4 在 GitHub 侧按固定摘要拉取并随应用一起测试，ECS 无需访问 Docker Hub。
5. 默认 Web 只绑定回环。测试端口 18080，生产端口 28080。访问测试站可从自己电脑执行下行，再打开 http://localhost:18080 。生产同理使用 28080。需要多人访问时，优先使用受限内网入口或在云侧接入 HTTPS 负载均衡，按需将 WEB_BIND 改为 0.0.0.0，安全组仅放行负载均衡或受信任来源。不要直接公网暴露数据库、Mailpit、内部 API、管理员演示账号。当前项目使用共享演示凭据和邮件捕获，适合课程联调。

```bash
ssh -N -L 18080:127.0.0.1:18080 用户名@服务器地址
```

### 上海一首次推送

在 SWR 控制台选择「组织管理 → campus-platform → 详情 → 用户 → 添加授权」。为 GitHub 发布身份授予组织级「编辑」（上传、读取），为 ECS 拉取身份单独授予「读取」。推送账号使用支持编程访问的 IAM 用户。已有组织无需授予管理、删除或 IAM 管理员权限。若 IAM 存在显式拒绝，先核对策略。两个账号分别使用 SWR 登录指令里的 Docker 用户名与密码，保存到对应环境。临时凭据会过期，演示前确认有效期。参考华为云[组织授权](https://support.huaweicloud.com/usermanual-swr/swr_01_0015.html)和[推送镜像](https://support.huaweicloud.com/usermanual-swr/swr_01_0011.html)。

路径格式为 `swr.cn-east-3.myhuaweicloud.com/campus-platform/<镜像名>:<Git SHA>`。镜像名依次为 `campus-m1`、`campus-m2`、`campus-m3`、`campus-web`、`campus-mysql`、`campus-mailpit`。标签使用 main 本次提交的完整 40 位 SHA。工作流从仓库变量读取域名和组织，保留跨区域迁移能力。

1. 配好下文的 swr 与 test 环境，分支检查和评审通过后再合并。仅配置凭据或推送 PR 不会触发发布。
2. main 的 build 成功后，publish 通过 Skopeo 按基础版兼容的 Docker Schema 2 格式推送六个镜像，逐个从远端回读 SHA 标签，比较清单摘要和 CI 镜像配置 ID。日志应出现六条 `Verified registry tag`，任何一项不符均阻断 test。检查 SWR「我的镜像」中的六个同名仓库、私有属性及相同 SHA 标签，与本次运行 release 制品内的 release.json 逐项对照。某一项推送失败时 SWR 可能保留部分镜像，test 不会启动。
3. test 依赖 publish 成功，Ansible 初始化测试机后，用只读账号按清单强制拉取六个摘要并逐一检查本机镜像，全部成功后才进入停写和备份。成功运行的 Ansible 输出应有六条 `Verified ECS pull`。检查拉取成功、四个应用版本一致，再核对 record 生成的 tested 标签。首次验收保留同一次运行的链接。两步间无人工审批。

### 空机网络预检

下方使用上海一的 SWR 地址。用系统实际配置的软件源检查安装候选版本，避免仅凭某个网站首页的返回码判断。下列命令只刷新包索引，不安装运行环境。

```bash
SWR_REGISTRY=swr.cn-east-3.myhuaweicloud.com
curl -sS --max-time 15 -o /dev/null -w 'SWR HTTP %{http_code}\n' "https://$SWR_REGISTRY/v2/"
sudo apt-get -o APT::Update::Error-Mode=any update
apt-cache policy docker.io docker-compose-v2
```

SWR 返回 200 或 401 表示已接通镜像服务，拉取权限仍要实测。检查 apt 更新无失败，两个软件包都有候选版本。不要把含密码的 docker login 指令贴进群或 PR。ECS 能连 SWR 和 GitHub 能连 ECS 是两项独立检查。

### 首次部署前核对 SSH

在华为云控制台登录 ECS，执行 `uname -m` 和 `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`，记下架构和指纹。在自己电脑生成专用部署密钥，把公钥加到 ECS 部署用户的 authorized_keys，保留你原来的管理员登录方式。私钥只保存在安全位置和 GitHub 对应环境的 Secret 中。

在自己电脑的 Bash 里先把 ECS_HOST、ECS_USER 和 KEY_FILE 设为服务器地址、部署用户名和私钥路径。以下命令不安装任何软件。核对两边 SHA256 指纹相同后才继续最后一行。将临时文件中的完整公钥行填入 SSH_KNOWN_HOSTS。

```bash
known=$(mktemp)
ssh-keyscan -t ed25519 "$ECS_HOST" > "$known"
ssh-keygen -lf "$known"
# 先对照华为云控制台指纹
ssh -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$known" -o IdentitiesOnly=yes -i "$KEY_FILE" "$ECS_USER@$ECS_HOST" 'uname -m && sudo -n true && echo sudo-ok'
```

个人电脑连通后还需确认部署运行器能访问 ECS 的 SSH 端口。首次合并前完成下面的环境配置，否则发布会在缺少凭据或网络连接时失败。

## 2. 在 GitHub 里配置

进入仓库 Settings → Environments。新建 swr、test、production，三个环境的 Deployment branches and tags 都只允许 main 分支。swr 和 test 不启用人工审批。production 必须启用 Required reviewers，指定另一位有权限的组员，启用 Prevent self-review 并禁用绕过。流水线还查询本次运行的审批记录，不能读取或没有独立审批时直接失败。没有审批能力的套餐先只跑 test。

在 Settings → Secrets and variables → Actions → Variables 配置仓库变量。下表中标为 Secret 的值在各自 Environment 添加，避免向分支构建提供云凭据。所有环境名与键名按表填写。

| 位置 | 名称 | 怎么填 |
|---|---|---|
| 仓库 Variables | SWR_REGISTRY | `swr.cn-east-3.myhuaweicloud.com`，不含协议和路径 |
| 仓库 Variables | SWR_NAMESPACE | `campus-platform` |
| 仓库 Variables | DEPLOY_RUNNER | 可选，默认 ubuntu-24.04。自定义 Linux 运行器需有 Python 3.11+、venv、Git、ssh、gh、jq |
| swr Secrets | SWR_PUSH_USER、SWR_PUSH_PASSWORD | SWR 的 Docker 登录用户名和有效密码，关注有效期 |
| test 和 production 各自的 Secrets | ECS_HOST、ECS_USER | IP 或主机名、登录用户名。单机时主机相同 |
| 同上 | SSH_PRIVATE_KEY | 专用自动化密钥的完整多行内容，公钥预置在对应账号。不能使用需要交互解锁的密钥 |
| 同上 | SSH_KNOWN_HOSTS | 与 ECS_HOST 一致的 known_hosts 整行。先从可信的华为云控制台核对主机公钥指纹，不能只填指纹 |
| 同上 | SWR_PULL_USER、SWR_PULL_PASSWORD | 只读 SWR 登录凭据 |
| 同上 | MYSQL_ROOT_PASSWORD、M1_DB_PASSWORD、M2_DB_PASSWORD、M3_DB_PASSWORD | 分别生成并保存，首次建卷后保持稳定 |
| 同上 | SERVICE_KEY、DEMO_PASSWORD | 服务间共享密钥、课程演示账号密码。两环境分开 |
| test 和 production 各自的 Variables | WEB_PORT、WEB_BIND | 可选，默认 18080 或 28080，127.0.0.1 |
| 同上 | M2_MIGRATION_LINEAGE | 新库默认 m2，旧库须先核对 V3 历史，详见下文 |

数据库、服务、演示共六个值每项分别运行一次 `openssl rand -hex 24`。要求各不相同，32 到 64 位十六进制。存入密码管理器及对应环境 Secrets。不可用仓库示例值，不要发到聊天或截图。账号和环境变量的权限相当重要，部署用户有 sudo，Docker 管理员可读取容器环境。生产隔离要求高时用两台机器、两套身份。

仓库 Settings → Rules → Rulesets 为 main 设置 PR、至少一名其他成员同意、必过的 build 检查、解决讨论后合并。禁用直接推送和绕过。公共层、跨模块和数据库变更请受影响成员逐一评审。检查 Actions 策略允许工作流中的操作及打标签作业写入 contents，保护 tested-* 和 prod-* 标签不被改写。分支保护、审批人与 Secrets 属于 GitHub 平台配置，本次没有替你修改。

## 3. 提交到测试上线

- 分支 push、PR 都触发 [Foundation checks](../.github/workflows/check.yml)。Maven verify、时间测试、前端构建、部署单测、Ansible 语法、打包、全栈启动、版本探针、冒烟、公共层、M1 和故障恢复依次执行。任一失败阻断发布。故障脚本会写测试数据并停服务，只允许在隔离环境串行运行。
- [公共层入口](../scripts/cd/common.sh) 每次都跑登录、权限、资源、通知、撤销会话回归。同步已合并的 #8 后额外运行 common-regression.mjs。检测到对应公共层实现或交接文件却缺脚本时失败。CI 不从未审核的 PR 下载执行脚本。
- CI 从六个运行中的容器取回实际镜像 ID。只有 main 的 push 会导出这六个镜像。独立发布作业加载同一份归档，按完整提交 SHA 打标签，向 SWR 推送。release.json 保存六个不可变摘要、提交 SHA 和各服务迁移文件哈希。部署端按摘要拉取。无须在 ECS 编译。
- [部署工作流](../.github/workflows/deploy.yml) 通过 Ansible 初始化并部署全组模块。test 在进入部署时再对照 main，阻止后完成的旧构建覆盖新版本。GitHub 每个环境串行，ECS 另有文件锁。后到任务不能中断迁移。单机使用 campus-test、campus-production 两个 Compose 项目和不同数据卷、端口、目录。操作系统及 Docker 守护进程仍共享。
- 检查 Actions 中 build、publish、test、record 四阶段，确认日志包含 Verified web/m1/m2/m3 和 tested-完整SHA 标签。点击本次运行下载 accepted-运行尝试编号 中的 release.json。镜像归档保留 2 天，清单申请保留 90 天，受仓库策略限制。请长期保留已验收的清单、发布说明和对应 SWR 摘要，不要清理需要回退的镜像。
- 重试优先选 Re-run failed jobs，避免对同一提交重新构建不同镜像。相同 SHA 对应不同摘要会被拒绝。归档已过期或需要重新构建时，修复原因后走新的提交与评审流程。

运行版本可在网页根路径 /build-sha.txt、已登录的 /api/v1/system/m1/version 等接口的 buildSha 字段，以及 ECS 上 /opt/campus/test/current.json 查看。保留原 version 字段。探针会经 Nginx 登录、查询三个服务实际版本再退出。未使用发布打包脚本的本地开发版本显示 local。

若出现 `Missing deployment secrets`，只核对缺项名称和所在环境。两个调用方必须显式传递部署密钥，部署作业再从对应环境取值。不要把凭据挪到仓库变量中。修复工作流代码后需用新提交发起运行，重跑旧 SHA 仍使用原工作流。详见 [GitHub 可复用工作流文档](https://docs.github.com/en/actions/how-tos/reuse-automations/reuse-workflows#using-inputs-and-secrets-in-a-reusable-workflow)。

## 4. 生产和回退

1. 完成测试验收，保存 main 运行的完整 SHA 和 Actions URL 中 runs/ 后的数字 ID。整理本次 PR、变更说明、迁移影响和回退目标。
2. 在 Actions → Production release or rollback → Run workflow 选择 main，operation 选 deploy，填写 sha 和 test_run。工作流验证 main 历史、tested 标签、原流水线来源和成功结果。请另一人核对后在 Review deployments 批准 production。生产用已验收清单及相应提交的 Compose 配置。成功后生成 prod-deploy-运行ID-尝试编号。
3. 回退选 rollback，sha 填之前在该生产机验证成功的提交，test_run 留空，同样需要审批。脚本查本机 releases/完整SHA/verified 和原清单，迁移集合完全相同才切回旧镜像。成功打 prod-rollback 标签。演示用两个只改页面、数据库相同的版本。
4. 若标签写入失败，应用可能已经更新。先对照 current.json、网页及三个版本接口，再单独修复记录步骤。发布后将运行链接、标签和变化原因补入发布说明。

## 5. 数据、备份与排障

- 更新前检查已有卷和记录、迁移历史及 M2 路径，先拉镜像再停写。备份保存于 /opt/campus/环境/backups，内容包括三个业务库，包含敏感业务数据，限制访问并按团队策略另存加密副本。请监控空间，给原始 SQL 和压缩包预留余量。不要随意旋转数据库密码，MySQL 首次初始化参数不会更新旧库用户。
- Flyway 按服务顺序 M2 → M1 → M3 自动执行。空库默认 m2，已有 V3__maintenance_cancellation.sql 选 m1，V3__maintenance_cancellations.sql 选 m2，详见 [M2 升级说明](M2_RECONCILIATION.md)。接管已有机器要先核对卷和版本清单。检测到未登记卷、卷丢失、历史脚本改写、路径改变时会中止。禁止手改表、删除卷或自动 repair。
- 备份失败会尝试恢复旧服务。健康检查失败且迁移相同会尝试启动旧应用，本次发布仍报失败。首次部署失败、迁移变化或恢复未成功时保留 needs-inspection 和数据卷。此时 current.json 仅记录上次成功，先查容器状态、Flyway 记录和备份，再由负责人决定前向修复或恢复。确认运行状态与成功记录一致后才可解除标记。首次建库部分完成时须人工接管，不能靠重跑覆盖数据。
- 恢复演练只能在独立、已初始化的空白 MySQL 实例上执行。先用 gzip -t 检查压缩包，再通过受控客户端导入。核对三个库 flyway_schema_history 的版本与 success，核对用户、预约等记录，再启动对应应用验证。旧备份回灌会丢失其后的写入，生产数据恢复必须另行决策。
- 原始数据卷、备份、运行日志和环境配置不进 Git。真实邮件、外网 HTTPS 和 Agent 接入需单独验收。当前 Mailpit 用于演示。后续 Agent 交付时将其镜像、配置、探针和权限测试纳入同一条流水线。

## 6. 课堂演示顺序

先演示空白 ECS 自动初始化和 test 部署。提交小改动并展示 CI，另在独立 PR 故意破坏一个行为以验证失败阻断，修复后再审。展示一次含 schema 的迁移，可选 #8 合入后的 M1 V6、M2 V5、M3 V4。再演示审批通过、维修开工、取消与通知的真实跨模块状态。最后用两个兼容版本演示生产审批、更新、回退。每次对照标签、页面版本和运行记录，保留 PR 评审、失败与修复、验收和发布说明。
