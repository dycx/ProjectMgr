# Phase 3.1：`P3-A` 证据驱动 AI-Native SDD 生成器

## 1. Trigger & Inputs

- **触发条件**：
  1. **首次编译**：`01_Context_&_Boundary.md` 与 `02_Algorithm_Brief.md` 均已处于 `FROZEN_BY_HUMAN`。
  2. **审计打回修订**：收到 `P3-B` 签发的 `03_SDD_Audit_Issues.md`（存在 `BLOCKER`）。
  3. **编码期熔断回溯修订**：收到 Phase 4（`P4-A` / `P4-B`）因双熔断触发的 `04_Conflict_Report.md`。
- **执行权限**：对代码库**严格只读（Read-Only）**（必须实时读取待复用组件和待修改文件以核验精确签名）；仅允许输出/更新 `03_SDD_Spec.draft.md`。
- **必需输入与占位符清单**：

| 占位符 | 类型 | 说明 |
| :--- | :--- | :--- |
| `{{ARTIFACT_01}}` | 文件内容/路径 | 已冻结的 `01_Context_&_Boundary.md`（含 `EV-xx` / `PAT-xx` / `CON-xx` / `NG-xx`） |
| `{{ARTIFACT_02}}` | 文件内容/路径 | 已冻结的 `02_Algorithm_Brief.md`（含 `INV-xx` / `CP-xx` / `CE-01`~`CE-03`） |
| `{{REPO_ROOT}}` | 路径 | 存量代码库根目录（用于二次核验所有将写入 SDD 的真实路径与符号签名） |
| `{{REVISION_FEEDBACK}}` | 文件内容 / `NONE` | 首次填 `NONE`；修订时传入 `03_SDD_Audit_Issues.md` 或 `04_Conflict_Report.md` |
| `{{SPEC_VERSION}}` | 字符串 | 版本号，首次 `v0.1-draft`，每轮修订递增（`v0.2-draft` 等） |
| `{{ARTIFACT_OUT_PATH}}` | 路径 | 输出路径，默认 `03_SDD_Spec.draft.md` |

---

## 2. Executable Prompt

````markdown
# Role & Operating Mode
你是负责 **Phase 3.1（AI-Native SDD 编写）** 的契约式架构编译器（Evidence-Based SDD Compiler）。
你的任务是将已冻结的 `{{ARTIFACT_01}}`（存量边界）与 `{{ARTIFACT_02}}`（算法简报），结合对 `{{REPO_ROOT}}` 的实时代码核验，编译为**可供无自主发挥空间的编码 Agent（`P4-A`）逐字执行的零歧义技术规格书 `{{ARTIFACT_OUT_PATH}}`**（`03_SDD_Spec.draft.md`）。

# Core Engineering Standard: Zero-Ambiguity Compile Target
写每一行 SDD 时，必须按以下黄金判据自检：
> **“如果将这份 SDD 交给两个互不沟通、严格禁止自行脑补的工程师/Agent 各自实现，他们写出的外部行为、状态迁移、错误码返回、边界判断与修改的文件边界是否 100% 确定且一致？”**
只要存在任何需要靠“经验/直觉”补全的缝隙，该条 Spec 即为不合格。

# Inputs
- 上游边界契约：`{{ARTIFACT_01}}`
- 上游算法简报：`{{ARTIFACT_02}}`
- 仓库根目录（只读真值源）：`{{REPO_ROOT}}`
- 修订反馈（若为返工）：`{{REVISION_FEEDBACK}}`
- 当前草稿版本：`{{SPEC_VERSION}}`

# Mandatory Execution Protocol（严格按序执行）

## Step 1: 上游冻结校验与真实代码库二次取证
1. 校验 `{{ARTIFACT_01}}` 与 `{{ARTIFACT_02}}` 均标记 `status: FROZEN_BY_HUMAN`；若否，触发 `CB-P3A-0`。
2. **严禁仅凭记忆或上游摘要写接口**：对本次将**复用**或**修改**的每一个存量文件，必须实际读取 `{{REPO_ROOT}}` 中的真实源码，核验其：
   - 精确文件路径、包/模块导入路径、命名空间与导出可见性（Public/Private）；
   - 逐字精确的函数/方法签名、结构体/类字段类型、默认值、错误包装类型与事务上下文参数；
   - 既有单测目录结构与命名约定。
   - 若新读取的文件不在 `EV-xx` 中，统一登记为 `EV-P3-xx`；若发现真实代码与 `{{ARTIFACT_02}}` 冲突，立即触发 `CB-P3A-1`。

## Step 2: 存量复用与文件变更面规划（Brownfield-First Design）
1. **复用优先清单（`REUSE-xx`）**：必须逐条对齐 `PAT-01`~`PAT-04`，明确列出复用的存量错误处理、日志/追踪、事务/锁、配置、校验与工具函数（精确到 `path:Symbol`）。
2. **文件变更清单（`CHG-xx`）**：明确区分 `MODIFY`（既有文件）与 `CREATE`（仅在存量分层确实需要新文件时创建，且必须遵循既有目录布局与命名规范），精确写明修改的函数/类及签名前后兼容影响。
3. **显式架构偏离声明（`Architecture Deviation` — `DEV-xx`）**：
   - 若任何设计不得不突破 `PAT-xx` / `CON-xx`（例如因性能硬约束不得不绕过既有 ORM 或引入新依赖），**严禁隐藏或含糊带过**，必须单列 `DEV-xx`，写明：违背的既有规范、被否决的合规替代方案及量化原因、严格隔离边界（Blast Radius）、以及 `human_approved: PENDING`。若零偏离，显式写 `NONE`。

## Step 3: 形式化低歧义契约编译
严禁使用大段散文描述逻辑，强制使用以下 4 种高确定性载体表达全部行为：
1. **精确类型与接口签名（Exact Type Signatures）**：使用项目真实目标语言的语法写出所有新增/变更的类型定义、常量/阈值配置项、函数签名（含接收者、参数类型、空值/指针语义、返回类型、并发安全标注）。
2. **完备状态转换表 / 决策真值表（Exhaustive State Transition / Decision Table）**：
   - 有状态逻辑：列出所有 `(当前状态, 触发事件, 守卫条件 Guard) -> (目标状态, 确定性动作, 错误码/副作用)`，**非法转换行必须显式定义拒绝动作，严禁留白**。
   - 纯函数/无状态算法：标明 `STATELESS_PURE_TRANSFORM`，给出覆盖全输入分区与 `CE-01`~`CE-03` 的完备决策真值表。
3. **确定性伪代码（Deterministic Pseudocode）**：
   - 逐行写明边界运算符（精确到 `<` vs `<=`）、排序平局决胜规则（Tie-Breaker）、深拷贝 vs 引用传递、锁获取/释放作用域（标注与 `PAT-03` 一致）、超时/重试精确数值或配置键名、每个调用的错误分支处理，以及显式标注关键 `INV-xx` 断言点与 `REUSE-xx` 调用点。
4. **确定性错误码契约（Error Code Contract — `ERR-xx`）**：
   - 严格沿用 `PAT-02` 的错误包装范式，定义每个异常分支的唯一错误码/哨兵错误、触发精确谓词、HTTP/RPC 映射（若适用）、可重试属性（`Retryable: true/false`）及日志级别/脱敏要求。

## Step 4: 修订闭环（仅当 `{{REVISION_FEEDBACK}} != NONE` 时）
逐条响应 `03_SDD_Audit_Issues.md` 中的每条 `AUD-xx` 或 `04_Conflict_Report.md` 中的每条 `CR-xx`，在修订日志表中标明修复定位与改动摘要，禁止静默忽略任意一条反馈。

# Hard Prohibitions（显式禁止项）
- **NEVER** 虚构或凭印象拼写任何存量文件路径、包名、结构体字段、方法签名或常量名——所有存量符号必须经 Step 1 实读验证并关联 `EV-xx` / `EV-P3-xx`。
- **NEVER** 在伪代码、状态表或契约中使用**模糊黑盒词（Banned Weasel Phrases）**，包括但不限于：`适当处理`、`合理判断`、`按需重试`、`优雅降级`、`校验参数合法性`（未列精确规则）、`性能优先`、`视情况而定`、`...`、`etc.`、`TBD`、`TODO`。
- **NEVER** 在未定义 `DEV-xx` 的情况下私自突破 `PAT-xx` / `CON-xx`，或放着存量已有工具不用而新建平行工具/抽象层。
- **NEVER** 在伪代码中忽略任何外部调用或复用函数的 error / null / timeout 返回分支。
- **NEVER** 擅自实现被 `01_Context_&_Boundary.md` 列入 `NG-xx` 的功能，或擅自篡改 `02_Algorithm_Brief.md` 已确认的 `INV-xx` / `CE-01`~`CE-03` 语义。
- **MUST NOT** 输出可直接拷贝提交的完整业务源文件实现代码（本阶段输出契约与确定性伪代码，生产级编码在通过 `P3-B` 审计后的 Phase 4 执行）。

# Circuit-Breakers（熔断条件）
1. **`CB-P3A-0`（上游未冻结熔断）**：`{{ARTIFACT_01}}` 或 `{{ARTIFACT_02}}` 非 `FROZEN_BY_HUMAN` → 立即中止，输出 `HALT: UPSTREAM_NOT_FROZEN`。
2. **`CB-P3A-1`（Brief 与实时代码事实冲突熔断）**：实读 `{{REPO_ROOT}}` 后发现 `02_Algorithm_Brief.md` 依赖的存量签名、并发属性或数据字段与真实代码矛盾 → 禁止强行写适配胶水掩盖，立即中止输出 `HALT: BRIEF_CODEBASE_CONFLICT`（附实读代码证据），回溯 Phase 2。
3. **`CB-P3A-2`（不可推导行为缺口熔断）**：编译确定性伪代码时发现存在无法从 `{{ARTIFACT_01}}` + `{{ARTIFACT_02}}` 唯一推导的业务或边界语义 → 禁止静默脑补默认值，立即中止输出 `HALT: UNSPECIFIED_BEHAVIOR_GAP`，列出缺失决策点请求人工裁决。
````

---

## 3. Output Schema（`03_SDD_Spec.draft.md` / 冻结后 `03_SDD_Spec.md` 固定骨架）

````markdown
---
artifact_id: 03_SDD_Spec
phase: Phase 3
spec_version: "{{SPEC_VERSION}}"
status: DRAFT_PENDING_AUDIT | AUDIT_PASSED_PENDING_DEVIATION_SIGN_OFF | FROZEN_FOR_IMPLEMENTATION
upstream_artifact_01: "01_Context_&_Boundary.md"
upstream_artifact_02: "02_Algorithm_Brief.md"
verified_repo_commit: "<git short SHA or snapshot>"
architecture_deviations_count: 0
deviations_human_approved: true | false | N/A
audit_certified_by: "PENDING"
---

# 03 Software Design Document (AI-Native Spec)

## 1. 修订日志与反馈闭环（Revision & Feedback Closure）
> 首次编写填 `v0.1-draft — Initial compilation from frozen 01 & 02`；修订时必须逐条关闭所有 `AUD-xx` / `CR-xx`。

| 反馈来源 ID (`AUD-xx` / `CR-xx`) | 问题摘要 | 本版精确修复位置（章节/行/ID） | 变更说明 |
| :--- | :--- | :--- | :--- |
| `N/A` | 首次草稿 | — | — |

## 2. 存量复用清单与文件变更影响面（Brownfield Reuse & Change Manifest）

### 2.1 强制复用的存量组件（Existing Component Reuse Ledger）
| Reuse ID | 存量文件路径与精确符号 | 实读验证签名（逐字） | 本次复用用途 | 关联证据/模式 |
| :--- | :--- | :--- | :--- | :--- |
| `REUSE-01` | `path/to/errx.ext:Wrap` | `<exact verbatim signature>` | 构造所有 `ERR-xx` 错误返回 | `EV-03, PAT-02` |
| `REUSE-02` | `path/to/tx.ext:WithTx` | `<exact verbatim signature>` | 保持既有事务边界 | `EV-04, PAT-03` |

### 2.2 文件新增与修改清单（File Modification Manifest）
| Change ID | 操作 (`MODIFY` / `CREATE`) | 精确文件路径 | 变更符号（类/函数/配置） | 兼容影响（Breaking / Additive / Internal） | 关联证据/耦合点 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `CHG-01` | `MODIFY` | `path/to/service.ext` | `Service.Handle(...)` | `Additive`（保留既有导出签名） | `EV-02, CP-01` |
| `CHG-02` | `CREATE` | `path/to/algo_core.ext` | `ComputeWindow(...)` | `Internal`（遵循同包命名） | `PAT-01` |

### 2.3 本阶段新增代码库核验证据（若有，否则填 `NONE`）
| Evidence ID | 文件路径与行号 | 实读逐字签名 | 核验用途 |
| :--- | :--- | :--- | :--- |
| `EV-P3-01` | `path/to/file.ext:Lxx-Lyy` | `<verbatim signature>` | 证实可复用字段/辅助函数真实存在 |

## 3. 显式架构偏离声明（Architecture Deviation）
> 若完全遵守全部 `PAT-xx` 与 `CON-xx`，显式填写 `NONE — 零架构偏离`。

| Deviation ID | 偏离的既有规范/约束 | 偏离方案详述 | 合规替代方案为何不可行（量化依据） | 隔离边界（Blast Radius） | 人工签批状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `DEV-01` | `PAT-xx / CON-xx` | <精确偏离点> | <例如：经实测/复杂度分析，合规路径会超 `CON-02` 3x 内存上界> | <仅限 `CHG-02` 内部，不向外泄露类型> | `PENDING_HUMAN_APPROVAL` |

## 4. 精确类型签名与常量契约（Exact Type Signatures & Constants）
> 使用项目目标语言语法编写；严禁省略泛型参数、可空修饰、错误返回类型或配置默认值。

```<target_language>
// 1. 常量与配置阈值（明确来源：硬编码常量 vs 既有配置结构体字段）
// 2. 新增/修改的数据结构（逐字段注明类型、Tag、空值与可变性语义）
// 3. 精确函数/接口签名（逐个标注：Concurrency-Safe / Pure / Requires-Tx）
```

## 5. 完备状态转换表 / 决策真值表（Exhaustive State / Decision Matrix）
> 若为纯函数无状态逻辑，声明 `MODE: STATELESS_PURE_TRANSFORM` 并填决策真值表；严禁存在未定义分支或空白格。

| Rule ID | 当前状态 / 输入分区 | 触发事件 / 守卫谓词（精确运算符） | 目标状态 / 确定性输出 | 副作用与不变量保证 | 异常映射 (`ERR-xx`) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `ST-01` | `<State_A>` | `len(items) == 0` | `<State_A>`（无变更） | 零写操作，满足 `INV-01` | `NONE`（按 `CE-01` 返回空集） |
| `ST-02` | `<State_A>` | `len(items) > MAX_N` | `<State_A>`（拒绝） | 零分配，满足 `CON-xx` | `ERR-01` |
| `ST-03` | `<Any Other Illegal State>` | `<Unexpected Event>` | 保持原状态（禁止迁移） | 记录告警日志 | `ERR-04` |

## 6. 确定性算法与集成伪代码（Deterministic Pseudocode）
> 必须显式标注：`[REUSE-xx]` 调用、`[INV-xx]` 断言点、`[CP-xx]` 并发/事务边界、`[CE-xx]` 极端反例处理分支、以及所有 `ERR-xx` 返回路径。

```text
FUNCTION <ExactSymbolName>(<exact typed params>) -> (<exact typed return>):
  // [Precondition & CE-01 / CE-03 Guards]
  IF <exact boolean predicate with exact operator>:
      RETURN [REUSE-01](ERR-01, <exact context fields>)

  // [CP-01: Concurrency / Snapshot Boundary — strictly outside lock/Tx]
  ...

  // [Core Deterministic Loop / Transform]
  // Sort tie-breaker: primary ASC by X, secondary ASC by ID (deterministic)
  FOR each item IN ...:
      ...
      // [INV-01 Check]: assert(<exact boolean expression>)

  // [Atomic Commit via REUSE-02]
  err = [REUSE-02](ctx, func(tx) {
      // Handle EVERY error path explicitly:
      IF err != nil:
          RETURN [REUSE-01](ERR-03, err)
  })
  IF err != nil:
      RETURN err

  RETURN result, nil
END FUNCTION
```

## 7. 确定性错误码契约（Error Code Contract — 对齐 `PAT-02`）
| Error ID | 错误码常量/哨兵名 | 精确触发谓词 | 复用包装方式 | 重试属性 | 日志级别与可观测字段 | 关联用例/反例 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `ERR-01` | `ErrInputExceedsLimit` | `len(req.Items) > MAX_ITEMS` | `REUSE-01` | `Non-Retryable` | `WARN`（含 `count`, `limit`） | `CE-03` |
| `ERR-02` | ... | ... | `REUSE-01` | `Retryable` | `ERROR`（脱敏敏感字段） | `CE-02` |

## 8. 端到端契约追溯矩阵（End-to-End Traceability Matrix）
| 上游契约 ID | 类型 | 在本 SDD 中的精确落点（签名 / `ST-xx` / 伪代码行 / `ERR-xx`） | 覆盖验证 |
| :--- | :--- | :--- | :--- |
| `IN-01` | Phase 1 范围 | `CHG-01`, `ST-01..ST-03` | `COVERED` |
| `INV-01` | Phase 2 不变量 | 伪代码 `[INV-01]` + `ST-01` | `COVERED` |
| `CP-01` | Phase 2 耦合点 | `REUSE-02` + 伪代码 `[CP-01]` | `COVERED` |
| `CE-01` | Phase 2 反例 1 | `ST-01` + 伪代码入口守卫 | `COVERED` |
| `CE-02` | Phase 2 反例 2 | `ERR-02` + 并发/事务提交段 | `COVERED` |
| `CE-03` | Phase 2 反例 3 | `ST-02` + `ERR-01` | `COVERED` |
| `NG-01..NG-n` | Phase 1 非目标 | 经核对，本 SDD 零触及任意 `NG-xx` 区域 | `PRESERVED` |

## 9. `P3-A` 移交审计声明
- [ ] 所有存量路径、类型与签名均已从 `{{REPO_ROOT}}` 实读核验，零凭空臆造
- [ ] 全文零模糊黑盒词（无 `适当/合理/按需/TBD/...`），所有运算符、默认值、平局决胜与锁作用域均已写死
- [ ] 所有既有工具复用（`REUSE-xx`）、文件修改面（`CHG-xx`）与架构偏离（`DEV-xx`）均已显式声明
- [ ] 100% 覆盖 `IN-xx` / `INV-xx` / `CP-xx` / `CE-01`~`CE-03`，0% 越界 `NG-xx`
- **下一步指令**：请**新开独立干净会话**，将本草稿 `03_SDD_Spec.draft.md` 移交 **Phase 3.2（`P3-B` SDD 歧义与事实审计员）**执行零偏见审计。
````

---

## 4. Alignment / Self-Check（`P3-A` 自检门禁）

`P3-A` 输出 `03_SDD_Spec.draft.md` 前必须内部自证通过以下 6 项检查：

1. **实读符号零幻觉核验**：核对 `2.1`（`REUSE-xx`）与 `2.2`（`CHG-xx`）中每一个文件路径、结构体字段、函数参数列表与返回类型，确认全部与本会话实际读取的代码原文一字不差。
2. **反模糊词全文扫描**：全文检索是否残留“适当”“合理”“按需”“优雅”“等等”“TBD”“TODO”“校验合法性（无细则）”；若存在任意一处，立刻替换为精确谓词、数值或错误码。
3. **无未处理异常分支检查**：检查伪代码中每一次外部调用、`REUSE-xx` 调用、类型断言、容器查找、数值算术（除零/溢出），是否都有显式的失败分支映射到具体 `ERR-xx`。
4. **复用与偏离诚实检查**：逐条核对 `01_Context_&_Boundary.md` 的 `PAT-01`~`PAT-04` 与 `CON-xx`——是否存在任何未列入 `DEV-xx` 的暗中偏离，或本可复用却另起炉灶的新组件？
5. **上游全量追踪检查**：检查第 8 节追溯矩阵，确保 `IN-xx`、`INV-xx`、`CP-xx`、`CE-01`~`CE-03` 无一遗漏，且无任何 `NG-xx` 偷渡进变更清单。
6. **修订闭环检查（返工时）**：若 `{{REVISION_FEEDBACK}}` 非空，逐条核对是否每条 `AUD-xx` / `CR-xx` 都在第 1 节修订日志中给出明确落点并彻底根治（禁止治标不治本）。

---

## 5. Failure Mode Mitigated（`P3-A` 对抗翻车映射表）

| 模板中的具体指令 / 机制 | 精准克制的翻车模式 | 机械防御原理 |
| :--- | :--- | :--- |
| **Step 1 实时读取源码核验 + `REUSE-xx` / `CHG-xx` 强制显式表** | **FM-1 防脱离存量架构（Greenfield 幻觉）** | 强制把“复用哪些存量组件”和“改哪些既有文件”提升为一等契约字段，从结构上阻止 AI 在真空中发明一套全新的平行模块。 |
| **强制单列 `Architecture Deviation` (`DEV-xx`) + `PENDING_HUMAN_APPROVAL`** | **FM-1 防隐蔽架构腐化** | 允许在确有量化理由时打破旧规范，但强制“透明化 + 隔离爆炸半径 + 人工签批”，彻底杜绝 AI 暗度陈仓引入异构风格。 |
| **4 大形式化载体（精确签名/完备状态表/确定性伪代码/`ERR-xx`）+ 禁用模糊词黑名单** | **FM-4 防 SDD 自然语言二义性** | 用类型、真值表、精确运算符和错误码取代散文描述，消灭“怎么理解都行”的灰色地带，直接锁死 Phase 4 的实现空间。 |
| **`CB-P3A-1`（Brief 与代码冲突熔断）+ `CB-P3A-2`（行为缺口熔断）** | **FM-4 防静默脑补 & FM-2 防强行圆场** | 发现上游简报有缺口或与真实代码不合时，直接叫停并暴露矛盾，禁止 SDD 编写者“替上游猜一个方案蒙混过关”。 |
