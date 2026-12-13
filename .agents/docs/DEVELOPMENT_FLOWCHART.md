# EhReader 开发流程图

更新日期：2026-12-13。阶段见[开发流程](DEVELOPMENT_FLOW.md)，版本算法见[发布规范](RELEASE_POLICY.md)，权限见[仓库管理](REPOSITORY_WORKFLOW.md)。模型选择参考[节点推荐组合](DEVELOPMENT_FLOW.md#节点推荐组合)，不改变授权条件。

代码变更的各阶段都适用[提问与确认规则](DEVELOPMENT_FLOW.md#代码变更中的提问与确认)。需要用户澄清或决定时及时提问，收到答复后再执行依赖该答复的操作。

```mermaid
flowchart TD
 A[1. 核对任务、分支与工作区，需求归入现有总文档] --> B[2. 本地开发与版本准备]
 B --> V{如何准备版本}
 V -->|明确要求远端快照| FIX[固定指定提交，保留原版本] --> C
 V -->|第四段已为 99 且需递增| LIMIT[报告上限并中止本次升版和打包] --> Z
 V -->|缺 develop 目标版本| W[询问缺少的版本信息]
 W --> B
 V -->|普通检查、同次重试或指定本地版本| C[3. 必要检查与最终材料]
 V -->|准备推 develop| BASE[查远端最高版本，比较本地与远端升版位]
 BASE --> VALID{目标版本和安装编号合法}
 VALID -->|否| BLOCK
 VALID -->|是| CROSS{是否跨版本}
 CROSS -->|否| PREP[准备三段版本] --> TESTED{本地测试通过且仅升版，证据完整}
 TESTED -->|是| VERSION[核对版本及安装编号，跳过本地 Docker 构建] --> C
 TESTED -->|否| FULL[按原检查矩阵执行本地验证] --> C
 CROSS -->|是| ASK[询问一次，默认按远端正常规则并列明发布后果]
 ASK -->|明确同意| PREP
 ASK -->|中止| Z
 V -->|本地新测试包未指定版本且可递增| NEXT[自动递增第四段] --> C
 C --> OK{必要检查通过}
 OK -->|否| REC[按失败分类留证，修复或暂停]
 REC --> B
 OK -->|是| D[4. 最终审核单与提交前记录]
 D --> LC[5. 代码任务按持续授权在 develop 本地提交]
 LC --> UP{明确要求上传且版本与测试条件满足}
 UP -->|否| LOCAL[仅本地交付]
 LOCAL --> Z[9. 核对记录与真实结果]
 UP -->|是| MODE{用户指定的目标}
 MODE -->|独立快照| SNAP[核对指定提交，按原版本推送新的 develop-六位UUID 分支]
 MODE -->|develop| RECHECK{远端基准及目标仍与审核时一致}
 RECHECK -->|否| BASE
 RECHECK -->|是| PLAN[核对源码 SHA、三段目标版本和上传计划]
 PLAN --> P{版本及计划是否合法且与授权一致}
 P -->|是| ROUTE{最左侧变化位}
 P -->|否| BLOCK[停止本次推送，报告版本或工具冲突]
 BLOCK --> Z
 ROUTE -->|第三位| PUSH[推 develop，跟踪基础检查与 Debug 构建]
 SNAP --> VERIFY[不打 Tag、不跑 CI，核对远端 SHA，汇报分支名与提交]
 VERIFY --> Z
 ROUTE -->|不升版三段| SAVE[获准推 develop，仅基础检查]
 SAVE --> Z
 ROUTE -->|第一位或第二位| MP[推 develop，固定已授权版本和 head SHA]
 MP --> ELIGIBLE{当前提交具备发行资格}
 ELIGIBLE -->|是| PR[7. 助手在 PR 正文标明 head SHA 并开启原生 Auto-merge]
 ELIGIBLE -->|否| STOP
 PUSH --> CI{同 SHA 构建成功}
 CI -->|否| REC
 CI -->|是| TAG[CI 创建或复核同 SHA 独立 Tag]
 TAG -->|失败| REC
 TAG -->|成功| REPORT[汇报标签与构建附件]
 REPORT -->|默认| Z
 REPORT -->|明确要求合入 master| SYNC[非发行 PR 绑定 head SHA，核对标签和必需门禁]
 SYNC -->|未通过| STOP
 SYNC -->|通过| SYNCED[Merge commit 同步，不发布 Release] --> Z
 PR --> GATE{GitHub 必需检查、发行资格及同 SHA 构建通过}
 GATE -->|等待中| GATE
 GATE -->|失败或冲突| STOP[停止合并并报告，复核受影响内容]
 STOP --> Z
 GATE -->|是| MERGE[GitHub 原生 Auto-merge 执行 Merge commit]
 MERGE --> RELEASE[8. 固定 merge SHA 正式构建、原证书签名和包校验]
 RELEASE --> PASS{附件和发布校验通过}
 PASS -->|否| FAIL[停止发行，按发布规范恢复]
 FAIL --> Z
 PASS -->|是| PUB[正式 Tag、完整上传并公开 Release]
 PUB --> Z
```

- 推 develop 时以远端基准的最左变化位分流，提交目标版本为三段。独立快照保留原版本，核对方法见[发布规范](RELEASE_POLICY.md#独立源码快照)。
- 第一、二位确认版本并明确授权推 develop 后，助手创建 PR 并开启原生 Auto-merge。GitHub 等待门禁通过后合并并触发发行，无需二次合并确认。
- 第三位构建后创建独立 Tag，非发行同步须单独授权，第四位仅本地 ARM64 Debug。远端快照只由用户明确指定，单独核对新分支和提交。
- [版本专项校验](LOCAL_DEVELOPMENT.md#推送前的版本专项校验)仅影响本地重复构建，远端 CI 和正式发行检查照常执行。
- 本地必要检查不因远端不运行 CI 而免除；失败、取消、NO-SOURCE、未运行分别记录。复用与恢复见开发流程，不绕过保护或强推。
- 开启原生 Auto-merge 后 GitHub 可独立等待及合并；追加内容前先关闭，重新核验授权与新 SHA 后再开启，开启时的 SHA 匹配不永久锁定 PR。助手可交付等待状态，不承诺本地后台监控。
- 目标流程与当前实现的差异见[部署与验收状态](RELEASE_POLICY.md#部署与验收状态)。提交前写已知记录，提交后 SHA/CI 留 temp 或 CI summary，不循环提交。
