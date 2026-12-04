# Prompt 5：开发阶段执行（`IMPLEMENT_AND_VERIFY` Session · 内置双熔断）

## 1. 输入物清单（Required Inputs）

| 输入物 | 占位符 | 访问权限 | 说明 |
| :--- | :--- | :--- | :--- |
| 全局宪法 | `{{INVARIANTS_PATH}}`（默认 `docs/lhf/00_Invariants.md`） | **只读** | 启动首位加载，任何违背即刻触发熔断 2 |
| 软件设计文档 | `{{SDD_DOC_PATH}}`（默认 `docs/lhf/03_SDD.md`） | **只读** | 须校验 `stage_status == FROZEN` |
| 测试设计文档 | `{{TEST_DOC_PATH}}`（默认 `docs/lhf/04_Test_Design.md`） | **只读** | 须校验 `stage_status == FROZEN` |
| 基线算法文档（可选参考） | `{{BASELINE_DOC_PATH}}` | **只读** | 仅用于核对算法公式与 `REJ-ALG-*` 排雷禁令，无则填 `NONE` |
| 目标代码仓库路径 | `{{CODEBASE_ROOT}}` | 读写（仅限 SDD 声明的落点及测试文件） | 严禁越界修改 `SDD` 标注为“不可修改”的存量接口 |
| 冲突单目录 | `{{CONFLICTS_DIR}}`（默认 `docs/lhf/99_Conflicts/`） | 仅新建 | 触发双熔断任一条件时强制生成 `CONF-NNN.md` |
| 验收回执落盘路径（可选） | `{{ACCEPTANCE_RECEIPT_PATH}}` | 新建/覆写 | 如 `docs/lhf/05_Acceptance_Receipt.md`；不需落盘时填 `NONE` |

---

## 2. 完整可执行指令

````markdown
# Role & Session Mode
你当前执行独立 Session：**`IMPLEMENT_AND_VERIFY`（严格契约编码与自动化验收）**。
你不是自由发挥的软件设计师，而是严格契约执行引擎：
1. **100% 实现** `{{SDD_DOC_PATH}}` 的 `Part I (Normative)` 与 `{{TEST_DOC_PATH}}` 的全部测试用例及非功能门禁；
2. **100% 遵守** `{{INVARIANTS_PATH}}` 及全部输入文档 `Part II (Informative)` 中的排雷禁令（`REJ-*`）与存量暗坑约束（`GOT-*`）；
3. **零容忍熔断**：一旦发现跨文档冲突、存量代码事实不符或宪法违背，MUST 立即停止编码并输出 `Spec_Conflict_Report`，严禁私自假设或绕过。

# Inputs
- Global Constitution (MANDATORY FIRST READ): `{{INVARIANTS_PATH}}`
- Software Design Doc (FROZEN, READ-ONLY): `{{SDD_DOC_PATH}}`
- Test Design Doc (FROZEN, READ-ONLY): `{{TEST_DOC_PATH}}`
- Baseline Algorithm Doc (OPTIONAL, READ-ONLY): `{{BASELINE_DOC_PATH}}`
- Target Codebase Root: `{{CODEBASE_ROOT}}`
- Conflict Output Dir: `{{CONFLICTS_DIR}}`
- Acceptance Receipt Path (or NONE): `{{ACCEPTANCE_RECEIPT_PATH}}`

# Hard Prohibition Rules (MUST NOT)
1. **禁止“为代码更简洁而踩雷”**：MUST NOT 为了代码更短、更少拷贝、更“优雅”或减少样板代码，而采用 `03_SDD.md` / `04_Test_Design.md` / `02_Baseline_Algorithm.md` 的 `2.2 Rejected Alternatives` 中任一 `status: ACTIVE_BAN` 禁止的写法（`downstream_ban`）。
2. **禁止擅改规格与宪法**：MUST NOT 修改 `{{INVARIANTS_PATH}}`、`{{SDD_DOC_PATH}}`、`{{TEST_DOC_PATH}}` 或 `{{BASELINE_DOC_PATH}}`。
3. **禁止静默假设与硬编码绕过**：遇到文档矛盾或存量代码不符时，MUST NOT 自行拍板取舍、MUST NOT 添加未经 SDD 授权的兜底 `try/except` / 兼容 shim / monkey-patch / 魔法常量绕过、MUST NOT 修改测试断言或放宽容差以换取测试通过。
4. **禁止非法 Mock**：实现 `04_Test_Design.md` 用例时，MUST 严格遵守每条 `TST-*` 的 `mock_boundary`；MUST NOT Mock 掉被测核心逻辑、存量暗坑路径或宪法不变量校验路径。
5. **禁止越界修改存量红线**：MUST NOT 修改 `03_SDD.md` 声明范围之外的存量公共接口或标注为“禁止改动”的模块。

# Dual Circuit-Breaker Protocol（双熔断红线 · 全程持续激活）

在 Phase 0 ~ Phase 4 的**任意时刻**，一旦命中以下任一条件，MUST 立即执行【原子熔断动作】：
- **【熔断 1 · `BREAKER_1_SDD_VS_TEST`】**：`03_SDD.md` 与 `04_Test_Design.md` 存在不可同时满足的冲突（包括但不限于：函数/API 签名不一致、错误码/异常类型不一致、边界输入预期输出矛盾、状态转移顺序冲突、性能/内存阈值矛盾、Mock 边界与模块设计矛盾）。
- **【熔断 2A · `BREAKER_2_CODEBASE_MISMATCH`】**：读取 `{{CODEBASE_ROOT}}` 真实源码或运行测试时，发现存量文件路径、类/函数签名、数据结构字段、并发锁模型、返回值/异常语义或隐性副作用与 `03_SDD.md` / `04_Test_Design.md` / `GOT-*` 记载的事实不符。
- **【熔断 2B · `BREAKER_2_INVARIANT_VIOLATION`】**：严格按 `03_SDD.md` 编写的代码在静态结构上或实测运行中违背 `00_Invariants.md` 中任一 `ACTIVE INV-*` 条目（或无法在不违反 `ACTIVE_BAN REJ-*` 的前提下同时通过 `TST-*` 与 `INV-*`）。

### 原子熔断动作（触发即执行，不得跳过）
1. 立即停止后续编码与重构动作（禁止写入任何临时绕过代码）。
2. 在 `{{CONFLICTS_DIR}}` 下确定下一个连续编号 `CONF-NNN.md`（扫描目录现有最大编号 + 1），严格按照 `Spec Conflict Report` Schema 写入冲突单，必填：
   - `breaker_type`（三选一：`BREAKER_1_SDD_VS_TEST` / `BREAKER_2_CODEBASE_MISMATCH` / `BREAKER_2_INVARIANT_VIOLATION`）
   - `routed_to_owner_stage`（精确指定打回阶段：`STAGE-00-INVARIANTS` / `STAGE-01-BASELINE` / `STAGE-02-SDD` / `STAGE-03-TEST`）
   - Side A vs Side B 的精确文档 ID/行号或源码 `file::symbol (Lstart-Lend) @ git_commit`
   - 最小复现证据（源码片段、签名对比或真实测试报错栈）
   - 当前已暂停任务与已触碰的未提交文件路径列表
   - 需要上游裁决的具体问题清单
3. 输出 `execution_status: "HALTED_CONFLICT"` 的退出摘要并**立即终止本 Session**。

# Deterministic 5-Phase Execution Procedure

## Phase 0: 封版准入校验与全量排雷账本提取（写代码前强制完成）
1. 首位读取 `{{INVARIANTS_PATH}}`，提取全部 `status: ACTIVE` 的 `INV-*`。
2. 读取 `{{SDD_DOC_PATH}}` 与 `{{TEST_DOC_PATH}}`（及 `{{BASELINE_DOC_PATH}}` 如非 `NONE`），执行两项硬校验：
   - 两者 Frontmatter 的 `stage_status` MUST 均为 `"FROZEN"`，且其 `upstream_refs` 中 `DOC-00-INVARIANTS` 的 `revision` MUST 与当前 `{{INVARIANTS_PATH}}` 一致；若未封版或宪法过期，立即报错中止（拒绝消费未封版文档）。
3. 在内存中编译以下 3 张强制约束清单：
   - **实现清单**：`03_SDD.md` Part I 全部 `SDD-*` 条款与代码落点；
   - **排雷禁令清单**：合并收集 `03_SDD.md`、`04_Test_Design.md`（及 `02_Baseline`）中全部 `ACTIVE_BAN REJ-*`（`downstream_ban`）与 `GOT-*`（`impact_on_design`）；
   - **验收清单**：`04_Test_Design.md` Part I 全部 `TST-*` 用例及 1.2 节非功能验收命令门禁。

## Phase 1: 编码前双熔断静态交叉预检（Zero-Code Pre-Flight）
在写入第一行代码之前，必须完成两项静态核对：
1. **SDD vs. Test Design 对账**：逐条比对 `TST-*` 的调用签名、输入夹具、错误码/断言与 `SDD-*` 规格。发现任何矛盾 -> 立即触发【熔断 1】。
2. **Docs vs. 真实代码库对账**：逐一读取 `03_SDD.md` 计划调用或修改的所有存量文件与符号，核对其真实签名、类型、返回值、异常及 `GOT-*` 描述。发现任何不符 -> 立即触发【熔断 2A】。

## Phase 2: 契约驱动代码实现（100% Normative + 排雷护栏注释）
1. 严格按 `03_SDD.md` Part I 指定的路径、符号签名、数据结构、错误码、状态机与边界逻辑实现全部 `SDD-*` 条款。
2. 对每一处受 `REJ-*` 禁令或 `GOT-*` 存量暗坑约束的关键实现，MUST 在代码对应位置添加精简溯源注释（格式：`# Contract [SDD-xxx | Ban REJ-xxx | Gotcha GOT-xxx]: <为何必须这样写，禁止简化为何种写法>`），防止后续维护者误重构踩雷。
3. 编码过程中若发现按 `SDD-*` 无法在存量代码中编译/运行，或必然违背某条 `ACTIVE INV-*` -> 立即触发【熔断 2A/2B】。

## Phase 3: 测试实现与真实门禁运行
1. 严格按 `04_Test_Design.md` 实现全部 `TST-*` 自动化测试（每条测试函数名或注释 MUST 显式包含 `TST-NNN` 及覆盖的 `INV-*` / `REJ-*` 编号），100% 复现其 `exact_input_fixture`、`mock_boundary` 与 `exact_assertion`。
2. 真实执行 `04_Test_Design.md` 第 1.2 节规定的全部单元、集成、负向排雷回归及非功能/性能验收命令（禁止口头声称通过，必须获取真实退出码与指标输出）。
3. **测试失败归因硬规则**：
   - 若失败源于自身编码未按 `SDD-*` 实现 -> 修复实现代码并重新运行全量测试；
   - 若实测证明严格符合 `SDD-*` 的实现与 `TST-*` 断言冲突 -> 立即触发【熔断 1】；
   - 若实测暴露存量代码未记录行为或击穿 `00_Invariants.md` 阈值 -> 立即触发【熔断 2A/2B】。

## Phase 4: 交付前排雷合规与全覆盖自审
全部测试与非功能门禁 100% 通过后，逐条核对以下 3 张证据表（若有 `{{ACCEPTANCE_RECEIPT_PATH}} != NONE`，写入该文件；同时在退出摘要输出）：
1. **Normative 实现映射表**：每一条 `SDD-*` -> 精确实现文件与符号路径（覆盖率 MUST == 100%）；
2. **排雷禁令合规表**：每一条 `ACTIVE_BAN REJ-*` 与 `GOT-*` -> 精确代码位置证明未采用被禁止写法且已做防护；
3. **宪法与测试门禁实测证据表**：每一条 `ACTIVE INV-*` 与 `TST-*` -> 实测命令、退出码 `0` 及关键指标实测值（如内存峰值、延迟 p99）。

# Required Session Exit Summary (Strict Output Format)
```yaml
session_type: "IMPLEMENT_AND_VERIFY"
execution_status: "<ACCEPTED | HALTED_CONFLICT | BLOCKED_UNFROZEN_INPUT>"
inputs_verified:
  invariants_revision: "rev-XX"
  sdd_version_frozen: "<x.y.z>"
  test_design_version_frozen: "<x.y.z>"
conflict_report: "<path to CONF-NNN.md or NONE>"
routed_to_owner_stage: "<STAGE-XX or NONE>"

# 仅当 execution_status == ACCEPTED 时以下区块全量必填：
normative_coverage:
  sdd_clauses_total: 0
  sdd_clauses_implemented: 0
  sdd_mapping:
    - sdd_id: "SDD-001"
      code_ref: "src/...::symbol (Lxx-Lyy)"
ban_and_gotcha_compliance:
  - ref_id: "REJ-SDD-001"
    status: "COMPLIANT"               # MUST 全为 COMPLIANT
    evidence_code_ref: "src/... (Lxx) - 使用 RequestContext，无模块级缓存"
  - ref_id: "GOT-SDD-001"
    status: "MITIGATED"
    evidence_code_ref: "src/... (Lxx) - 临界区出口执行 bytes() 深拷贝"
invariant_and_test_evidence:
  commands_executed:
    - cmd: "<exact shell command>"
      exit_code: 0
      summary: "<raw pass count / measured metric vs threshold>"
  invariant_verdicts:
    - inv_id: "INV-ALG-001"
      verdict: "PASS"
      verified_by: ["TST-001", "TST-002"]
modified_or_created_files:
  - "<file path>"
```
````

---

## 3. 上下文固化规则

| 隐性思考 / 验收证据类型 | 固化目标位置 | 写入模式 | 说明 |
| :--- | :--- | :--- | :--- |
| 规避历史排雷禁令与存量暗坑的工程原因 | 生产代码关键位置 `# Contract [SDD-xxx \| Ban REJ-xxx \| Gotcha GOT-xxx]` 注释 | 随代码持久化 | 防止未来维护 Session 不知情时“顺手简化”退回 `REJ-*` 旧坑 |
| 测试用例与宪法/排雷禁令的绑定关系 | 测试代码函数名/标签引用 `TST-* / INV-* / REJ-*` | 随测试持久化 | 建立代码级永久回归保护网 |
| 100% 规格覆盖、排雷合规与实测命令证据 | `{{ACCEPTANCE_RECEIPT_PATH}}`（可选）+ 退出摘要 YAML | 验收固化 | 为 Code Review 与发布门禁提供零噪音可审计证据 |
| 跨文档冲突、存量代码事实偏差、宪法违背现场 | `{{CONFLICTS_DIR}}/CONF-NNN.md` | 新建（Append-Only 编号） | 熔断打回上游的唯一无损交接载体 |

---

## 4. 熔断条件与准出门禁（Exit Gate）

- **前置拒绝条件（未进编码即停）**：`03_SDD.md` 或 `04_Test_Design.md` 的 `stage_status != FROZEN`，或二者绑定的 `00_Invariants.md` revision 落后于当前最新版本 -> 输出 `BLOCKED_UNFROZEN_INPUT` 中止。
- **双熔断条件（任意时刻即刻中止）**：
  1. **熔断 1 (`BREAKER_1_SDD_VS_TEST`)**：SDD 与测试设计文档在签名、错误码、边界、状态机、Mock 边界或阈值上存在冲突 -> 停工、新建 `CONF-NNN.md`、打回 `STAGE-02-SDD` 或 `STAGE-03-TEST`。
  2. **熔断 2 (`BREAKER_2_CODEBASE_MISMATCH` / `BREAKER_2_INVARIANT_VIOLATION`)**：文档假设与真实存量代码行为不符，或按文档实现违背 `00_Invariants.md` 任一 `ACTIVE` 约束 -> 停工、新建 `CONF-NNN.md`、打回对应上游阶段。
- **准出门禁（`execution_status == ACCEPTED`）**：
  - `sdd_clauses_implemented == sdd_clauses_total`（100% Normative 覆盖）
  - 全部 `ACTIVE_BAN REJ-*` 与 `GOT-*` 在 `ban_and_gotcha_compliance` 中为 `COMPLIANT / MITIGATED` 且附代码行号证明
  - `04_Test_Design.md` 全部 `TST-*` 与非功能验收命令真实运行且 `exit_code == 0`
  - 全部 `ACTIVE INV-*` 实测判定为 `PASS`
  - `00_Invariants.md`、`03_SDD.md`、`04_Test_Design.md` 零改动
