---
conflict_id: "CONF-001"
status: "OPEN"                            # OPEN | RESOLVED
triggered_by_stage: "STAGE-04-DEV"        # STAGE-01-BASELINE | STAGE-02-SDD | STAGE-03-TEST | STAGE-04-DEV
breaker_type: "BREAKER_2_CODEBASE_MISMATCH"
# 合法枚举：
# - BREAKER_1_SDD_VS_TEST           (SDD 与测试设计文档冲突)
# - BREAKER_2_CODEBASE_MISMATCH     (文档假设与真实存量代码行为冲突)
# - BREAKER_2_INVARIANT_VIOLATION   (实现或下游规格违背 00_Invariants.md)
# - UPSTREAM_SPEC_DEFECT            (文档阶段检出上游 FROZEN 文档自相矛盾或工单互悖)
routed_to_owner_stage: "STAGE-02-SDD"     # STAGE-00-INVARIANTS | STAGE-01-BASELINE | STAGE-02-SDD | STAGE-03-TEST
created_at: "YYYY-MM-DD"
resolved_at: null
resolved_by_refs: []                      # 解决后填入对应的 DEC-* / CHG-* / INV-* 编号
---

# Spec Conflict Report: CONF-001

## 1. 冲突双方精确锚点（Side A vs Side B）
- **Side A（规范 / 测试 / 宪法）**：`<文档路径#条款 ID (L行号)>` — `<逐字摘录或精确约束>`
- **Side B（冲突文档 / 真实存量源码 / 宪法）**：`<文档路径#条款 ID 或 源码路径::符号 (L起-L止) @ git_commit>` — `<客观观测到的冲突事实>`

## 2. 最小复现证据
- **源码签名 / 断言对比 / 命令报错输出**：
  ```text
  <粘贴最小可复现证据，严禁臆测描述>
  ```

## 3. 当前已中止的工作状态
- **已暂停任务**：`<当前被阻断的条款 ID / 用例 ID / 模块名称>`
- **已触碰的未提交文件（如有）**：`<列表或 NONE；确认未写入任何硬编码绕过逻辑>`

## 4. 需要上游裁决与同步的问题清单
1. `<明确提出二选一或多选一的规格修订问题，供上游 CLARIFY 写入 Decision Log>`
2. `<是否需要将本次暴露的存量事实固化为 GOT-*，或经人工审批追加至 00_Invariants.md>`
3. `<上游修订封版后需级联触发 LOSSLESS_AUDIT 的下游文档清单>`
