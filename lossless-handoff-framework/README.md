# 无损决策交接框架（Lossless Handoff Framework, LHF）

一套面向**多独立 Agent Session 接力、纯文档交接、单文件自包含**的工程化 Prompt 与文档契约框架，用于根治跨 Session 信息有损压缩导致的**传话筒失真**与**踩入已排除旧坑**问题。

---

## 一、目录结构索引

```text
lossless-handoff-framework/
├── README.md                              # 本文件：架构拓扑、状态机、写权限隔离与回退手册
├── templates/                             # 标准化文档契约模板（直接复制至业务项目使用）
│   ├── 00_Invariants.template.md          # 全局宪法（Append-Only，贯穿全流程）
│   ├── 02_Baseline_Algorithm.template.md  # 基线算法文档（LHP / 命名空间 ALG）
│   ├── 03_SDD.template.md                 # 软件设计文档（LHP / 命名空间 SDD）
│   ├── 04_Test_Design.template.md         # 测试设计文档（LHP / 命名空间 TST）
│   └── 99_Conflict_Report.template.md     # 熔断冲突单（CONF-NNN，打回上游责任阶段）
└── prompts/                               # 5 个独立 Session 可执行 Prompt 模板
    ├── 01_clarify.md                      # 澄清（挖掘隐式假设与歧义 -> Decision Log）
    ├── 02_adversarial_review.md           # 审阅（对抗性红队攻击 -> Rejected / Gotchas / Change Queue）
    ├── 03_lossless_audit.md               # 检视（宪法回归 + 无损追溯 + 歧义扫描 + 封版门禁）
    ├── 04_strict_merge.md                 # 修改（按工单外科手术合入正文，严禁删改历史上下文）
    └── 05_implement_and_verify.md         # 开发执行（消费 SDD + 测试设计 + 宪法，内置双熔断）
```

---

## 二、业务项目落盘目录契约（文件即状态总线）

在具体业务项目中，按以下平铺结构维护各阶段交接包：

```text
docs/lhf/
├── 00_Invariants.md              # 全局宪法（Append-Only，所有 Session 启动强制首读）
├── 01_Raw_Algorithm.md           # 原始算法文档（只读上游输入，ID 前缀 RAW-*）
├── 02_Baseline_Algorithm.md      # 基线算法文档（LHP 契约，ID 前缀 ALG-*）
├── 03_SDD.md                     # 软件设计文档（LHP 契约，ID 前缀 SDD-*）
├── 04_Test_Design.md             # 测试设计文档（LHP 契约，ID 前缀 TST-*）
└── 99_Conflicts/
    └── CONF-001.md               # 跨文档/代码库冲突熔断单（只增不减）
```

---

## 三、宏观流水线与双熔断回退拓扑

```mermaid
flowchart TD
    INV["00_Invariants.md (全局宪法 / Append-Only)"]
    RAW["01_Raw_Algorithm.md (只读输入 / RAW-*)"]
    BASE["02_Baseline_Algorithm.md (LHP / ALG-*)"]
    SDD["03_SDD.md (LHP / SDD-*)"]
    TST["04_Test_Design.md (LHP / TST-*)"]
    DEV["Stage 4: 代码实现与验收 (消费 00 + 03 + 04)"]
    CONF["99_Conflicts/CONF-NNN.md (Spec_Conflict_Report)"]
    DONE["验收通过: 代码 + 测试证据 + 零未决冲突"]

    RAW -->|"Stage 1 四步循环"| BASE
    BASE -->|"stage_status = FROZEN"| SDD
    SDD -->|"stage_status = FROZEN"| TST
    SDD -->|"Normative 100%实现 + Informative 排雷禁令"| DEV
    TST -->|"用例断言 + 非功能门禁"| DEV

    INV -.->|"强制首读 + 检视回归"| BASE
    INV -.->|"强制首读 + 检视回归"| SDD
    INV -.->|"强制首读 + 检视回归"| TST
    INV -.->|"强制首读 + 零豁免门禁"| DEV

    DEV -->|"熔断1: SDD 与测试设计冲突"| CONF
    DEV -->|"熔断2: 文档与存量代码或全局不变量冲突"| CONF
    DEV -->|"全量门禁 PASS"| DONE

    CONF -.->|"打回算法阶段"| BASE
    CONF -.->|"打回设计阶段"| SDD
    CONF -.->|"打回测试阶段"| TST
    CONF -.->|"确认后追加新硬约束 (Append-Only)"| INV
```

---

## 四、单阶段内部四步循环状态机（单文件自包含）

每次 `STRICT_MERGE` 完成后**禁止**直接置为 `FROZEN`，必须强制回流至 `LOSSLESS_AUDIT` 完成零缺陷回归后方可封版。

```mermaid
stateDiagram-v2
    [*] --> DRAFT: 基于上游 FROZEN 文档与 00_Invariants 生成初稿
    DRAFT --> CLARIFY: 启动澄清 Session

    CLARIFY --> BLOCKED_HUMAN: 存在无法从上游或代码库证伪的歧义 (OPEN_NEEDS_HUMAN)
    BLOCKED_HUMAN --> CLARIFY: 人工拍板并将对应 DEC 置为 LOCKED
    CLARIFY --> ADVERSARIAL_REVIEW: 所有歧义已写入 Decision Log 且无 OPEN 项

    ADVERSARIAL_REVIEW --> BLOCKED_CONFLICT: 发现上游文档违背 00_Invariants 或存量代码事实
    ADVERSARIAL_REVIEW --> LOSSLESS_AUDIT: 已固化 REJ / GOT 并将缺陷写入 Change Queue

    LOSSLESS_AUDIT --> BLOCKED_CONFLICT: 审计发现上游规格本身矛盾
    LOSSLESS_AUDIT --> STRICT_MERGE: 存在未关闭的 P0 或 P1 缺陷 / 追溯率不足 100% / 不变量回归 FAIL
    LOSSLESS_AUDIT --> FROZEN: open_p0 == 0 且 open_dec == 0 且 追溯率 100% 且 不变量全 PASS

    STRICT_MERGE --> LOSSLESS_AUDIT: 合入完成 (强制回归检视, 严禁跳过直接 FROZEN)

    BLOCKED_CONFLICT --> [*]: 输出 CONF-NNN.md 并打回上游责任阶段
    FROZEN --> [*]: 封版放行至下一阶段
```

---

## 五、跨 Session 写权限隔离矩阵

| Session 类型 | Prompt 模板 | `00_Invariants.md` | `Part I (Normative)` | `Part II: Decision Log` | `Part II: Rejected / Gotchas` | `Part III: Audit & Change Queue` | `99_Conflicts/` |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **澄清 (Clarify)** | [01_clarify.md](./prompts/01_clarify.md) | 只读 | **只读（MUST NOT 改动）** | **Append-Only** | Append-Only (`GOT` 仅证据) | 只读 | 冲突时新建 |
| **审阅 (Review)** | [02_adversarial_review.md](./prompts/02_adversarial_review.md) | 只读 | **只读（MUST NOT 改动）** | 只读 | **Append-Only (`REJ`/`GOT`)** | **Append-Only (`CHG`)** | 冲突时新建 |
| **检视 (Audit)** | [03_lossless_audit.md](./prompts/03_lossless_audit.md) | 只读 | **只读（MUST NOT 改动）** | 只读 | Append-Only (`GOT` 仅核验反例) | **Append-Only (`CHG`) + 写 Receipt** | 冲突时新建 |
| **修改 (Merge)** | [04_strict_merge.md](./prompts/04_strict_merge.md) | 只读 | **可写（每处改动须引用 ID）** | **只读/仅回填 `normative_binding`** | **只读（MUST NOT 删改）** | **仅更新状态为 `MERGED`** | 冲突时新建 |
| **开发 (Implement)** | [05_implement_and_verify.md](./prompts/05_implement_and_verify.md) | 只读 | 只读 | 只读 | 只读（强制遵守 `downstream_ban`） | 只读 | **双熔断时新建** |

> **历史覆盖唯一合法方式**：若确需推翻既有 `DEC-*` 或重新开启既有 `REJ-*`，`MUST NOT` 删除或覆盖原条目；只能追加新条目并显式声明 `supersedes: DEC-xxx` / `reopens: REJ-xxx`，同时将原条目状态置为 `SUPERSEDED` / `REOPENED_BY_DEC`。

---

## 六、文档模板清单

| 模板文件 | 用途 | ID 命名空间 | 核心职责 |
| :--- | :--- | :--- | :--- |
| [00_Invariants.template.md](./templates/00_Invariants.template.md) | 全局不可违背宪法 | `INV-{ALG\|ARCH\|PERF\|DATA}-*` | 只增不减硬约束、可证伪测试、零豁免回归基线 |
| [02_Baseline_Algorithm.template.md](./templates/02_Baseline_Algorithm.template.md) | 基线算法 LHP 骨架 | `ALG-*` | 值域契约、确定性公式与数值稳定性、复杂度基线 + 决策附录 |
| [03_SDD.template.md](./templates/03_SDD.template.md) | 软件设计 LHP 骨架 | `SDD-*` | 模块代码落点、接口/错误码、状态机与并发、存量集成契约 + 决策附录 |
| [04_Test_Design.template.md](./templates/04_Test_Design.template.md) | 测试设计 LHP 骨架 | `TST-*` | `INV/SDD/REJ/GOT` 三重覆盖矩阵、精确输入断言与 Mock 边界、验收命令门禁 |
| [99_Conflict_Report.template.md](./templates/99_Conflict_Report.template.md) | 熔断冲突单骨架 | `CONF-*` | 承载双熔断与上游矛盾现场，路由回责任阶段返工 |

---

## 七、熔断回退与重跑操作速查表

当任意阶段产出 `99_Conflicts/CONF-NNN.md` 时，按以下最小闭环恢复：

1. **定位责任阶段**：读取 `CONF-NNN.md` 的 `routed_to_owner_stage`（如 `STAGE-02-SDD`）。
2. **重开责任文档**：将该文档的 `stage_status` 从 `FROZEN` 重置为 `DRAFT`（或 `CLARIFY`），将 `CONF-NNN.md` 作为补充输入喂给 [01_clarify.md](./prompts/01_clarify.md)，将冲突裁决写入 `2.1 Decision Log`，将暴露的源码事实写入 `2.3 Codebase Evidence & Gotchas`；若催生全局级新红线，经人工审批后追加至 `00_Invariants.md`。
3. **跑完标准闭环**：对责任文档依次执行 `02_adversarial_review` -> `03_lossless_audit` -> `04_strict_merge` -> `03_lossless_audit (FROZEN)`，并将 `CONF-NNN.md` 标为 `status: RESOLVED`。
4. **级联同步下游**：对责任阶段之后的下游文档（如打回 `03_SDD` 后需同步 `04_Test_Design`），以新版上游直接启动一次 [03_lossless_audit.md](./prompts/03_lossless_audit.md) —— 审计会自动通过 `Audit 1 / Audit 2` 抓出所有漂移条款并生成 `CHG-*` 驱动 `04_strict_merge` 精确同步，重新封版后再次执行 [05_implement_and_verify.md](./prompts/05_implement_and_verify.md)。
