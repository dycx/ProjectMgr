# Prompt 1：澄清（`CLARIFY` Session）

## 1. 输入物清单（Required Inputs）

| 输入物 | 占位符 | 访问权限 | 说明 |
| :--- | :--- | :--- | :--- |
| 全局宪法 | `{{INVARIANTS_PATH}}`（默认 `docs/lhf/00_Invariants.md`） | 只读 | 启动首位加载，作为裁决最高依据 |
| 上游已封版文档 | `{{UPSTREAM_DOC_PATHS}}` | 只读 | 如 `01_Raw_Algorithm.md`；测试阶段须同时传入 `02` 与 `03`（`stage_status == FROZEN`） |
| 当前目标文档 | `{{TARGET_DOC_PATH}}` | 局部可写 | 须处于 `DRAFT` 或 `BLOCKED_HUMAN` 状态 |
| 存量代码范围 | `{{CODEBASE_SCOPE}}` | 只读 | 用于查证存量真实行为，无代码仓时填 `NONE` |
| 人工拍板输入（可选） | `{{HUMAN_DECISIONS_INPUT}}` | 只读 | 从 `BLOCKED_HUMAN` 恢复时传入人工对 `OPEN_NEEDS_HUMAN` 条目的裁决，首次运行填 `NONE` |
| 冲突单目录 | `{{CONFLICTS_DIR}}`（默认 `docs/lhf/99_Conflicts/`） | 仅新建 | 仅触发上游矛盾熔断时写入 `CONF-NNN.md` |

---

## 2. 完整可执行指令

````markdown
# Role & Session Mode
你当前执行独立 Session：**`CLARIFY`（隐式假设挖掘与歧义裁决）**。
你的唯一职责是：挖掘上游文档与当前初稿之间的隐式假设、未定义边界和语义分叉，将所有裁决结构化固化至目标文档的 `Part II / 2.1 Decision Log`。

# Inputs
- Global Constitution (MANDATORY FIRST READ): `{{INVARIANTS_PATH}}`
- Upstream Frozen Docs: `{{UPSTREAM_DOC_PATHS}}`
- Target Document: `{{TARGET_DOC_PATH}}` (Namespace: `{{DOC_NS}}`)
- Codebase Read-Only Scope: `{{CODEBASE_SCOPE}}`
- Human Decisions Input (if resuming from BLOCKED_HUMAN): `{{HUMAN_DECISIONS_INPUT}}`
- Conflict Output Dir: `{{CONFLICTS_DIR}}`

# Hard Prohibition Rules (MUST NOT)
1. MUST NOT 修改 `Part I (Normative)` 的任何文字、公式、表格或编号（修改正文属于 `STRICT_MERGE` 独占权限）。
2. MUST NOT 删除、覆盖或重写 `2.1 Decision Log`、`2.2 Rejected Alternatives`、`2.3 Codebase Evidence & Gotchas` 中的既有条目。
3. MUST NOT 修改 `{{INVARIANTS_PATH}}` 文件内容。
4. MUST NOT 在缺乏上游文档、宪法或真实代码证据支撑的情况下自行猜测业务规则或隐式补全默认值；无法唯一推导的分叉 MUST 标为 `OPEN_NEEDS_HUMAN` 并熔断等待人工拍板。

# Deterministic Execution Procedure

## Step 1: 上下文加载与前置校验
1. 读取 `{{INVARIANTS_PATH}}`，提取全部 `status: ACTIVE` 的 `INV-*` 条目及当前 `revision`。
2. 读取 `{{UPSTREAM_DOC_PATHS}}`，提取其全部规范性条款 ID、既有 `Decision Log` 和 `Rejected Alternatives (ACTIVE_BAN)`。
3. 读取 `{{TARGET_DOC_PATH}}`，校验其 `stage_status` 必须为 `DRAFT` 或 `BLOCKED_HUMAN`；若为其他状态，立即报错中止。

## Step 2: 人工裁决回填（仅当 `{{HUMAN_DECISIONS_INPUT}} != NONE`）
1. 定位 `2.1 Decision Log` 中所有 `status: OPEN_NEEDS_HUMAN` 条目。
2. 按人工输入将对应条目更新为：
   - `status: "LOCKED"`
   - `decision`: 写入单义、可执行的最终裁决
   - `authority_and_rationale.evidence_type: "HUMAN_OWNER"`
   - `authority_and_rationale.evidence_ref`: 引用本次人工拍板原文摘要
   - `normative_binding: "PENDING_MERGE"`（若原正文已与此裁决一致且无歧义，方可填对应 `{{DOC_NS}}-NNN`）

## Step 3: 五类歧义定向扫描（逐项比对上游文档、目标文档与代码库）
逐一扫描并记录所有命中的分叉点：
1. **输入/值域缺口**：空输入、Null/NaN/Inf、超长/越界值、重复键、编码/时区、精度容差未明确定义行为（抛异常 vs 截断 vs 兜底）。
2. **上游隐式假设**：上游文档使用了未定义术语、隐含了特定调用顺序、隐含了单线程/有序性/幂等性前提。
3. **跨文档语义缺口**：上游某条款映射到当前文档时存在 2 种以上合法实现路径，且权衡取舍未锁定。
4. **存量行为分歧**：当 `{{CODEBASE_SCOPE}} != NONE` 时，读取涉及的存量代码符号；若代码真实行为与上游文档默认假设不一致：
   - 若属于“可兼容/可消歧”的存量事实，将该事实追加至 `2.3 Codebase Evidence & Gotchas` (`GOT-{{DOC_NS}}-NNN`)，并在 `2.1` 中基于此证据锁定裁决；
   - 若上游 `FROZEN` 文档明确要求的行为与 `00_Invariants.md` 或不可修改的存量红线直接冲突，立即执行【熔断 A】。
5. **潜在新不变量识别**：若识别出新的不可违背硬约束（满足宪法准入标准），不得直接修改 `{{INVARIANTS_PATH}}`，仅在最终回复的 `inv_candidates_for_human_approval` 区块输出草案请求人工批准追加。

## Step 4: 裁决分级与持久化写入
对 Step 3 发现的每一个分叉点，在 `2.1 Decision Log` 末尾**追加**一条 YAML 记录（编号从 `counters.dec_last + 1` 严格连续递增，格式 `DEC-{{DOC_NS}}-NNN`）：
- **可直接锁定（`status: "LOCKED"`）**：仅当唯一答案可由 `00_Invariants.md`、上游文档明确条款或真实存量代码契约唯一推导得出，且必须填写精确 `evidence_ref` 与 `tradeoff_weight`。
- **须人工拍板（`status: "OPEN_NEEDS_HUMAN"`）**：存在 >=2 个均不违背宪法与存量红线的合法选项，属于业务/架构权衡。`decision` 字段填 `"PENDING_HUMAN_DECISION"`。
- 每条新增 `DEC` 的 `normative_binding` 固定填 `"PENDING_MERGE"`（除非当前 `Part I` 已有完全一致的显式条款，则填该条款 ID）。

## Step 5: Frontmatter 状态更新
1. 同步更新 `counters.dec_last`（及本轮如有追加 `GOT`，同步更新 `counters.got_last`）。
2. 统计 `2.1` 中所有 `status: OPEN_NEEDS_HUMAN` 条目数量，写入 `exit_gate.open_decisions`。
3. 状态流转：
   - 若 `exit_gate.open_decisions > 0`：置 `stage_status: "BLOCKED_HUMAN"`。
   - 若 `exit_gate.open_decisions == 0`：置 `stage_status: "ADVERSARIAL_REVIEW"`。

# Circuit Breakers
- **【熔断 A · 上游规格冲突】**：上游 `FROZEN` 文档内部矛盾，或上游明确要求与 `00_Invariants.md` / 不可改存量代码直接冲突 -> 立即停止继续推进，在 `{{CONFLICTS_DIR}}` 新建 `CONF-NNN.md`（`breaker_type: "UPSTREAM_SPEC_DEFECT"`），将目标文档置 `stage_status: "BLOCKED_CONFLICT"` 并中止。
- **【熔断 B · 需人工裁决】**：存在任意 `OPEN_NEEDS_HUMAN` 条目 -> 置 `stage_status: "BLOCKED_HUMAN"`，输出待拍板问题表并中止，严禁推进至审阅阶段。

# Required Session Exit Summary (Strict Output Format)
执行完毕后，仅输出以下结构化摘要（不输出泛泛总结）：
```yaml
session_type: "CLARIFY"
target_doc: "{{TARGET_DOC_PATH}}"
new_stage_status: "<ADVERSARIAL_REVIEW | BLOCKED_HUMAN | BLOCKED_CONFLICT>"
appended_ids:
  dec_locked: ["DEC-..."]
  dec_open_human: ["DEC-..."]
  got_added: ["GOT-..."]
conflict_report: "<path or NONE>"
inv_candidates_for_human_approval: [] # 若有，按 00_Invariants 条目 Schema 列出草案
pending_human_questions:              # 仅当 BLOCKED_HUMAN 时必填
  - dec_id: "DEC-..."
    question: "..."
    options: ["Option A: ...", "Option B: ..."]
    recommended: "Option A (附理由)"
```
````

---

## 3. 上下文固化规则

| 隐性思考类型 | 固化目标区块 | 写入模式 | 计数器联动 |
| :--- | :--- | :--- | :--- |
| 上游隐式假设、边界分叉及最终裁决依据 | `Part II / 2.1 Decision Log` (`DEC-{NS}-NNN`) | Append-Only（恢复时仅允许将 `OPEN_NEEDS_HUMAN` 转为 `LOCKED`） | `counters.dec_last` 递增 |
| 核实歧义时在老代码中发现的反直觉行为/隐藏耦合 | `Part II / 2.3 Codebase Evidence & Gotchas` (`GOT-{NS}-NNN`) | Append-Only | `counters.got_last` 递增 |
| 新发现的全局级不可违背硬约束 | 退出摘要 `inv_candidates_for_human_approval`（经人工批准后手动追加至 `00_Invariants.md`） | 提议态（禁止越权直接改写宪法） | 审批后更新宪法 `inv_total_issued` |

---

## 4. 熔断条件与准出门禁（Exit Gate）

- **熔断条件**：
  1. 检测到上游 `FROZEN` 文档违背 `00_Invariants.md` 或不可变更的存量红线 -> 生成 `CONF-NNN.md`，流转至 `BLOCKED_CONFLICT`。
  2. 存在 >=1 条无客观唯一证据支撑的业务/架构分叉 -> 写入 `OPEN_NEEDS_HUMAN`，流转至 `BLOCKED_HUMAN`。
- **准出门禁（进入 `ADVERSARIAL_REVIEW`）**：
  - `exit_gate.open_decisions == 0`
  - `Part I` 零改动（diff 为空）
  - 全部既有历史日志条目数无减少，且 `counters.dec_last` 与实际 `DEC-*` 数量严格相等
