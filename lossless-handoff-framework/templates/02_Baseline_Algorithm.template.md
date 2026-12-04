---
doc_id: "DOC-02-BASELINE"
doc_version: "0.1.0"
id_namespace: "ALG"
stage_status: "DRAFT"                # DRAFT | CLARIFY | ADVERSARIAL_REVIEW | LOSSLESS_AUDIT | STRICT_MERGE | BLOCKED_HUMAN | BLOCKED_CONFLICT | FROZEN
upstream_refs:
  - doc_id: "DOC-00-INVARIANTS"
    revision: "rev-01"
    last_inv_id: "INV-PERF-001"
  - doc_id: "DOC-01-RAW-ALGO"
    version: "1.0.0"
counters:                            # 只增不减！检视阶段将核对实际条目数 == counter
  req_last: 0                        # Normative 条款最大编号 (ALG-NNN)
  dec_last: 0                        # Decision Log 条目计数 (DEC-ALG-NNN)
  rej_last: 0                        # Rejected Alternatives 条目计数 (REJ-ALG-NNN)
  got_last: 0                        # Codebase Gotchas 条目计数 (GOT-ALG-NNN)
  chg_last: 0                        # Audit & Change Queue 条目计数 (CHG-ALG-NNN)
exit_gate:                           # 仅当以下条件全满足，检视 Session 方可置为 FROZEN
  open_decisions: 0                  # MUST == 0
  open_p0_findings: 0                # MUST == 0
  open_p1_findings: 0                # MUST == 0
  upstream_traceability_pct: 0       # MUST == 100
  invariant_regression: "PENDING"    # PENDING | PASS | FAIL (封版 MUST == PASS)
  last_audit_cycle: 0
---

# 02_Baseline_Algorithm — 基线算法文档（Lossless Handoff Package）

---

# Part I: Normative Specification（规范性正文）

> **编辑规则**：本部分仅允许包含单义、可验证的确定性数学与算法规格（使用 `MUST / MUST NOT / SHALL`）。仅允许由初稿生成和 `STRICT_MERGE` 阶段修改；每处改动须绑定 `DEC-ALG-*` 或 `CHG-ALG-*`。

## 1.0 上游约束映射与不变量绑定表（防传话筒失真强制表）

> **硬规则**：`00_Invariants.md` 中每一条 `ACTIVE` 不变量，以及 `01_Raw_Algorithm.md` 中每一条有效需求/公式条款 `RAW-*`，MUST 在下表中存在显式映射；标为 `N/A` 时必须提供可证伪的不适用理由。

| 上游 / 宪法 ID | 约束摘要（禁止弱化数值/条件） | 本阶段承接 ID (`ALG-*`) | 承接状态 | 核验/不适用说明 |
| :--- | :--- | :--- | :--- | :--- |
| `INV-ALG-001` | `<原文核心数值与条件>` | `ALG-001` | `BOUND` | `<定位到 1.1/1.2 节具体公式或断言>` |
| `RAW-001` | `<原文核心需求>` | `ALG-002` | `BOUND` | `<映射说明>` |

## 1.1 输入输出与值域契约（I/O Contract & Domain Bounds）

- **`ALG-001` [输入域契约]**：
  - 数据类型与维度：`<精确类型，如 float64[N, D]，N ∈ [1, 1024]>`
  - 退化/非法输入处理：空输入 MUST `<明确错误码或确定性输出>`；含 `NaN` / `Inf` MUST `<明确处理>`；越界输入 MUST `<明确处理>`。
- **`ALG-002` [输出域与精度容差契约]**：
  - 输出结构与值域：`<精确类型、形状与数学不变量>`
  - 数值误差上界：与高精度参考实现相比，绝对误差 `<= <eps_abs>` 且相对误差 `<= <eps_rel>`。

## 1.2 确定性算法规格（Deterministic Algorithm Spec）

- **`ALG-003` [核心数学公式与离散步骤]**：
  - 精确公式 / 伪代码（禁止用“常规归一化”“适当平滑”等自然语言替代）：
    ```text
    1. ...
    2. ...
    ```
- **`ALG-004` [数值稳定性与终止边界]**：
  - 防溢出/下溢/除零策略：`<如 log-sum-exp、epsilon == 1e-12 下界钳位>`。
  - 迭代终止条件：最大迭代次数 `max_iter == <精确整数>`，收敛阈值 `tol == <精确数值>`；达上限未收敛时 MUST `<精确错误码或确定性返回规则>`。
- **`ALG-005` [确定性与可复现性约束]**：
  - 随机源/并列排序打平规则（Tie-Breaking）：相同输入与固定种子下 MUST 保证逐位/容差内可复现，并列元素按 `<确定性次级键>` 排序。

## 1.3 复杂度与资源基线（Complexity & Worst-Case Bounds）

- **`ALG-006` [时间与空间上界]**：
  - 时间复杂度：`O(<精确表达式>)`；最坏输入构造：`<最坏输入特征>`。
  - 空间复杂度：`O(<精确表达式>)`；单次调用工作内存峰值 MUST NOT 超过 `<精确数值，与 INV-PERF-* 对齐>`。

---

# Part II: Informative Decision Context（决策上下文附录 · Append-Only）

> **防删改铁律**：本部分所有条目**只增不减（Append-Only）**。`STRICT_MERGE` **MUST NOT** 删除、合并或改写既有条目内容，仅允许在 `2.1` 中回填 `normative_binding`。下游（`03_SDD` / `04_Test_Design` / 开发）**MUST** 遵守所有 `ACTIVE_BAN` 禁令。

## 2.1 Decision Log（裁决账本）
<!-- 写入主责：CLARIFY Session -->
```yaml
# 示例结构（正式使用时删除本注释行，按 DEC-ALG-001 起连续递增）：
# - id: "DEC-ALG-001"
#   status: "LOCKED"                        # OPEN_NEEDS_HUMAN | LOCKED | SUPERSEDED
#   raised_by_step: "CLARIFY"
#   ambiguity_source: "01_Raw_Algorithm.md#L25"
#   question: "..."
#   options_considered: ["Option A: ...", "Option B: ..."]
#   decision: "..."
#   authority_and_rationale:
#     evidence_type: "UPSTREAM_DOC"         # UPSTREAM_DOC | CODEBASE_EVIDENCE | INVARIANT | HUMAN_OWNER
#     evidence_ref: "..."
#     tradeoff_weight: "..."
#   normative_binding: "PENDING_MERGE"      # STRICT_MERGE 合入后回填 ALG-NNN
#   supersedes: null
```

## 2.2 Rejected Alternatives（否决方案与排雷区）
<!-- 写入主责：ADVERSARIAL_REVIEW Session -->
```yaml
# 示例结构（按 REJ-ALG-001 起连续递增）：
# - id: "REJ-ALG-001"
#   status: "ACTIVE_BAN"                    # ACTIVE_BAN | REOPENED_BY_DEC
#   raised_by_step: "ADVERSARIAL_REVIEW"
#   rejected_approach: "..."
#   why_tempting: "..."
#   failure_mode_or_counterexample:
#     violated_refs: ["INV-ALG-001"]
#     counterexample: "..."
#   downstream_ban: "MUST NOT ..."
#   verified_by_test: "PENDING_TST"
```

## 2.3 Codebase Evidence & Gotchas（存量代码证据与暗坑）
<!-- 写入主责：ADVERSARIAL_REVIEW / LOSSLESS_AUDIT / CLARIFY Session -->
```yaml
# 示例结构（按 GOT-ALG-001 起连续递增）：
# - id: "GOT-ALG-001"
#   repo_ref: "path/to/file.py::Symbol (L10-L45)"
#   git_commit: "<short_sha>"
#   observed_behavior: "..."
#   counterintuitive_gotcha: "..."
#   impact_on_design: "..."
```

---

# Part III: Stage Control & Audit Ledger（单阶段内部循环交接账本）

## 3.1 Findings & Change Queue（缺陷与变更工单）
<!-- 写入主责：ADVERSARIAL_REVIEW / LOSSLESS_AUDIT | 状态推进：STRICT_MERGE (MERGED) -> LOSSLESS_AUDIT (VERIFIED_CLOSED) -->
```yaml
# 示例结构（按 CHG-ALG-001 起连续递增）：
# - id: "CHG-ALG-001"
#   raised_by_step: "LOSSLESS_AUDIT"        # ADVERSARIAL_REVIEW | LOSSLESS_AUDIT
#   category: "TELEPHONE_DISTORTION"        # TELEPHONE_DISTORTION | AMBIGUITY | INVARIANT_BREACH | CODEBASE_MISMATCH | EDGE_CASE_GAP | INTEGRITY_VIOLATION
#   severity: "P0"                          # P0 | P1
#   target_section: "Part I / ALG-003"
#   upstream_or_evidence_ref: "RAW-002 / INV-ALG-001"
#   defect_description: "..."
#   required_fix: "..."
#   status: "OPEN"                          # OPEN | MERGED | VERIFIED_CLOSED
#   merge_note: null
#   verified_in_audit_cycle: null
```

## 3.2 Invariant Regression & Lossless Audit Receipt（检视回归回执）
<!-- 写入主责：LOSSLESS_AUDIT Session（每轮追加，只增不减） -->
```yaml
# 示例结构：
# - audit_cycle: 1
#   result: "FAIL"                          # PASS | FAIL | BLOCKED_CONFLICT
#   counter_integrity_check: "PASS"         # PASS | FAIL
#   upstream_traceability_pct: 0
#   missing_upstream_ids: []
#   invariant_regression_matrix:
#     - inv_id: "INV-ALG-001"
#       verdict: "PASS"                     # PASS | N/A | FAIL
#       evidence: "..."
#   gate_decision: "ROUTE_TO_STRICT_MERGE"  # ROUTE_TO_STRICT_MERGE | FREEZE_APPROVED | EMIT_CONFLICT_REPORT
```
