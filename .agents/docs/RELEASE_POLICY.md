# 版本与发布规范 — V3.1

本文件是版本号、构建分流、签名、Tag 和 Release 的权威来源。2026-12-13 更新目标规则。授权及原生 Auto-merge 边界见[仓库管理](REPOSITORY_WORKFLOW.md)，执行前核对[部署与验收状态](#部署与验收状态)。

## 按版本位置分流（目标规则）

历史发行例外（2026-11-22 用户批准）：从 1.8.15（10815）升级至 1.9.0（10823）走正式发行流程。develop 构建、master PR 门禁、正式签名与附件校验均按第一位路径执行。

先确定本次操作。交付本地测试包按第四位处理，明确要求推送远端临时分支按[独立源码快照](#独立源码快照)处理。向 `develop` 上传时，将目标三段版本与推送前固定的 `origin/develop` 逐段按数字比较。省略第四位等同 0，最左侧不同位必须提高，右侧可重置。禁止前导零、负数、版本回退或只改安装编号。

| 最高变化位 | 上传目标 | 后续动作 |
| --- | --- | --- |
| 第一位、第二位 | develop | 确认最终版本且明确授权本次上传后，助手创建同仓库 develop → master PR 并开启原生 Auto-merge。GitHub 等待同 SHA 的完整 Debug 构建及全部必需检查通过后以 Merge commit 合并，随后基于实际合并提交正式构建、签名、打 Tag 和发布，无需二次合并确认 |
| 第三位 | develop | 基础检查及完整架构 Debug 构建成功后创建独立 Tag，汇报标签和附件。默认不合并，不创建 Release |
| 第四位 | 本地 develop | 新交付默认自动加 1，按要求生成 ARM64 Debug，交付后结束 |
| 不升版 | 获准后 develop | 同一三段版本且安装编号相同，仅运行基础检查。发行修复另按下文核验原始基准 |

### 独立源码快照

- 仅当用户明确要求推送远端临时分支时，固定本次指定的提交 SHA，核对将上传的内容。用 `node scripts/upload-plan.mjs --snapshot <完整SHA>` 生成只读计划，保留该提交的三段或四段版本号。快照只保存源码，不打包、不占用测试序号、不改变 `develop` 的升版基准。
- 使用新的 `develop-六位UUID` 分支，例如 `develop-a1b2c3`。后缀取 UUID 去连字符后的前六个小写十六进制字符。推送仅创建该分支引用，不附带任何 Tag。重名重新生成，不覆盖已有分支。推送后核对远端完整 SHA，报告分支名与提交。结果不明时先查原分支和 SHA。
- 快照不运行远端 CI，不创建 PR、Tag 或 Release，不自动合并或删除。后续要求上传到 `develop` 时，重新核对该次授权、三段版本和最新远端基准。

### 基础验证与打包分离（P1-13）

Basic quality 在 develop 推送、目标为 develop 或 master 的 PR 和明确的 develop 手动入口运行，包含编码、文档、Node 测试和事件及版本门禁。前三位升版推送到 develop 时，Development Debug 执行 Spotless、适用测试、lintDebug、完整架构打包、APK 和原生源码验证。PR 复用同 SHA 的构建证明，Release readiness 还要检查发行资格、版本和签名。合并后重新构建正式包。

临时 develop-六位UUID 分支不匹配 push 触发器；手动 CI 也只允许 develop。旧 brody 分支仅保留 Git 历史，不再配置 CI 兼容入口，不迁移或删除。Tag push 不触发构建。手动 repair_debug=true 只修复第一、二、三位构建，必须核对原始升版前 base_sha 和对应推送记录；手动入口不自动创建 PR 或发行。

### 比较基准与合法性

- 推送到 develop 前先 fetch，读取最新 origin/develop、origin/master 和最高公开正式 Release，按各段数字比较并列出远端最高版本。临时快照不参与。以推送前的 origin/develop 判断本次变化位，以 master 和公开正式版校验发行资格。核对历史安装编号时读取当时的实际值。
- 固定远端基准和已审阅的本地提交完整 SHA，核对祖先关系、全部待推送内容及上传计划。远端变化时重新比较，实际 push 用 before/after 复核。
- 本地 ARM64 Debug 测试包以当前 `app/build.gradle.kts` 中 `versionName` 的前三段为基线，第四段为本地测试序号。用户要求交付新测试包且未指定版本时，助手按工作区 `release/` 下的成功交付记录核对同一基线的最高序号，记录不全时结合验收记录与版本提交历史确认。首包从 `.1` 开始，后续按已成功交付的最高第四段自动加 1，例如 `1.9.0.9` → `1.9.0.10`。仅用于验证的构建不占用序号。`.99` 是最后一个合法序号。再次递增会越界时，立即中止本次升版和打包，报告原因，不进位、不询问改升其他段。同一版本、同一 SHA 的失败重跑沿用原编号。APK 内的 `versionName` 使用完整四段，`versionCode` 按[安装编号规则](#安装编号规则)计算。
- 远端历史四段版本可作比较基准。新推送到 develop 的目标提交、master 合并版本和正式发行使用三段。临时分支允许保存原始四段源码。
- 从本地测试版转到 develop 时，准备高于已交付测试版的合法三段版本。例如 `1.9.0.11` 可升至 `1.9.1` 或 `1.10.0`，直接删去 `.11` 会使安装编号回退。本地测试通过后仅修改版本号的，按[版本专项校验](LOCAL_DEVELOPMENT.md#推送前的版本专项校验)跳过重复本地构建。远端版本比对、跨版本确认、上传计划、同 SHA 构建证明和正式发行检查均保留。
- 推送前使用 `node scripts/upload-plan.mjs --base <origin/develop完整SHA> --highest-release <最高正式版Tag> --expected <预期变化位>` 核对计划。先查询公开正式版并取回对应 Tag，排除草稿、预发布和临时分支。预期变化位取 1、2、3，普通保存取 0。命令只读本地已同步的引用，输出基准 SHA、源码 SHA、版本、安装编号、远端最高版本和分流结果。`requiresConfirmation` 为真时按下文核对本次确认，不能把默认选项当作用户答复。
- 第一、二位采用 GitHub 原生 Auto-merge：助手用现有用户身份创建 PR 并开启 Merge commit 自动合并；不往仓库存放新增 App/PAT，不使用工作流 GITHUB_TOKEN 创建或合并 PR。固定已审阅源 SHA、版本和上传范围，开启时核对 head；原生合并等待门禁，可在助手离线后继续。追加提交后重新审阅授权及版本，不能把开启时的 SHA 匹配当作后续永久锁定。
- 正式版本的前两段按数字依次比较，须高于最高公开正式版和 PR 的 master 基准。例如 `1.9.9 → 1.10.0`、`1.99.9 → 2.0.0` 均可进入发行。版本和安装编号须递增，Tag 须可用。合并后复核实际 merge SHA 的第一父提交。
- 第一、二位获准发布后，创建 PR 时在正文中单独放一行上传计划的 `releaseMarker`，例如 `<!-- ehreader-release 0123456789abcdef0123456789abcdef01234567 -->`，实际值使用 PR head 的完整 SHA。它只绑定已核对的提交，不授予发布权限。追加修复提交时先关闭 Auto-merge，重新核准后将标记替换为新的 head SHA，再跑门禁。合并前后均要求唯一标记与 PR head 一致，合并后还复核第二父提交。发布说明移除该标记。

### 跨版本确认

1. 在准备升版前记录本地起始版本。对于推 develop 的合法三段目标，分别判断从本地起始版本和从远端 develop 到目标版本的最左变化位。以用户明确指定的升版位为预期，未指定时采用本地比较结果。远端比较结果与预期不同，或远端最高版本与 develop 对应的升版路径冲突时，触发一次跨版本确认。相同版本的普通保存和已核准的同次失败重试按各自规则执行。
2. 在改版、推送前列出本地起点、远端基准、最高版本、目标版本及实际后果。默认选项为“按远端正常规则执行”，写明具体升版位和是否正式发布，另提供中止选项。收到明确答复后继续，预选本身不构成授权。对相同输入只问一次，已明确的推送授权继续有效。版本回退、编号越界或发行门禁失败不能通过确认放行。
3. 例如本地 `1.10.0.5` 准备升至 `1.10.1`，按本地是第三位，远端 develop 为 `1.9.0` 时按第二位处理。默认选项为“按第二位升版，获准推送后进入正式发布流程”。若推送前基准或目标变化，重新计算，原答复仅适用于已确认的范围。

### 开发 Tag、失败与重复事件

第一、二位仅在正式发行时创建 Tag。第三位由 `Development Tag` 在同一 develop 提交的 Basic quality 和 Development Debug 成功后创建轻量标签（如 `v1.9.1`），指向实际构建提交。标签仅提供源码快照，APK 和报告保留在 Actions。不生成 Release、草稿或发行说明，不改变 Latest。第四位、普通保存、PR 和独立快照均不创建 Tag。

仅标签任务有开发 CI 的写权限。重跑复核同名引用，同一提交可复用，不同提交拒绝覆盖。旧规则下漏建的第三位标签可用原始升版前的 `base_sha` 在 develop 执行 `repair_debug=true`，先追溯实际升版推送，再完整构建和打标签。已有标签不随同版本后续保存移动。

### 第三位非发行同步

仅用户明确授权合并时，使用同仓库 develop → master PR，正文单独写 `<!-- ehreader-sync 完整headSHA -->`，不可同时写发行标记。先完成标签任务。保留 Basic quality 与 Release readiness 保护。后者核对 master 基准、第三位升版、未发行、同 SHA 独立标签和真实 develop 构建（含标签任务），并核对最新 PR 意图。通过后以 Merge commit 合并。该路径不使用正式签名，不进入正式发布任务。发行路径仍须使用唯一匹配的发行标记并满足全部正式门禁。

同一 SHA 的临时失败可按现有恢复规则重跑；源码修复产生新 SHA 后须重新验证，并明确原始升版基准，不能因同版本而静默跳过构建。修复后的自动合并必须覆盖重新核验的最终内容和权限。正式 Tag/Release 恢复规则见下文。

### 部署与验收状态

**2026-12-13 已在 develop 验证 1.9.1 的基础检查和完整 Debug 构建。独立开发标签与非发行同步的本次线上结果以 Actions 记录为准。** [版本判断](../../scripts/version-policy.mjs)和[上传计划](../../scripts/upload-plan.mjs)区分正式发布、开发构建、本地测试和独立快照。[开发 CI](../../scripts/ci.mjs)、[构建证明](../../scripts/development-build-gate.mjs)和[正式发行](../../scripts/release.mjs)共同核对实际升版位与提交。以下为历史记录。

2026-11-14 当时本地版本为 1.8.16 / 10818，第三位快照已推送 develop-25f826，源 SHA dde7a14ff8b3e241e5c23a28260404b3f65f6b40；远端 develop 未变化，对该 SHA 查询到 0 个 Actions 运行，未创建 PR/Tag/Release。证据见工作区 [快照验证](../../../temp/2026-11-14-upload-1.8.16/remote-verification.json)。此前 1.8.15.2 / 10817 是历史本地测试版，不再是当前配置。

远端只读核查：Allow auto-merge、Merge commit 已开启；master 必需检查已为 GitHub Actions 的 Basic quality 和 Release readiness，strict/enforce_admins 均为 true，必需 Review 人数为 0。旧 build / Release build 迁移待办已完成，不再写成尚待迁移。保护现状仍须在每次部署/开启自动合并前核实。

2026-11-14 的记录显示，当时第一位正式发布流程新增了同 SHA 构建证明门禁，完成了本地适配，远端实测待确认。

### 原生 Auto-merge 与构建证明

- 助手确认本次第一位或第二位上传授权、最终版本和全部待上传内容后创建 PR，可在 develop 构建等待期间开启 Auto-merge。使用当前用户或已有本地账号认证，例如 gh pr merge PR编号 --repo haorengg12/EhReader --auto --merge --match-head-commit 完整SHA；不使用 --admin，不新增仓库凭据。开启前核对 PR 状态、同仓库 develop → master、完整 head SHA、Merge commit 许可及实际保护。
- 原生 Auto-merge 只等待服务端必需检查，不会自动创建 PR、自动计算版本数字，也不替助手审阅变更。只开启仓库开关不会让每个 PR 自动合并；每个符合发行路径的 PR 都要由助手或用户开启。
- 已有必需检查 Release readiness 保持原名，仅增加 actions:read 与 pull-requests:read 查询权限；版本、签名、Tag 预检成功后，scripts/development-build-gate.mjs 最多等待 30 分钟。只查询本仓库 ci.yml、develop、精确 PR head SHA 的最新 push 或 workflow_dispatch 运行，并查询该运行最新 attempt 的 jobs；整体运行、Basic quality 和 Development Debug 必须均真实成功，不能用 PR 构建、其他 SHA 或 skipped 结果代替。
- 没有运行或排队/构建未完成时保持检查进行中；最新运行失败、取消或跳过打包时失败，不回退旧成功。超时仍阻止合并，原构建成功后可重跑原 PR 的 readiness；同 SHA 手动修复必须满足原始 base_sha 门禁且真实运行 Debug。只重跑失败 jobs 若导致最新 attempt 缺少必需任务，须重跑全部 jobs，不能拿旧 attempt 拼装通过。读取证据后复查 run attempt、最新运行及 PR head/base，变化则重新等待或失败。
- PR 检查按 PR 编号互斥并取消旧运行；PR 追加提交后使用新 SHA 重新检查。master 更新且严格同步要求阻止合并时，先同步分支、重验范围和新 SHA；若普通同版本 push 跳过 Debug，使用明确原始基准的手动修复入口重建该新 SHA，不复用旧 SHA 构建。
- 原生 Auto-merge 会跟随 PR 新提交；--match-head-commit 只约束开启操作时的 head，不是永久冻结。Auto-merge 开启后不继续追加未经核验内容；需修改范围/版本或撤回授权时先关闭该 PR 的 Auto-merge，再修改并重新核验后开启。来源不符、失败、冲突或竞争时不绕过门禁。
- GitHub 接管等待、合并及合并后的发行；助手结束任务时如实报告等待状态和 PR/流水线链接，不承诺本地后台监控。官方规则见 [Auto-merge](https://docs.github.com/en/pull-requests/how-tos/merge-and-close-pull-requests/automatically-merging-a-pull-request)、[gh pr merge](https://cli.github.com/manual/gh_pr_merge) 与 [工作流触发限制](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/trigger-a-workflow)。

### 发布边界

只有同仓库 develop → master 的已合并 PR 事件可正式发行。第一、二位均须确认最终版本并明确要求上传。直接推送 master、推 Tag 和手动构建都不能触发发布。

发行资格须对应本次获准的版本、原始 develop 推送基准和当前 PR head SHA。PR 预检和合并后发行都要核对。第三位也会构建成功，仅凭 Debug 成功或相对 master 的版本差异无法证明发行资格。发行 PR 等待期间，追加提交前先关闭 Auto-merge，复核新提交的用途、授权和构建。手动修复只能补构建证明，不能用任意旧基准改变上传路径。

## 版本的唯一来源

- `app/build.gradle.kts` 中的 `versionName` 是升版时唯一需要维护的版本值，`versionCode` 由[安装编号规则](#安装编号规则)动态计算。逻辑版本分四段，develop 上传目标和正式版使用三段，本地 Debug 可使用正数第四段，源码快照保留原版本，第四段为 0 时省略。
- 普通维护保留版本。交付本地测试包时按[比较基准与合法性](#比较基准与合法性)准备版本。上传目标版本不明确时只问缺少的信息。最终版本确认、测试安排和上传授权沿用[开发流程](DEVELOPMENT_FLOW.md)；不能从沉默、构建成功或普通本地提交推断发布许可。
- Release readiness 仅接受同仓库 develop → master 的精确 PR head。[非发行同步](#第三位非发行同步)独立检查。正式发行核对三段版本、第一或第二位提升、该提交的发行资格、未用 Tag、严格递增安装编号及四项签名配置；等待同 SHA 的 develop 构建成功，但不重复构建、不创建 Tag 或 Release。合并后完整正式构建、签名和资产校验仍须通过。

### 安装编号规则

- 构建从 `versionName` 自动解析四段整数 `A.B.C.D`，省略的第四段按 `0` 计算。每段限定在 `0`～`99`，将四段各补足两位后按顺序拼接，`versionCode = A × 1000000 + B × 10000 + C × 100 + D`。前导零用于说明分段，Gradle 和 APK 使用十进制正整数，范围为 `1`～`99999999`。版本段或计算结果越界时停止构建。
- 下表展示公式的计算结果。新规则从下一次正常升版启用。比较过渡前的 Git 基准和已出包版本时，读取当时的实际 `versionCode`，例如 `1.9.0 / 10823`、`1.9.0.1 / 10824` 和 `1.9.0.2 / 10825`。

| `versionName` | 两位分段 | `versionCode` |
| --- | --- | --- |
| `1.9.0` | `01 09 00 00` | `1090000` |
| `1.9.0.3` | `01 09 00 03` | `1090003` |
| `1.9.1` | `01 09 01 00` | `1090100` |
| `2.0.0` | `02 00 00 00` | `2000000` |

- 上传计划、CI 版本门禁及 APK 校验使用同一算法核对新版本的安装编号。每次新安装版本的编号须严格大于此前已分发及本地测试包的最高编号。计算结果不足时须确认更高的版本。同一版本、同一 SHA 的失败重跑使用同一计算结果。

## CI/CD 必须执行的阶段

1. 核对仓库、pull_request closed + merged=true 事件、head=develop、base=master 和来源仓库，固定实际合并 SHA；验证三段版本格式、第一或第二位升版、已核准的 PR head SHA、递增关系及 Tag 是否已被使用。第三位开发版本和四段测试版本不得正式发行。
2. 对该提交执行格式检查、Release lint、适用测试和正式构建。必须显式运行 lintRelease；assembleRelease 成功不等于 lint 成功。
3. 使用受保护的正式签名凭据；与 v0.1.0 相同的 EhReader 独立签名证书保持更新兼容。凭据缺失、证书不符时失败，不回退到 debug 签名，不把 unsigned 当正式包。私钥及密码不进入仓库、日志、缓存或附件。
4. 验证包名 com.haorengg12.ehreader、版本、ABI 清单、签名、对齐及来源 SHA。产物必须来自本次固定 SHA 的 CI 构建，不混入本地文件或其他运行附件。
5. 构建和验证通过后创建指向该 SHA 的 Tag 与同名 Release 草稿，上传必需附件并校验大小、SHA-256 和清单；齐全后才公开。不得在附件不完整时宣布发布成功。
6. 发布记录包括版本、Tag、SHA、构建运行链接、检查结果、警告及未做的验证。遵守 GPLv3，保留原版权、许可证、第三方声明并提供对应源码和构建说明。

必需附件：所支持 ABI 的正式 APK（当前 arm64-v8a、armeabi-v7a、x86_64 及 universal）、对应源码、LICENSE/NOTICE、校验清单、验证说明。映射和原生调试符号应作为可追溯构建资料妥善保存；公开证书可随包提供，私钥禁止提供。

## 自动化与并发

- 使用一条 master 流水线完成构建、创建 Tag、上传、发布，不依赖“该流水线新建 Tag 再触发另一条流水线”才能继续发布。
- 同一版本使用互斥或等效并发控制；已公开版本不得覆盖。工作流设置 queue: max 和 cancel-in-progress: false 保留等待运行；不依赖排队顺序保证正确，运行时重新检查已发布最大版本，较旧版本拒绝发布。
- 重跑时先核对现有 Tag 目标和 Release 状态。相同 SHA 的未完成草稿可恢复；已完整公开则验证后结束；同名 Tag 指向其他 SHA 时直接失败，不强行移动。
- 创建正式 Tag 后上传失败可暂时只有草稿或待完成状态；一个正式 Tag 最终对应一个 Release，不为满足数量要求公开失败产物。独立开发 Tag 不对应 Release。

## 失败恢复

- 网络、下载、上传等临时故障：按同一来源 SHA、版本和流水线重试，恢复已有草稿，不新建版本。
- 源码、工作流或版本配置需要修复：从 develop 产生新提交，重新验证并按正式发行授权边界核对后合入 master。若原 Tag 已存在则不得把它移动到修复提交，应准备新的合法版本；若尚未创建 Tag 且版本未公开，可在审查后沿用未发布版本。
- 既有公开 Tag/Release 不因新规范而删除、覆盖或补发。废弃草稿、删除标签或回滚公开版本须单独明确授权。

## 参考与差异

参考 [Aviewer 发布工作流](https://github.com/haorengg12/Aviewer/blob/84c1715cbe6a87c78768f9b8da4c6808e1f006d2/.github/workflows/release.yml) 的分阶段构建、附件命名与汇总发布。EhReader 不采用其调试签名回退和允许必需附件失败后继续的方式。Flutter 命令及版本配置不能直接移植到本项目。

## 现有实现与签名配置

以下描述本地实现；远端部署及验收仍按上文分别核实。

- `.github/workflows/ci.yml` 在 develop 前三位升版时运行 Debug 构建。推送运行标题记录事件的 `before`，补构建标题记录 `base_sha`。同版本修复沿同仓库、同分支、同 SHA 的实际推送逐次回查到首次升版。缺少记录或基准不匹配时中止，不能自选更早的提交把第三位构建变成正式发布。
- `.github/workflows/release-readiness.yml`：仅目标 master 的 PR 运行 `Release readiness`，在合并前核对标记、版本及同 SHA develop 构建证明，按用途核对正式签名配置或独立开发标签。独立工作流避免 develop push 上的 skipped 同名检查干扰必需检查结果。
- `.github/workflows/releases.yml`：仅正式发行标记的已合并 PR 运行发行任务，核对同仓库 develop 来源、master 目标；固定 merge_commit_sha。直接 push master、手动触发、push Tag 不发布。GitHub 的已合并 PR 事件用于区分真正合并与普通推送。
- `scripts/release.mjs`：合并前只读 readiness、合并后版本/事件门禁、包校验、源码附件、Release 草稿和远端附件散列核验。`scripts/release.test.mjs` 验证误触发和版本冲突边界。`scripts/native-sources.mjs` 从每个 ABI 的 CMakeCache 找到隔离的 Nettle 源码，比较实际源码散列后打包，禁止回退到共享旧目录。
- 正式 CI 所需 repository Secrets：EHREADER_KEYSTORE_BASE64、EHREADER_STORE_PASSWORD、EHREADER_KEY_ALIAS、EHREADER_KEY_PASSWORD。私钥使用 v0.1.0 的同一 EhReader 密钥，不能重新生成另一把；证书 SHA-256 固定在发布脚本。仅在获准时将密钥配置到 GitHub，禁止写入 Git 或输出密码。
- 工作流临时解码 keystore 到 runner.temp，权限 600，构建结束删除；不缓存正式构建，凭据只传给签名构建步骤。
- 失败后重跑原合并事件；不提供绕过合并条件的手动发布入口。已公开版本不覆盖；同提交草稿可补全，标签冲突失败。
- 既有 0.1.0 (100)、0.1.1 (101) 不得复用；版本历史始终从远端公开发行读取，不能靠修改 Tag 名字规避版本冲突。

## Release 页面

参考 Aviewer v0.2.7 的版本标题、下载徽章和架构下载表。EhReader 仅列 Android arm64-v8a、armeabi-v7a、x86_64 和 universal，不展示本项目没有的 iOS/Windows 包。

页面包含更新内容/PR、版本与 versionCode、Tag、完整来源 SHA、CI 链接、SHA256SUMS、验证说明、GPL 和对应源码下载。设备测试未执行要明确标记；NO-SOURCE 不写作“全部测试通过”。必需附件全部上传并核对远端大小和 SHA-256 后才公开。

页面模板位于 EhReader 仓库的 [`.github/RELEASE_TEMPLATE.md`](../../.github/RELEASE_TEMPLATE.md)，由 `scripts/release.mjs` 从固定合并提交读取并渲染。更新内容自动采用合并时的 PR 标题和正文；正文为空时提供 PR 与提交历史入口。完整变更链接从上一已公开版本指向本次 Tag，首次发行则链接固定 SHA 的提交历史。恢复草稿时重新应用同提交模板和标题，不修改已公开 Release。

模板可用占位符：`repository`、`tag`、`version`、`version_code`、`download_base`、`sha`、`run_url`、`changes`、`history`，均使用 `{{名称}}`。预检会验证占位符；未知名称失败停止。PR 正文中的同名文本不会被二次替换。

参考：[GitHub 合并事件](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows)、[并发队列](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency)、[Aviewer Release 页面](https://github.com/haorengg12/Aviewer/releases/tag/v0.2.7)。
