---
doc_id: "DOC-04-TEST"
doc_version: "0.1.0"
id_namespace: "TST"
stage_status: "DRAFT"                # DRAFT | CLARIFY | ADVERSARIAL_REVIEW | LOSSLESS_AUDIT | STRICT_MERGE | BLOCKED_HUMAN | BLOCKED_CONFLICT | FROZEN
upstream_refs:
  - doc_id: "DOC-00-INVARIANTS"
    revision: "rev-01"
    last_inv_id: "INV-PERF-001"
  - doc_id: "DOC-02-BASELINE"
    version: "0.1.0"                 # MUST 引用已 FROZEN 版本
  - doc_id: "DOC-03-SDD"
    version: "0.1.0"                 # MUST 引用已 FROZEN 版本
counters:                            # 只增不减！检视阶段将核对实际条目数 == counter
  req_last: 0                        # Normative 用例/门禁最大编号 (TST-NNN)
  dec_last: 0                        # Decision Log 条目计数 (DEC-TST-NNN)
  rej_last: 0                        # Rejected Alternatives 条目计数 (REJ-TST-NNN)
  got_last: 0                        # Codebase Gotchas 条目计数 (GOT-TST-NNN)
  chg_last: 0                        # Audit & Change Queue 条目计数 (CHG-TST-NNN)
exit_gate:                           # 仅当以下条件全满足，检视 Session 方可置为 FROZEN
  open_decisions: 0                  # MUST == 0
  open_p0_findings: 0                # MUST == 0
  open_p1_findings: 0                # MUST == 0
  upstream_traceability_pct: 0       # MUST == 100
  invariant_regression: "PENDING"    # PENDING | PASS | FAIL (封版 MUST == PASS)
  last_audit_cycle: 0
---

# 04_Test_Design — 测试设计文档（Lossless Handoff Package）

---

# Part I: Normative Specification（规范性正文）

> **编辑规则**：本部分定义开发验收的唯一可执行测试契约（使用 `MUST / MUST NOT / SHALL`）。严禁出现“验证结果正确”“符合预期”等不可证伪断言；每条用例必须给出精确输入夹具、Mock 禁区与确定性断言表达式。

## 1.0 三重覆盖映射矩阵（宪法 + 规格 + 排雷禁令 100% 强制覆盖）

> **硬规则**：以下三类上游对象 MUST 100% 绑定至至少 1 条可执行 `TST-*` 用例：
> 1. `00_Invariants.md` 全部 `ACTIVE INV-*`；
> 2. `03_SDD.md` 全部 `SDD-*` 与 `02_Baseline_Algorithm.md` 关键 `ALG-*`；
> 3. 上游文档 `2.2` 全部 `ACTIVE_BAN REJ-*` 排雷禁令及 `2.3` 关键 `GOT-*` 存量暗坑（必须设计负向/回归用例防止未来退回旧坑）。

| 上游 / 宪法 / 排雷 ID | 待验证目标摘要（禁止弱化阈值） | 绑定用例 ID (`TST-*`) | 验证类型 | 覆盖状态 / 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `INV-ALG-001` | 概率和 1.0±1e-6，无 NaN/Inf | `TST-001` | `INVARIANT_FALSIFICATION` | `BOUND` |
| `SDD-002` | 接口签名与空输入错误码 | `TST-002` | `CONTRACT_BOUNDARY` | `BOUND` |
| `REJ-SDD-001` | 禁止模块级跨请求缓存 | `TST-003` | `ANTI_REGRESSION_BAN` | `BOUND`（验证跨请求内存释放与零泄漏） |
| `GOT-SDD-001` | 共享缓冲区复用深拷贝保护 | `TST-004` | `LEGACY_GOTCHA_GUARD` | `BOUND`（验证释放后覆写不污染异步数据） |

## 1.1 可执行测试用例规格（Executable Test Cases）

```yaml
- id: "TST-001"
  title: "<精确场景名称>"
  category: "INVARIANT_FALSIFICATION"     # CONTRACT_HAPPY | CONTRACT_BOUNDARY | INVARIANT_FALSIFICATION | ANTI_REGRESSION_BAN | LEGACY_GOTCHA_GUARD | CONCURRENCY_FAULT
  target_refs: ["INV-ALG-001", "ALG-001", "SDD-002"]
  test_file_target: "tests/unit/test_solver_invariants.py::test_tst_001_simplex_bounds"
  preconditions:
    - "<精确初始状态、配置项、固定随机种子>"
  mock_boundary:
    allowed_mocks: ["<允许隔离的外部依赖，如 Clock>"]
    forbidden_mocks: ["<MUST NOT Mock 的核心逻辑/存量暗坑/不变量路径>"]
  exact_input_fixture: "<精确输入值，如全零向量 [0.0, 0.0, 0.0]、含 1e308 极值向量>"
  exact_assertion:
    - "all(math.isfinite(x) for x in out)"
    - "abs(sum(out) - 1.0) <= 1e-6"
    - "all(x >= 0.0 for x in out)"
```

## 1.2 非功能、混沌与自动化验收命令门禁（Non-Functional & Command Gates）

- **`TST-901` [性能与资源阈值门禁]**：
  - 数据集/负载夹具：`<精确样本数、batch 大小、并发度、持续时间>`
  - 硬阈值断言：`<如 p99_latency_ms <= 12.0 且 peak_delta_bytes <= 67108864，与 INV-PERF-* 严格一致>`
- **`TST-902` [开发阶段强制执行的精确验收命令清单]**：
  - 单元测试与排雷回归：`pytest tests/unit/ -v --strict-markers`（要求 `exit_code == 0` 且 0 skipped）
  - 静态/不变量扫描：`<精确 lint / AST 检查命令>`（要求 `exit_code == 0`）
  - 性能/内存压测：`<精确 benchmark 命令>`（要求输出指标 100% 满足 `TST-901`）

---

# Part II: Informative Decision Context（决策上下文附录 · Append-Only）

> **防删改铁律**：本部分所有条目**只增不减（Append-Only）**。`STRICT_MERGE` **MUST NOT** 删除、合并或改写既有条目内容，仅允许在 `2.1` 中回填 `normative_binding`。

## 2.1 Decision Log（裁决账本）
<!-- 写入主责：CLARIFY Session -->
```yaml
# 按 DEC-TST-001 起连续递增：
# - id: "DEC-TST-001"
#   status: "LOCKED"                        # OPEN_NEEDS_HUMAN | LOCKED | SUPERSEDED
#   raised_by_step: "CLARIFY"
#   ambiguity_source: "03_SDD.md#SDD-005"
#   question: "..."
#   options_considered: ["Option A: ...", "Option B: ..."]
#   decision: "..."
#   authority_and_rationale:
#     evidence_type: "CODEBASE_AND_UPSTREAM"
#     evidence_ref: "..."
#     tradeoff_weight: "..."
#   normative_binding: "PENDING_MERGE"      # STRICT_MERGE 合入后回填 TST-NNN
#   supersedes: null
```

## 2.2 Rejected Alternatives（否决方案与排雷区）
<!-- 写入主责：ADVERSARIAL_REVIEW Session（重点固化“看似简单但会导致假阳性测试的 Mock/断言捷径”） -->
```yaml
# 按 REJ-TST-001 起连续递增：
# - id: "REJ-TST-001"
#   status: "ACTIVE_BAN"                    # ACTIVE_BAN | REOPENED_BY_DEC
#   raised_by_step: "ADVERSARIAL_REVIEW"
#   rejected_approach: "使用 MagicMock 替换存量 BufferPool 以简化异步生命周期测试。"
#   why_tempting: "无需构造真实环形缓冲区夹具，测试代码可减少 30 行。"
#   failure_mode_or_counterexample:
#     violated_refs: ["GOT-SDD-001"]
#     counterexample: "Mock 返回独立对象，彻底掩盖真实缓冲区 release 后覆写导致的脏读故障，制造假通过。"
#   downstream_ban: "MUST NOT 在 TST-004 中 Mock BufferPool；MUST 使用真实 BufferPool 实例触发真实内存复写校验。"
#   verified_by_test: "TST-004"
```

## 2.3 Codebase Evidence & Gotchas（存量代码证据与暗坑）
<!-- 写入主责：ADVERSARIAL_REVIEW / LOSSLESS_AUDIT / CLARIFY Session（记录测试环境、存量夹具、全局状态污染等暗坑） -->
```yaml
# 按 GOT-TST-001 起连续递增：
# - id: "GOT-TST-001"
#   repo_ref: "tests/conftest.py::reset_registry (L18-L42)"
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
# 按 CHG-TST-001 起连续递增：
# - id: "CHG-TST-001"
#   raised_by_step: "LOSSLESS_AUDIT"
#   category: "TELEPHONE_DISTORTION"        # TELEPHONE_DISTORTION | AMBIGUITY | INVARIANT_BREACH | CODEBASE_MISMATCH | EDGE_CASE_GAP | INTEGRITY_VIOLATION
#   severity: "P0"                          # P0 | P1
#   target_section: "Part I / TST-003"
#   upstream_or_evidence_ref: "REJ-SDD-001"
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
