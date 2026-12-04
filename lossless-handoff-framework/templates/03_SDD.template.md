---
doc_id: "DOC-03-SDD"
doc_version: "0.1.0"
id_namespace: "SDD"
stage_status: "DRAFT"                # DRAFT | CLARIFY | ADVERSARIAL_REVIEW | LOSSLESS_AUDIT | STRICT_MERGE | BLOCKED_HUMAN | BLOCKED_CONFLICT | FROZEN
upstream_refs:
  - doc_id: "DOC-00-INVARIANTS"
    revision: "rev-01"
    last_inv_id: "INV-PERF-001"
  - doc_id: "DOC-02-BASELINE"
    version: "0.1.0"                 # MUST 引用已 FROZEN 的基线算法文档版本
counters:                            # 只增不减！检视阶段将核对实际条目数 == counter
  req_last: 0                        # Normative 条款最大编号 (SDD-NNN)
  dec_last: 0                        # Decision Log 条目计数 (DEC-SDD-NNN)
  rej_last: 0                        # Rejected Alternatives 条目计数 (REJ-SDD-NNN)
  got_last: 0                        # Codebase Gotchas 条目计数 (GOT-SDD-NNN)
  chg_last: 0                        # Audit & Change Queue 条目计数 (CHG-SDD-NNN)
exit_gate:                           # 仅当以下条件全满足，检视 Session 方可置为 FROZEN
  open_decisions: 0                  # MUST == 0
  open_p0_findings: 0                # MUST == 0
  open_p1_findings: 0                # MUST == 0
  upstream_traceability_pct: 0       # MUST == 100
  invariant_regression: "PENDING"    # PENDING | PASS | FAIL (封版 MUST == PASS)
  last_audit_cycle: 0
---

# 03_SDD — 软件设计文档（Lossless Handoff Package）

---

# Part I: Normative Specification（规范性正文）

> **编辑规则**：本部分是开发阶段唯一实现依据，仅允许包含单义、可验证的工程规格（使用 `MUST / MUST NOT / SHALL`）。仅允许由初稿生成和 `STRICT_MERGE` 阶段修改；每处改动须绑定 `DEC-SDD-*` 或 `CHG-SDD-*`。

## 1.0 上游约束映射与不变量绑定表（防传话筒失真强制表）

> **硬规则**：`00_Invariants.md` 中每一条 `ACTIVE` 不变量、`02_Baseline_Algorithm.md` 中每一条 `ALG-*` 及上游 `ACTIVE_BAN REJ-ALG-*`，MUST 在下表中显式承接；严禁弱化数值边界或遗漏禁令。

| 上游 / 宪法 ID | 约束摘要（禁止弱化数值/条件） | 本阶段承接 ID (`SDD-*`) | 承接状态 | 核验/不适用说明 |
| :--- | :--- | :--- | :--- | :--- |
| `INV-ALG-001` | `<原文核心数值与条件>` | `SDD-001` | `BOUND` | `<对应模块与断言点>` |
| `ALG-001` | `<基线算法条款摘要>` | `SDD-002` | `BOUND` | `<接口校验与错误码映射>` |
| `REJ-ALG-001` | `<上游排雷禁令摘要>` | `SDD-003` | `BOUND` | `<明确本设计未采用被禁做法>` |

## 1.1 模块划分、代码落点与接口契约（Component & Interface Contracts）

- **`SDD-001` [文件落点与变更围栏]**：
  - 新增文件：`<精确路径列表>`
  - 修改文件：`<精确路径 + 允许改动的类/函数符号列表>`
  - 禁止改动红线：MUST NOT 修改 `<存量不可改动接口/文件列表>`。
- **`SDD-002` [接口签名与数据结构 Schema]**：
  - 精确签名（含类型注解、默认值、返回类型）：
    ```text
    def target_fn(param_a: TypeA, param_b: TypeB) -> ReturnType: ...
    ```
  - 入参/出参字段约束与序列化格式：`<精确字段名、类型、必填性、边界值>`。
- **`SDD-003` [错误码与异常传播契约]**：
  - 确定性错误码映射表：`<触发条件 -> 精确异常类/错误码 -> 调用方可见行为>`；严禁静默吞异常。

## 1.2 核心执行流、并发与资源生命周期（Execution Flow & Lifecycle）

- **`SDD-004` [核心调用链与状态转移表]**：
  - 状态机转移表：`<CurrentState + Event + Guard -> NextState + SideEffect>`（显式定义非法状态转移的错误返回）。
- **`SDD-005` [并发模型、锁顺序与幂等/重试边界]**：
  - 线程/协程归属：`<热路径 vs 后台 Worker 边界，绑定 INV-ARCH-*>`。
  - 锁获取固定全序：`<LockA -> LockB>`，禁止反向嵌套。
  - 超时/重试/幂等契约：超时 `== <精确 ms>`，最大重试次数 `== <精确整数>`，幂等键定义 `== <精确字段>`。
- **`SDD-006` [内存、句柄与缓存生命周期]**：
  - 内存拷贝/所有权转移点：`<何处必须深拷贝以规避 GOT-*>`。
  - 作用域释放责任：`<明确所有缓存/句柄的创建与销毁钩子，绑定 INV-PERF-* 与 REJ-*>`。

## 1.3 存量系统集成与向后兼容契约（Legacy Integration & Compatibility）

- **`SDD-007` [存量符号依赖契约]**：
  - 依赖的真实存量符号：`<file::symbol @ commit_sha>` 及其已核验的真实行为（引用 `GOT-SDD-*`）。
- **`SDD-008` [向后兼容、开关与回滚边界]**：
  - 协议/持久化向后兼容规则：`<明确兼容版本范围与默认值>`。
  - 特性开关 / 降级路径：`<精确配置键、默认值与回滚条件>`。

---

# Part II: Informative Decision Context（决策上下文附录 · Append-Only）

> **防删改铁律**：本部分所有条目**只增不减（Append-Only）**。`STRICT_MERGE` **MUST NOT** 删除、合并或改写既有条目内容，仅允许在 `2.1` 中回填 `normative_binding`。下游（`04_Test_Design` 与 `开发执行`）**MUST** 遵守全部 `ACTIVE_BAN` 禁令，严禁为了“代码更简洁”退回到 `2.2` 中否决的写法。

## 2.1 Decision Log（裁决账本）
<!-- 写入主责：CLARIFY Session -->
```yaml
# 按 DEC-SDD-001 起连续递增：
# - id: "DEC-SDD-001"
#   status: "LOCKED"                        # OPEN_NEEDS_HUMAN | LOCKED | SUPERSEDED
#   raised_by_step: "CLARIFY"
#   ambiguity_source: "02_Baseline_Algorithm.md#ALG-004"
#   question: "..."
#   options_considered: ["Option A: ...", "Option B: ..."]
#   decision: "..."
#   authority_and_rationale:
#     evidence_type: "CODEBASE_AND_UPSTREAM" # UPSTREAM_DOC | CODEBASE_EVIDENCE | INVARIANT | HUMAN_OWNER
#     evidence_ref: "..."
#     tradeoff_weight: "..."
#   normative_binding: "PENDING_MERGE"      # STRICT_MERGE 合入后回填 SDD-NNN
#   supersedes: null
```

## 2.2 Rejected Alternatives（否决方案与排雷区）
<!-- 写入主责：ADVERSARIAL_REVIEW Session -->
```yaml
# 按 REJ-SDD-001 起连续递增：
# - id: "REJ-SDD-001"
#   status: "ACTIVE_BAN"                    # ACTIVE_BAN | REOPENED_BY_DEC
#   raised_by_step: "ADVERSARIAL_REVIEW"
#   rejected_approach: "..."
#   why_tempting: "..."
#   failure_mode_or_counterexample:
#     violated_refs: ["INV-PERF-001", "GOT-SDD-001"]
#     counterexample: "..."
#   downstream_ban: "MUST NOT ..."
#   verified_by_test: "PENDING_TST"         # 测试设计阶段映射到 TST-NNN
```

## 2.3 Codebase Evidence & Gotchas（存量代码证据与暗坑）
<!-- 写入主责：ADVERSARIAL_REVIEW / LOSSLESS_AUDIT / CLARIFY Session -->
```yaml
# 按 GOT-SDD-001 起连续递增：
# - id: "GOT-SDD-001"
#   repo_ref: "src/legacy/module.py::Class.method (L112-L149)"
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
# 按 CHG-SDD-001 起连续递增：
# - id: "CHG-SDD-001"
#   raised_by_step: "LOSSLESS_AUDIT"
#   category: "TELEPHONE_DISTORTION"        # TELEPHONE_DISTORTION | AMBIGUITY | INVARIANT_BREACH | CODEBASE_MISMATCH | EDGE_CASE_GAP | INTEGRITY_VIOLATION
#   severity: "P0"                          # P0 | P1
#   target_section: "Part I / SDD-005"
#   upstream_or_evidence_ref: "ALG-004 / INV-ALG-001"
#   defect_description: "..."
#   required_fix: "..."
#   status: "OPEN"                          # OPEN | MERGED | VERIFIED_CLOSED
#   merge_note: null
#   verified_in_audit_cycle: null
```

## 3.2 Invariant Regression & Lossless Audit Receipt（检视回归回执）
<!-- 写入主责：LOSSLESS_AUDIT Session（每轮追加，只增不减） -->
```yaml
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
