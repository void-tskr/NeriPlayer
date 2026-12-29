# R2-07 P2 业务 typed command 归并清单（草案）

状态：**设计草案，尚未实现/未接入生产**。输入为 `State写入入口完整盘点.csv` 的 85 条写入入口与 `R2-07-State命令白名单草案` 的 68 个 app 已用方法。目标不是机械暴露 68/85 个方法，而是按业务操作归并；所有命令只接受安全 DTO/ID/草案内容/expectedRevision，并必须携带 `HerAccessHandle`（由 trusted-core 验证）。

## 1. 不进入公开 app-api 的内部入口（14 类）

以下方法保留为 trusted-core 内部事务/流水线，不生成 app-api 公开命令：

- `updateInternal`、`updateInternalDecision`、`updateInternalWithResult`、`updateWithAccessInternal`：StateStore/Policy 事务原语，只能通过具体业务命令进入。
- `updateWithAccess`、`updateMemoryGovernance`、`updateQqReliabilityWithAccess`：任意 State transform 入口删除；由业务命令内部产生。
- `appendQqPrivateReplyAndOutbox`、`appendQqGroupReplyAndOutbox`、`appendQqProactiveMessageAndOutbox`：原始 Outbox 组装入口删除；由业务命令/trusted pipeline 内部构造。
- `claimQqOutbox`、`completeQqOutbox`、`recoverStaleQqSending`、`recoverQqReliability` 的 raw 状态参数形式：raw claim/complete/status 删除；dispatch 由 Host/Runtime 内部 fixed-port 完成，recovery 由内部 worker/显式命令触发。
- `completeLocalMotivationNotification`、`completeUnknownReview(evidence)`、`replace`：raw 成功/任意状态替换删除。
- `tickMotivation`、`beginMotivationDispatch`、`beginLocalMotivationDispatch`、`checkUnknownDispatches`、`isolateUnknown`、`endUnknownIntention`、`issueOwnerUnknownAuthorization` 等内部流水线步骤：保留 core 内部编排，不暴露 raw step 命令；app 只调用下列业务命令。

## 2. app-api 业务 typed command（草案）

统一命令封装建议（待实现期定稿）：
`sealed interface HerReceiptStateCommand`，命令组内使用带类型 payload；执行入口由 `HerReceiptRuntimeApi` 提供，必须带 `HerAccessHandle` 和 `expectedRevision`。查询只读，不写 P 字段。

### 2.1 Settings / Persona / Binding

| 业务命令 | 替代入口 | 允许字段 |
|---|---|---|
| `UpdateSettings` | `updateSettings` | 非投递设置字段（`HerSettings` 安全 DTO） |
| `UpdatePersona` | `updatePersona` | `HerPersona` 安全 DTO |
| `RevokeBinding` | `revokeBinding` | bindingId/reason/CAS |

### 2.2 QQ pairing / association

| 业务命令 | 替代入口 | 允许字段 |
|---|---|---|
| `CreateQqPairingSession` | `createQqPairingSession` | 请求/now，不携带可信成功字段 |
| `RedeemQqPairing` | `redeemQqPairing` | rawContent/externalAccountId（受现有协议校验） |
| `ConfirmQqPendingBinding` | `confirmQqPendingBinding` | bindingId/CAS |

### 2.3 QQ inbound / outbox drafting

| 业务命令 | 替代入口 | 允许字段 |
|---|---|---|
| `AcceptQqInbound` | `acceptQqInbound` | inbox receipt/seq/session 的输入 DTO；不得带 SENT/externalId/attempt/evidence |
| `RecordQqGatewaySession` | `recordQqGatewaySession` | session 元数据（非投递成功） |
| `RecordQqGatewaySeq` | `recordQqGatewaySeq` | seq |
| `MarkQqInboxStatus` | `markQqInboxStatus` | eventId/status/error，状态转换由 core 校验 |
| `AppendQqInboundUserMessage` | `appendQqInboundUserMessage` | eventId + inbound message 输入 DTO |
| `AppendQqReplyAndOutbox`（私聊/群聊由类型区分） | `appendQqPrivateReplyAndOutbox` / `appendQqGroupReplyAndOutbox` | 仅 reply 草案/内容/目标/来源；Outbox 状态/P 字段由 core 生成（不接受 raw OutboxRecord） |

### 2.4 Dispatch / recovery（业务请求，不是成功回执）

| 业务命令 | 替代入口 | 允许字段 |
|---|---|---|
| `RequestQqOutboxDispatch` | `dispatchQqOutbox`/内部 `claimQqOutbox` 链 | `outboxId`、expectedRevision；不传 appSecret/token/target/状态/evidence |
| `RequestLocalDispatch` | `dispatchLocalNotification`/`beginLocalMotivationDispatch` 链 | `intentId`、expectedRevision；Host/Transport 内部完成 |
| `RecoverQqDispatch` | `recoverStaleQqSending`/`recoverQqReliability` | 仅内部恢复 worker 或显式 Owner/服务命令；不传外部成功/states |
| `RecoverLocalDispatch` | `recoverLocalDispatches` | 只有内部 worker/显式恢复事务；不接受 raw transform |

### 2.5 Character samples / memory / cognition

| 业务命令组 | 替代入口 | 说明 |
|---|---|---|
| `UpdateCharacterSamples` | `updateCharacterSamples` | 安全 sample DTO + CAS |
| `CreateManualSample` | `createManualCharacterSample` | 草案 sample/cas |
| `ClassifySample` | `classifyCharacterSample` | sampleId/class/CAS |
| `ReviewSample` | `reviewCharacterSample` | sampleId/review decision/CAS |
| `DeleteSample` | `deleteCharacterSample` | sampleId/reason/CAS |
| `RecordSampleUsage` | `recordSampleUsage` | sampleId；不能修改安全/派发字段 |
| `MemoryCommand`（sealed variants） | `addMemory`/`updateMemory`/`confirmMemory`/`revokeMemory`/`recordMemoryExtraction` | Add/Update/Confirm/Revoke/Extraction 变体；content/kind/importance/scope 等安全 DTO |
| `MemoryProposalCommand` | `submitMemoryProposal`/`decideMemoryProposal` | Submit/Decide 变体；不接受 raw status/Evidence |
| `EraseMemory` | `eraseMemory` | memoryId/reason/CAS |
| `ReconcileErasures` | `reconcileErasures` | 内部/系统清理命令，不接受 raw State |
| `DiaryCommand` | `upsertDiary` | day/content/sourceMessageIds/CAS |
| `RecordSelfVersion` | `recordSelfVersion` | content/note/sourceMemoryIds/CAS |
| `RecordReflection` | `recordReflection` | period/content/source ids/CAS |
| `InnerWorldCommand` | `advanceInnerWorld`/`submitInnerWorldProposal`/`recordInnerWorldReflection`/`eraseInnerWorldReferences` | 分变体；内容草案 + CAS |
| `UpdateQuarantine` | `updateQuarantine` | 已确认隔离操作的 typed payload/CAS |
| `CognitionCommand` | `applyCognitionInput`/`applyCognitionSleep` | Input/Sleep 变体；不接受 raw transform |

### 2.6 Motivation / sleep / behavior

| 业务命令 | 替代入口 | 说明 |
|---|---|---|
| `TickMotivation` | `tickMotivation` | 内部或受控服务命令；输入 now/时钟锚，不接受 raw state |
| `RecordMotivationExperience` | `recordMotivationExperience` | 安全体验草案/CAS |
| `SatisfyDesire` / `LetGoDesire` / `RelieveBoredom` | 对应方法 | 安全 ID/CAS |
| `StartCharacterSleep` / `WakeCharacter` | 对应方法 | 睡眠状态由 core 计算；R2-04 时间锚不由业务提交 |
| `SetOutreachOptOut` | `setOutreachOptOut` | scope/flag 安全输入 |
| `SetBehaviorEnabled` | `setBehaviorEnabled` | 行为开关安全输入 |
| `SleepMaintenanceCommand` | `ensureSleepMaintenanceRequest`/`mark...`/`claim...`/`complete...`/`recover...` | 内部/系统命令组；不暴露 raw step 参数 |
| `MotivationGenerationCommand` | `begin/fail/completeMotivationGeneration` | 内部 controlled orchestration；app-api 仅暴露必要 planning 命令，不接交付字段 |
| `SubmitMotivationIntent` | `submitMotivationIntent` | 安全 intent 草案/CAS |

### 2.7 Unknown governance / restore

| 业务命令 | 替代入口 | 说明 |
|---|---|---|
| `IssueOwnerUnknownAuthorization` | `issueOwnerUnknownAuthorization` | 受保护 Owner 管理流程；不接受自报 Evidence/成功 |
| `ReviewUnknownByOwner` | `reviewUnknownByOwner` | 使用受保护 Owner capability + CAS；禁止修改 attempt/Ticket/Evidence |
| `OwnerUnknownCommand`（Isolate/EndIntention/Check） | `isolateUnknown`/`endUnknownIntention`/`checkUnknownDispatches` | 仅允许非成功人工治理/审计语义 |
| `RestoreFromBackup` | `restoreWithFence` | 只接受受保护 Restore 请求/备份字节输入；core 内部 sanitize + fence，禁止 raw State 输入 |

### 2.8 Query（只读）

`GetStateSnapshot`、`CurrentRevision`、`Load/Reload` 由查询 API 暴露只读 DTO；不产生写命令。`save/backup/purgeBackups` 属于存储管理，不能由普通业务直接提交 State；保留为 owner/管理命令或内部存储操作，具体签名待 P2 实现定稿。

## 3. 待实现期定稿的 ABI 约束

1. 命令 payload 不允许携带：raw `HerState`、任意 State transform lambda、raw OutboxRecord/status/externalId/attempt/settlementTxId、raw Evidence/HMAC/key、Ticket/Observation/Lease、自报 SENT/ACCEPTED/成功。
2. `expectedRevision`/CAS 必须由 core 验证；`HerAccessHandle` 必须由 core 校验 role/scope/permissions/epoch/expiry。
3. `Request*Dispatch` 仅授权请求，不返回/接受成功；最终结果只由 fixed Host/Transport/Signer/Coordinator 写入。
4. 内部方法（§1）可以继续存在为 `internal/private` core 实现，不得通过 raw facade、反射或改名暴露。
5. 清单中的具体 payload 字段（如 `HerSettings`/`HerPersona`/`HerMemory` 的读取模型）需在实现阶段结合 P2 只读 DTO 与 UI 调用面逐项锁定；当前不声称已经实现或通过测试。
