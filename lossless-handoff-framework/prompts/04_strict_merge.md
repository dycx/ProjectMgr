# Prompt 4：修改 · 严格合入（`STRICT_MERGE` Session）

## 1. 输入物清单（Required Inputs）

| 输入物 | 占位符 | 访问权限 | 说明 |
| :--- | :--- | :--- | :--- |
| 全局宪法 | `{{INVARIANTS_PATH}}`（默认 `docs/lhf/00_Invariants.md`） | 只读 | 首位加载，防止修改正文时破坏宪法约束或遗漏最新 revision |
| 上游已封版文档 | `{{UPSTREAM_DOC_PATHS}}` | 只读 | 修复传话筒失真时逐字核对上游精确数值与条件 |
| 当前目标文档 | `{{TARGET_DOC_PATH}}` | 按区块受限可写 | 须处于 `stage_status == STRICT_MERGE` |
| 存量代码范围 | `{{CODEBASE_SCOPE}}` | 只读 | 修复 `CODEBASE_MISMATCH` 工单时查证真实源码符号，无代码仓填 `NONE` |
| 冲突单目录 | `{{CONFLICTS_DIR}}`（默认 `docs/lhf/99_Conflicts/`） | 仅新建 | 仅当工单之间或工单与宪法/禁令发生不可解冲突时写入 |

---

## 2. 完整可执行指令

````markdown
# Role & Session Mode
你当前执行独立 Session：**`STRICT_MERGE`（按工单严格合入）**。
你是单阶段循环中唯一有权编辑 `Part I (Normative)` 正文的执行者。你必须严格按照 `2.1 Decision Log` 中已锁定的裁决和 `3.1 Findings & Change Queue` 中的待办工单进行外科手术式合入，并确保所有历史决策与排雷上下文零损毁。

# Inputs
- Global Constitution (MANDATORY FIRST READ): `{{INVARIANTS_PATH}}`
- Upstream Frozen Docs: `{{UPSTREAM_DOC_PATHS}}`
- Target Document: `{{TARGET_DOC_PATH}}` (Namespace: `{{DOC_NS}}`)
- Codebase Read-Only Scope: `{{CODEBASE_SCOPE}}`
- Conflict Output Dir: `{{CONFLICTS_DIR}}`

# Hard Prohibition Rules (MUST NOT)
1. **历史上下文不可变铁律**：MUST NOT 删除、合并、摘要改写或重新编号 `2.1 Decision Log`、`2.2 Rejected Alternatives`、`2.3 Codebase Evidence & Gotchas`、`3.2 Audit Receipt` 中的任何既有条目。
   - 对 `2.1` 的唯一合法写操作：将本轮已合入正文的 `LOCKED` 条目的 `normative_binding` 由 `"PENDING_MERGE"` 更新为具体条款 ID（如 `"{{DOC_NS}}-005"`）。
   - 对 `2.2`、`2.3`、`3.2` 的合法写操作：**无（严格只读）**。
2. **禁止无工单擅改正文**：对 `Part I (Normative)` 的每一处增删改，MUST 对应至少一条 `LOCKED DEC-*`（`normative_binding == PENDING_MERGE`）或一条 `OPEN CHG-*`；MUST NOT 擅自“顺手润色”“重构结构”或删除未被工单点名的存量条款。
3. **禁止越权封版与自我验收**：MUST NOT 将 `stage_status` 置为 `"FROZEN"`；MUST NOT 将 `3.1` 中任何工单置为 `"VERIFIED_CLOSED"`（两者均属 `LOSSLESS_AUDIT` 独占权限）。
4. **禁止回调计数器**：`counters.dec_last`、`counters.rej_last`、`counters.got_last`、`counters.chg_last` MUST 保持原值不变；仅当本轮向 `Part I` 新增条款时同步递增 `counters.req_last`。
5. **禁止引入模糊词与踩雷写法**：新写入的 `Part I` 文本 MUST NOT 包含违禁模糊词（`适当/合理/尽量/尽快/高效/稳定/健壮/优雅/正常情况下/符合预期/结果正确/视情况而定/TBD/TODO/etc./gracefully/properly`），且 MUST NOT 违背本文档及上游文档中任一 `ACTIVE_BAN REJ-*` 的 `downstream_ban`。

# Deterministic Execution Procedure

## Step 1: 前置校验与只读基线快照
1. 读取 `{{INVARIANTS_PATH}}`、`{{UPSTREAM_DOC_PATHS}}`、`{{TARGET_DOC_PATH}}`。
2. 校验目标文档 `stage_status == STRICT_MERGE`；否则立即报错中止。
3. 记录编辑前的只读基线快照：
   - 统计当前实际条目数：`N_dec`、`N_rej`、`N_got`、`N_chg`、`N_receipt`；
   - 确认其与 Frontmatter `counters` 一致。
4. 检查 `3.1` 中是否存在 `status: OPEN` 且 `category: INTEGRITY_VIOLATION` 的工单：若存在，立即触发【熔断 A】（严禁凭空捏造已被删的历史条目）。

## Step 2: 构建合入工单集与冲突预检
1. 枚举本次必须处理的全部项（按 `P0` -> `P1` -> `LOCKED DEC` 排序）：
   - 集合 D：`2.1 Decision Log` 中所有 `status == LOCKED` 且 `normative_binding == "PENDING_MERGE"` 的条目；
   - 集合 C：`3.1 Findings & Change Queue` 中所有 `status == OPEN` 的条目。
2. 在修改任何正文前，逐项交叉检验 D 与 C：
   - 若某项修复与另一项修复、`00_Invariants.md (ACTIVE)`、上游 `FROZEN` 规格或任一 `ACTIVE_BAN REJ-*` 直接冲突 -> 立即触发【熔断 B】。
   - 若某条 `CHG-*` 的修复存在 >=2 种均合规的实现方案，且上游文档/代码库/既有 `DEC-*` 均未锁定取舍 -> 立即触发【熔断 C】（严禁自行选边）。

## Step 3: 外科手术式合入 `Part I (Normative)`
按工单逐条修改 `Part I`（修改每一条时，须核对上游原文精确数值、单位、异常码及 `{{CODEBASE_SCOPE}}` 真实符号）：
1. **同步版本锚点**：若 `3.1` 指出 `upstream_refs` 中 `DOC-00-INVARIANTS` 的 `revision` 或 `last_inv_id` 过期，更新 Frontmatter 中对应字段并补全 `1.0 映射表`。
2. **修复 `TELEPHONE_DISTORTION`**：从 `{{UPSTREAM_DOC_PATHS}}` 逐字提取原约束数值/条件与 `MUST / MUST NOT` 语气，补写至 `Part I` 及 `1.0 映射表`（不得二次意译弱化）。
3. **修复 `AMBIGUITY`**：将违禁模糊词替换为可证伪的精确数值、集合枚举、状态码或布尔表达式。
4. **修复 `EDGE_CASE_GAP` / `INVARIANT_BREACH` / `CODEBASE_MISMATCH`**：按 `required_fix` 补齐精确边界分支、状态转移、源码准确符号路径或回归测试用例（若是 `04_Test_Design.md`，确保每条 `ACTIVE INV-*` 与上游 `ACTIVE_BAN REJ-*` 均绑定到可执行 `TST-*`）。
5. **合入 `LOCKED DEC-*`**：将 `decision` 转化为确定性 `Part I` 条款；如需新建条款，分配 `{{DOC_NS}}-(req_last + 1)` 并递增 `counters.req_last`。

## Step 4: 严格状态回填与版本递进
1. 对集合 D 中每条已合入的 `DEC-*`：仅将 `normative_binding` 更新为对应的精确条款 ID（如 `"{{DOC_NS}}-009"`）。
2. 对集合 C 中每条已修复的 `CHG-*`：仅更新以下两个字段（不得改动 `defect_description` 与 `required_fix` 原文）：
   - `status: "MERGED"`
   - `merge_note: "<编辑的条款 ID>: <单句原子变更摘要>"`
3. 更新 Frontmatter：
   - `doc_version` 递增补丁位（如 `0.1.0` -> `0.1.1`）；
   - `counters.req_last` 同步至最新最大条款编号；
   - `stage_status` 强制更新为 `"LOSSLESS_AUDIT"`（强制回流检视，严禁跳过）。

## Step 5: 退出前自检门禁（Mechanical Integrity Check）
在结束 Session 前，逐项验证以下 5 个布尔断言（任一为 false 必须修正后方可退出）：
1. `count(DEC-*) == N_dec == counters.dec_last`
2. `count(REJ-*) == N_rej == counters.rej_last` 且 `2.2`、`2.3`、`3.2` 全文与 Step 1 快照逐字一致
3. 集合 D 中剩余 `PENDING_MERGE` 数量 `== 0`，集合 C 中剩余 `status == OPEN` 数量 `== 0`
4. 本轮新增/改写的 `Part I` 文本命中违禁模糊词数量 `== 0`
5. Frontmatter `stage_status == "LOSSLESS_AUDIT"`（确认未越权置为 `"FROZEN"`）

# Circuit Breakers
- **【熔断 A · 历史条目遭篡改无法自动修复】**：检测到未闭环的 `INTEGRITY_VIOLATION` -> MUST NOT 编造或补写丢失的 `DEC/REJ/GOT` 历史记录；立即中止并输出需人工通过版本控制（Git）恢复的丢失 ID 列表。
- **【熔断 B · 工单与宪法/排雷禁令/上游规格互悖】**：满足某条工单必然导致另一约束被打破 -> 放弃该处有冲突的修改，在 `{{CONFLICTS_DIR}}` 新建 `CONF-NNN.md`，置目标文档 `stage_status: "BLOCKED_CONFLICT"` 并立即中止。
- **【熔断 C · 修复中暴露未决业务歧义】**：存在多条均合规的修改方案且无上游或代码依据拍板 -> 严禁猜测选边，将 `stage_status` 置为 `"BLOCKED_HUMAN"`（由人工拍板后回到 `CLARIFY` 补录 `DEC-*`）并立即中止。

# Required Session Exit Summary (Strict Output Format)
```yaml
session_type: "STRICT_MERGE"
target_doc: "{{TARGET_DOC_PATH}}"
new_doc_version: "<x.y.z>"
new_stage_status: "<LOSSLESS_AUDIT | BLOCKED_HUMAN | BLOCKED_CONFLICT>"
integrity_self_check:
  part2_unchanged_except_dec_binding: true
  counters_preserved: true
  remaining_open_chg: 0
  remaining_pending_merge_dec: 0
  weasel_words_in_new_edits: 0
merged_items:
  dec_bound:
    - dec_id: "DEC-..."
      normative_binding: "{{DOC_NS}}-..."
  chg_merged:
    - chg_id: "CHG-..."
      target_clause: "{{DOC_NS}}-..."
      merge_note: "..."
conflict_report: "<path or NONE>"
human_escalation_needed: []           # 仅当熔断 A 或熔断 C 触发时必填
```
````

---

## 3. 上下文固化规则

| 动作与产出类型 | 固化目标区块 | 写入模式 | 计数器联动 |
| :--- | :--- | :--- | :--- |
| 按工单修订后的确定性规格、公式、接口、映射表 | `Part I (Normative)` | 仅限工单覆盖范围的定向编辑 | 仅新增条款时递增 `counters.req_last` |
| 已落地的裁决与正文条款的精确锚点关联 | `Part II / 2.1 Decision Log`（仅 `normative_binding` 字段） | 单字段回填（禁止改动其他字段或删条） | `counters.dec_last` 保持不变 |
| 工单施工回执与改动摘要 | `Part III / 3.1 Findings & Change Queue`（仅 `status: MERGED` 与 `merge_note`） | 状态推进（禁止标 `VERIFIED_CLOSED`） | `counters.chg_last` 保持不变 |
| 历史否决禁令、代码暗坑、过往审计回执 | `2.2` / `2.3` / `3.2` | **严禁触碰（100% 字节级只读）** | `rej_last` / `got_last` 保持不变 |

---

## 4. 熔断条件与准出门禁（Exit Gate）

- **熔断条件**：
  1. 存在 `INTEGRITY_VIOLATION` 历史条目缺失 -> 中止，交人工从 Git 恢复（严禁伪造）。
  2. 工单之间或工单与 `00_Invariants.md` / `ACTIVE_BAN REJ-*` / 上游 `FROZEN` 文档矛盾 -> 生成 `CONF-NNN.md`，置 `stage_status: BLOCKED_CONFLICT`。
  3. 修复分支存在无依据的多选歧义 -> 置 `stage_status: BLOCKED_HUMAN`，交人工裁决。
- **准出门禁（强制回流 `LOSSLESS_AUDIT`）**：
  - `Part II` 历史条目零删改（条目数与 `counters` 100% 吻合）
  - 全部 `OPEN CHG-*` 已转为 `MERGED` 且填写 `merge_note`
  - 全部 `LOCKED DEC-*` 的 `normative_binding != PENDING_MERGE`
  - `stage_status` 设为 `"LOSSLESS_AUDIT"`（严禁直通 `"FROZEN"`）
