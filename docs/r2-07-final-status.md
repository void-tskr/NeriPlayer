# R2-07 最终状态与未完成项

## 已完成并保留
- P1：Restore 与最终结算线性化保护继续由既有测试覆盖（`restore cannot cross local notification final settlement`、`restore admission refuses while a consumed ticket is in settlement occupancy` 等）；未改动其规则。
- P4：生产 `PrologueHerStateRepository` 的 state commit/recover 通过固定 `HerStateStoreBridge` 反射入口委托 core `HerTrustedStateStore`（commit/recover 均走 journal、fsync、readback、epoch/restore 阶段），生产 StateStore 持久化已统一到 trusted-core。
- P3 基线：Host attach 在 observation journal 持久化后追加显式 `OBSERVATION_READY` lifecycle；Runtime 启动 Replay 支持截断尾部修复、损坏/乱序 fail-closed、未决 attempt/observation/recovery 阻断、EPOCH_FENCE 和旧记录失效；分析器兼容旧 journal（REDEEMED→SETTLED）及新序列（REDEEMED→OBSERVATION_READY→SETTLED）。恢复期间不自动重发、不自动退款；旧 epoch capability/Evidence 不可激活/结算。
- P2 app-api ABI：app-api 不再声明 raw Evidence/Binding/TicketRedeemPort/QQ tokenSource 或 appSecret/access_token；只保留安全只读 DTO、opaque Handle、typed commands、EvidenceView、Runtime API。已有 ABI 源码断言测试（T003/T013/T014）。
- P2 部分生产敏感逻辑已迁入 trusted-core：StateAuthority/ProtectedStateGuard/StateStore/Core codec/Keystore cipher、typed command 实现（settings/persona/binding/behavior/message draft/memory/diary/selfVersion/reflection/outreach/erase/QQ pairing）、QQ credential store/token manager、InnerWorld/Cognition/Provenance/Motivation 子集、Host/Core ticket registry/Replay。

## 未完成项（不得标记完成）
1. P2 生产 Coordinator 迁移尚未完成。源码证据：`app/src/main/java/com/dsh/unzip/ui/her/PrologueHerStateCoordinator.kt` 仍 6147 行并持有 State/锁/业务事务；`PrologueHerController.kt`、`PrologueHerService.kt`、内存/QQ/睡眠编排等 11 个 app 文件仍直接调用该 Coordinator（18 处类型引用与大量方法调用）。app compile classpath 按已批准边界不能包含 trusted-core，且 Controller/Service 需要从 raw `HerAccessContext`/`HerStateCommitResult` 改为 opaque Handle + typed commands；当前 core 未覆盖全部 Coordinator 业务命令（如 sample/qq outbox/cognition/innerworld/restore/unknown review 等完整闭环）。
2. 因此 transitional `her-receipt-legacy-api` 仍被 app 与 core 依赖，生产 app 仍引用 legacy raw 类型；不能宣称 legacy 已退出生产或 P2 完全收敛。
3. QQ WebSocket 生命周期与生产 token 刷新仍由 app `PrologueQQClient`/`PrologueHerService` 使用 appSecret 驱动；core `TrustedQqTokenManager` 已实现并有测试，但生产 WebSocket/Service 未切到它。
4. P3 开放点（`OBSERVATION_READY` 已实现；EPOCH_FENCE 单调序列、State/attempt 全字段对账的显式恢复事务、有界归档）仍按协议保守规则保留，未实现超出当前协议的宽松放行；未获 GPT-6 独立复审意见。
5. P5：按任务书要求不盲目重建全部缺失测试资产；当前仅安全关键/可直接证明的 76 项为 PASS，其余 83 NOT RUN、15 BLOCKED 如实保留。差异见 `r2-07-p5-mapping-diff.md`。
6. P2 生产迁移是剩余主线的真实阻断：不是设计争议或测试缺失，而是完整迁移需要把 app Coordinator/Controller/Service/QQ 生产调用链在不依赖 trusted-core 编译的前提下改写为 typed commands + Handle，并补齐约 40+ 个尚未迁入 core 的业务命令；本分支未完成该改造，不能以反射包装/转发接口替代。
