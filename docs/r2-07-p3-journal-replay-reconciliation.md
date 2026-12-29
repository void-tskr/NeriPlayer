# R2-07 P3 Host Journal Replay 状态对账最小协议（草案，等待 GPT-6 独立审查）

状态：**协议基线（已实施显式 OBSERVATION_READY lifecycle；其余开放点保留保守规则，待独立审查确认）**。本文定义启动 Replay 如何读账、如何判定阻塞/恢复、以及哪些条件不得推断；实现只增加显式 OBSERVATION_READY lifecycle，并保持既有 Runtime 的阻塞/恢复逻辑保守不变。依据：设计 `04`（Ticket/Observation/Lease/Recovery 状态机）、`05`（Restore/R2-05/UNKNOWN 治理）、`08`（StateStore/Commit Journal），以及当前 Host lifecycle 事件 `ISSUED / REDEEMED / SETTLED / EPOCH_FENCE`、observation journal、recovery ledger 与 State `START_MARKER` 实现。若本文与现已批准的安全底线冲突，以 `04/05/08` 为准。

## 1. 记录含义与生命周期

| 记录 | 位置 | 唯一含义 | 何时写/持久化 | 不能推出的结论 |
|---|---|---|---|---|
| `START_MARKER` | State（普通 StateStore commit） | Coordinator 已为某个 Action/Outbox/Message/attempt 授权并持久化“可能开始传输”的状态：attempt 进入 DISPATCHING/IN_FLIGHT，Outbox SENDING，Message SENDING_UNCONFIRMED，保留 dispatchAttemptId/requestFingerprint/target/scope/revision | 在 Host 启动传输前，由 Coordinator 经 StateStore commit 成功 | 不能推出“已发送成功”，也不能推出“传输未开始”；仅表示存在外部副作用可能 |
| `ISSUED` | Host lifecycle journal | Host 在 State 授权后签发了一个内存 Ticket（PENDING）；不代表传输开始 | Ticket issue 时 | 不能推出已发送；重启后没有 Host Ticket/key |
| `REDEEMED` | Host lifecycle journal | Host 将 Ticket 转入 IN_FLIGHT，创建 execution capability，之后才可能调用固定 Transport | `redeem` 成功时 | 不能推出 Transport 返回、不能推出已发送成功 |
| `OBSERVATION_READY` | 语义状态，当前由 observation journal + Host 内存状态表达；**建议补显式 lifecycle 记录** | Host 已在 registry lock 内通过 capability 绑定校验，并把未签 `HerTransportObservation` 持久化到 observation journal（fsync）后转入 OBSERVATION_READY；Transport 结果已捕获，后续可进入 COMPLETING | observation journal fsync 成功后（Host 内存转移前/后崩溃都可由 journal 恢复） | 不能推出 Evidence 已签发、结算已提交或平台已成功；只有 Observation 已可靠捕获 |
| `SETTLED` | Host lifecycle journal | Host 已按 Coordinator `Committed(txId, settlementTxId)` 将 Ticket 转入 COMPLETED，并记下 settledOutcome | StateStore commit 成功、Host 收到 ack/reconcile 后 | 仅表示可信结果已结算，不表示消息“已读/已看到”；也不同时证明外部平台业务语义之外的送达 |
| `EPOCH_FENCE` | Host lifecycle journal + Restore epoch marker | Restore/显式 epoch 轮换已持久化不可逆 epoch 失效边界；旧 keyEpoch/旧 Ticket/Observation/Lease/Evidence/settlementTxId 不得再激活/结算 | Restore 的 EpochInvalidationMarker 阶段 fsync 后 | 不删除历史审计；不能把 fence 前的未结记录“当作成功”；也不能把 fence 后的新 attempt 当作旧 attempt 恢复 |
| observation journal | append-only journal | 记录已通过 capability 校验的未签 Observation 摘要：ticketIdHash/attempt/operation/target/scope/outbox/message/requestFingerprint/observationDigest/observedAt/recordedAt/outcome 摘要 | Host attach fsync 成功时 | 不是 Evidence，不含 HMAC/key/lease/tx；不能直接结算 State |
| recovery ledger | append-only journal | 记录进入 RECOVERY_REQUIRED 的原因、attempt/ticket/lease/tx/observationDigest、是否已持久、时间 | attach 冲突/失败、START_MARKER 后 NotCommitted/Indeterminate、恢复对账失败等 | 不能推出“未发送”或“可自动重试”；它是阻塞证据，不是成功/失败回执 |

约束：
- Journal 为 append-only；物理清理只能在对应 attempt 已终结、恢复证据已归档、且证明启动恢复不会重新激活该 attempt 后按有界策略执行。未决 observation/recovery 与 Restore fence 证据不得删除。
- Host Ticket/key/capability/Lease/tx 仅在进程内，不持久化、不进入 State、不进入 Evidence 明文；进程重启丢失它们是正常且必须的安全行为，不能用持久 key 或重建旧 Ticket 处理旧回执。
- `EPOCH_FENCE` 是恢复边界，不是“清空未决”的许可；fence 只使旧凭证不可激活/结算，未决语义仍需按 §2/§3 对账并保留阻塞。

## 2. Journal 与 State/Action/Outbox/attempt/epoch 的对账身份

主身份键：`(ticketIdHash, dispatchAttemptId)` 仅用于关联 Host 记录；跨到 State 必须用不可变业务身份联合校验，不能只用 attemptId 或时间接近：
- `dispatchAttemptId`
- `actionIntentId`
- `outboxId`（Local/QQ 场景按实际存在字段）
- `localMessageId`（若存在）
- `operation` / `targetKind` / `targetId`
- `scopeId`
- `requestFingerprint`（内容/请求摘要）
- `authorizedRevision` / `dispatchRevision`
- `settlementTxId`（结算提交轴，不是可重用的普通 ID）
- 当前进程/Restore 的 `stateEpoch`/`keyEpoch`（旧凭证不得跨 epoch）

判定规则：
1. **State 归位**：对每条未决 attempt/recovery/journal，必须能从当前 State（或 Restore 后的当前 State audit/tombstone）找到同一业务身份组；找不到、身份字段相互矛盾、或存在多个匹配，一律 `RECOVERY_REQUIRED`/`BLOCK_ALL`，不得新建 attempt 或猜测归属。
2. **完整匹配**：只有当身份组全部字段一致且 epoch 有效时，journal 记录才能用于判定该 attempt 的状态；仅 `attemptId` 相同而 target/scope/outbox/content fingerprint 不同，视为旧/伪造/跨 attempt 回执，拒绝结算并进入恢复（不写成功）。
3. **State 与 Host 时序**：
   - State 无 `START_MARKER`，且 journal 无 `REDEEMED`/observation/recovery：可判定为**尚未跨越传输边界**（pre-START_MARKER），允许按现有安全规则恢复为未发送/FAILED_NOT_SENT 或待授权状态；不得生成成功 State。
   - State 有 `START_MARKER`：无论是否存在 `REDEEMED`，一律视为**可能已产生外部副作用**；若没有已提交且同 tx 的结算 State，保持 UNKNOWN/RECOVERY_REQUIRED，禁止自动重发/退款/新 attempt。
   - Journal 有 `REDEEMED` 但 State 无 `START_MARKER`、或身份不匹配：属于协议矛盾，`BLOCK_ALL`/`RECOVERY_REQUIRED`；不启动 Transport，不推断未发。
   - 有 observation（OBSERVATION_READY 语义）但无 `SETTLED`：不得重试或自动退款；只有满足固定 Signer/Evidence/Coordinator 路径且 State 当前身份仍匹配时可由协同对账完成；无法证明时保持 RECOVERY_REQUIRED。
   - 有 `SETTLED` 且 State 同一 `settlementTxId` 已提交：以 State 为权威，标记 COMPLETED 对账结论；没有 Host Ticket 也不重建旧 Ticket；旧 lease/tx 不得再次结算。
   - recovery ledger 关联的 attempt：在通过 §4 显式恢复前一律阻断；不能因为有 observation 就自动放行。
4. **Epoch 顺序**：用单调 epoch/sequence 与 journal 顺序确定 `EPOCH_FENCE` 边界；fence 之前的未决记录不自动阻断新 epoch 的新业务，但其审计/未决不得删除，且旧 attempt/旧 Evidence/旧 Ticket 永久拒绝；fence 之后若出现旧 keyEpoch/旧 attempt 记录，视为伪造/损坏，`BLOCK_ALL`。若无法确定 fence 顺序（时间戳相同/截断/并发写），按保守 `BLOCK_ALL`，直到 owner 对账。

## 3. 重启后可恢复/必须阻断/必须 UNKNOWN 或 RECOVERY_REQUIRED

| 重启观察 | 允许的启动动作 | 禁止动作 | 结果状态 |
|---|---|---|---|
| State AUTHORIZED，无 START_MARKER；无 REDEEMED/observation/recovery | 丢弃无主内存 Ticket；保留/审计未发 | 不创建新传输、不把旧 attempt 标 SENT | 可按既有规则 FAILED_NOT_SENT/待新授权 |
| State 有 START_MARKER，无 observation/SETTLED | 保持阻塞/对账入口；保留审计 | 不自动重发/退款/新 attempt；不能因无 REDEEMED 判未发 | UNKNOWN / RECOVERY_REQUIRED（按当前 attempt 状态） |
| 有 observation journal，State 同身份、无 SETTLED | 记录 OBSERVATION_READY/恢复待结算；只允许受控验证与当前 tx 对账 | 不重新执行 Transport；不新建 Ticket/第二 attempt | OBSERVATION_READY（恢复视图）或 RECOVERY_REQUIRED |
| 有 recovery ledger，或 journal/State 损坏/冲突/身份不匹配 | 阻断并保留全部证据；进入 owner/显式恢复流程 | 不猜成功/失败；不释放容量；不自动重发 | RECOVERY_REQUIRED；必要时 BLOCK_ALL |
| State 已含 SETTLED/settlementTxId，journal 有同 tx SETTLED | 以 State 为权威完成对账视图 | 不重建旧 Ticket、不二次结算、不改写为失败 | COMPLETED 对账结论（仅结果结算语义） |
| EPOCH_FENCE 后旧记录 | 保留审计并拒绝旧凭证激活 | 不因旧未决阻塞新 epoch 的新业务（除非无法证明 fence 顺序/损坏） | 旧记录失效审计；新业务按新 epoch |
| journal 尾部截断/未完整帧 | 只可丢弃/忽略未完整尾部（若实现能证明只是尾部半帧）并记录审计 | 不把截断帧当作有效记录；不猜测帧内容 | 保留其余完整记录；若不能证明仅为尾部则 BLOCK_ALL |
| 完整记录乱序/重复冲突/中间损坏 | 全量阻断，保留文件 | 不跳过坏记录、不重排后推断成功 | BLOCK_ALL / RECOVERY_REQUIRED |

“允许恢复”仅指启动对账/状态视图与保留证据，不等于允许自动重发或结算；任何结算仍须走固定 Signer/Evidence/Coordinator/StateStore 提交路径，且不得绕过当前 State 重验。

## 4. 重复 Replay、崩溃、损坏、截断、乱序、epoch 不一致

- **重复 Replay 幂等**：同一 journal/State 快照重复执行对账必须产生相同结论；不产生新 Ticket/attempt、不写传输、不重复结算、不重复审计膨胀（审计可去重或按记录数幂等）。
- **崩溃点**：在 observation journal fsync 后、Host 内存状态更新前崩溃：启动按 observation journal + State 恢复 OBSERVATION_READY 语义或 RECOVERY_REQUIRED，不丢 observation；在 recovery ledger fsync 前崩溃不得声称已进入恢复记录；在 SETTLED 写入前崩溃以 State/journ 事实为准；任何不确定保持 blocked。
- **截断**：只允许丢弃 journal 末尾不完整记录（write 半帧），且必须先验证其余完整记录全有效；任何已完整帧的损坏/截断都 BLOCK_ALL，不自动裁掉尾部之外内容。
- **乱序/重复冲突**：同身份 record 顺序违反生命周期（如 SETTLED 早于 REDEEMED、同 attempt 两个不同 observationDigest、同 tx 不同 attempt）→ BLOCK_ALL/RECOVERY_REQUIRED；不得选“最新时间”覆盖。
- **损坏**：校验和/schema/字段非法/UTF-8/身份缺失 → BLOCK_ALL；禁止静默重建或忽略坏记录。
- **epoch 不一致**：旧 epoch 的未结记录不阻断新 epoch 的新派发，但旧 Ticket/Observation/Lease/Evidence 永久拒绝；fence 顺序无法证明或出现 fence 后旧 epoch 记录 → BLOCK_ALL。当前实现的 epoch fence 若以 wall timestamp 比较，协议要求在实现期改为持久单调顺序/epoch（待 GPT-6 审核具体字段）。

## 5. 恢复期间阻止新派发与旧 Evidence 结算

- 每条 unresolved requirement 绑定其 Action/Outbox/attempt/target/scope/identity 组；在这些未决被显式安全关闭或证实已结算前，Coordinator 拒绝：
  1. 同 Action/Outbox/Message/attempt 的新派发、新的外发授权、自动重试/退款；
  2. 旧 attempt、旧 keyEpoch、旧 Restore 前凭证的任何 Evidence 结算；
  3. 旧 Ticket/Lease/tx 的迟到 Observation 激活。
- 全局损坏、fence 顺序不明、journal 损坏时进入 BLOCK_ALL：所有新派发和结算均拒绝，直到显式恢复对账完成。
- 局部未决不扩大为全局阻塞：仅阻断同一身份组及受其容量/策略约束的业务；新的无关 Scope/其他 Action 是否允许按同 Scope/容量规则判断，确保 Scope 隔离与 R2-04 不回归。
- 恢复期间 `RECOVERY_REQUIRED` 占用对应的 active 容量；不释放、不驱逐、不自动清理；所有新派发只读当前 State，不依赖可能存在旧内存 Ticket。

## 6. 恢复操作幂等与不自动重发

- 恢复对账操作是无副作用的纯判定/审计追加（或显式 owner 事务），重复执行幂等；不得在 Replay 中调用 Transport、创建 Ticket、写 SENT/ACCEPTED/externalId/Evidence、自动发送或重试。
- 解除某条 unresolved requirement 只能通过明确、可审计的恢复对账事务：
  1. 证明对应 attempt 已由固定 Coordinator/StateStore 以同一 settlementTxId 提交且 State 身份匹配 → 可恢复为 COMPLETED 结论（以 State 权威）；
  2. 证明它未跨越传输边界且满足既有安全底线 → 可按既定规则回到安全的未发送/待处理，不动成功字段；
  3. 其余（可能已发/结果不确定/冲突）保持 UNKNOWN/RECOVERY_REQUIRED 或走 owner 人工治理（不得伪装平台成功），并保留 recovery ledger。
- 恢复事务必须 CAS/状态版本校验、持久化 journal/ledger 后再更新结论；失败保持原阻塞，不部分放行。
- 任何 UNKNOWN 均不自动重发；R2-05 仅允许同进程、同 attempt、同 Host epoch、真实 Observation/Evidence 的合法迟到结算，重启后的跨 epoch/跨进程旧结果永远拒绝。

## 7. 待 GPT-6 审查确认的开放点（不得由实现自行决定）

1. `OBSERVATION_READY` 是否增加显式 lifecycle journal 记录（当前仅由 observation journal + 内存状态表达），以及其与 `REDEEMED`/`SETTLED` 的准确事件顺序。
2. `EPOCH_FENCE` 的单调顺序载体：已实现——journal 文件按持久追加顺序为每条记录恢复递增 sequence（旧内存测试无 sequence 时回退 timestamp 比较），`EPOCH_FENCE` 以 sequence 为边界；记录格式未改变，重启后从文件帧顺序重建。
3. 局部未决阻断范围：按 Action、Outbox、attempt、extent/Scope 中哪些层级阻断新派发；在有多 Action/多 Scope 时的容量策略。
4. 崩溃在 START_MARKER 与 REDEEMED 之间（无 REDEEMED journal）时，是保持“可能已发”的保守阻塞，还是允许以持久顺序证明 pre-transport 未发（本文默认保守阻塞，除非有额外不可逆证明）。
5. 恢复对账的显式触发/授权接口与 owner 审计模型（是否只有 Owner capability，是否允许状态重建但不允许新派发）。
6. journal 有界归档与 Restore tombstone 的最小保留字段/时长；不得删除未决 recovery/observation。

## 8. 建议直接测试场景（待协议审查后实施）

- 崩溃在 START_MARKER 前/后、REDEEMED 前/后、observation journal fsync 前/后、SETTLED 前/后；重复启动同结果。
- 同 attempt 不同 target/scope/outbox/fingerprint/operation evidence 拒绝；同 tx 幂等；不同 tx 冲突拒绝。
- 截断尾部、完整记录损坏、乱序生命周期、重复冲突、fence 前后旧/新 epoch、fence 顺序不明。
- 恢复期间新派发/旧 Evidence/旧 Ticket 被阻断，无关 Scope 不误阻断；恢复操作重复执行幂等；UNKNOWN 不自动重发。
