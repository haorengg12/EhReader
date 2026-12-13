# EhReader AI 协作入口

适用仓库：haorengg12/EhReader。规范更新日期：2026-12-13。

请按本入口及其引用规范执行。开始只读本文件和[开发任务流程](.agents/docs/DEVELOPMENT_FLOW.md)，确认任务所在阶段、范围和验证计划；进入下一阶段前再读对应规范，不在开工时批量读取全部文档。同一任务内已读且未变化的内容直接复用。

## 最小执行约束

- 模型与推理等级参考[开发流程节点推荐组合](.agents/docs/DEVELOPMENT_FLOW.md#节点推荐组合)；默认沿用 GPT-6.1 Sol + High，需要升级时给出理由，由用户决定是否切换。
- 先检查分支和工作区，保留其他任务改动。默认分支 master，日常开发分支 develop。
- 需求统一维护在工作区根目录的[需求分析记录整理](../需求分析记录整理.md)；无特殊说明不另建需求分析文档，禁止在 `.agent/docs` 或 `.agents/docs` 生成需求文档。已完成项仅保留简述及必要状态，同一要求只在所属需求处展开；存放细则见[目录约定](.agents/docs/LOCAL_DEVELOPMENT.md#工作区目录约定)。
- 每次任务按流程推进；跳过不适用阶段须说明原因，不把模拟、未执行、NO-SOURCE 或失败称为通过。
- 每次代码变更中，遇到需要用户澄清或决定的问题时及时提问，收到答复后再执行依赖该答复的操作。详见[代码变更中的提问与确认](.agents/docs/DEVELOPMENT_FLOW.md#代码变更中的提问与确认)。
- 每次数据库表关系或结构改变，按[数据库文档同步规则](.agents/docs/CODING_STANDARDS.md#数据库文档同步)在同一次修改中更新相关文档与 schema。
- 工作区目录按[本地开发规范](.agents/docs/LOCAL_DEVELOPMENT.md#工作区目录约定)管理：规范在仓库内 `.agents/docs`，本地 arm64-v8a 产物放工作区 `release`，临时文件放 `temp`，废弃文件或目录回收到 `trash`；两个根目录 AGENTS.md 保留为入口。临时日志、排查记录等按[临时文件规则](.agents/docs/DEVELOPMENT_FLOW.md#临时文件存放)管理。
- 版本默认策略、审核单和失败恢复按[开发流程](.agents/docs/DEVELOPMENT_FLOW.md)；每次代码修改完成并通过必要检查后，按[本地提交约定](.agents/docs/REPOSITORY_WORKFLOW.md#本地代码提交约定2026-11-10)在 develop 做一次本地 Git 提交，不创建 Tag、不自动推送。上传需相应授权，第一、二位路径按条件授权由助手创建 PR 并开启 GitHub 原生 Auto-merge；实质变更重新核验受影响结果，不沿用旧包验收、不强推。
- 用户要求交付本地新测试包且未指定版本时，助手按[版本准备规则](.agents/docs/DEVELOPMENT_FLOW.md#版本准备第-2-阶段)自动递增第四段，无需再问。普通验证构建不升版。第四位仅用于本地 Debug，保存在本地 develop；推 develop 须准备合法三段版本，不创建测试 Tag 或 Release。
- 本地测试通过后准备推 develop，仅升版时按[版本专项校验](.agents/docs/LOCAL_DEVELOPMENT.md#推送前的版本专项校验)跳过重复的本地构建，保留远端 CI 和正式发行检查。
- [发布规范](.agents/docs/RELEASE_POLICY.md)规定目标分流与部署状态。第一、二位确认版本并明确授权上传后，由助手创建 develop → master PR 并开启原生 Auto-merge。GitHub 等待同 SHA 构建及门禁后以 Merge commit 合并，无需二次确认。仅本仓库该 PR 合并事件可正式发行。第三位推 develop，通过完整 Debug 构建后由 CI 创建独立 Tag 并汇报，不发布 Release。仅用户明确要求时按非发行同步规则合入 master。用户明确要求推送远端临时分支时，按指定提交原版本新建 develop-六位UUID 分支，不打 Tag，不跑 CI。
- 版本、签名或发布条件不满足时失败停止；不得用调试签名冒充正式包，不改写既有 Tag。
- 保留 GPL、上游版权和 Git 历史。旧仓库 haorengg12/EhViewer 不在写入范围。
- 记录的生成、追加与提交后证据按[流程记录要求](.agents/docs/DEVELOPMENT_FLOW.md#最后一步追加到-acceptancemd)，保留历史及实际结果，不为追写 SHA/CI 制造循环提交。

授权细节在提交阶段读取[仓库管理](.agents/docs/REPOSITORY_WORKFLOW.md)。用户当次明确指示优先；有实质冲突只暂停受影响操作。文档是执行要求，不代表远端技术门禁或签名配置已经就绪。

文档维护、迁移及导航更新可使用项目技能 [docs-maintenance](.agents/skills/docs-maintenance/SKILL.md)，引用现有规范并运行仓库内检查入口。
明确要求本地打包或核验产物时可使用 [docker-build-validation](.agents/skills/docker-build-validation/SKILL.md)，先核对现有入口能力，默认 ARM64 Debug。
