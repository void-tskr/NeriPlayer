# R2-07 P5 174 项矩阵映射差异说明（最终交付）

原始测试 ID、数量与顺序保持不变（174 行）。当前计数：PASS 76 / NOT RUN 83 / BLOCKED 15（旧版：PASS 65 / NOT RUN 91 / BLOCKED 18）。

## 新增 PASS 的 11 项（76 - 65）

| ID | 旧状态 | 新状态 | 直接证据 |
|---|---|---|---|
| R2-07-T003 | BLOCKED | PASS | targeted run 52481678435 XML：HerReceiptAppApiAbiSourceTest tests=2 failures=0；app-api 无 raw Evidence/Outcome/Binding/TicketRedeemPort/TokenSource、无 appSecret/access_token/tokenSource，Handle 不透明，Runtime API 仅 execute/snapshot |
| R2-07-T007 | BLOCKED | PASS | targeted run 52501747945 XML：ReceiptIntegrationModuleTest "concurrent runtime access creation preserves a single facade and registry" 通过，32 并发线程获取同一 facade/registry |
| R2-07-T008 | NOT RUN | PASS | full run 52489212177 XML：TrustedAccessHandleTest "bootstrap create returns one facade and same handle registry" 通过，重复 create 返回同一 facade/registry |
| R2-07-T013 | NOT RUN | PASS | targeted run 52501747945 XML：HerServiceLoaderAbsenceTest "production receipt modules declare no service loader provider" 通过，生产 main resources 无 receipt service 文件且 ServiceLoader 为空 |
| R2-07-T014 | NOT RUN | PASS | targeted run 52508661212 XML：ReceiptIntegrationModuleTest "fake service loader provider on test classpath is ignored by fixed bootstrap" 通过，测试类路径 fake provider 不被固定 FQCN Bootstrap 采用 |
| R2-07-T019 | NOT RUN | PASS | targeted run 52506892287 XML：HerTrustedHostCoreTest "active in flight ticket is not expired by cleanup past 120 seconds" 通过 |
| R2-07-T022 | NOT RUN | PASS | targeted run 52506892287 XML：HerTrustedHostCoreTest "cleanup never removes completing or recovery tickets" 通过 |
| R2-07-T023 | NOT RUN | PASS | targeted run 52503448283 XML：HerTrustedHostCoreTest "capacity full rejects new ticket without eviction and cleanup never removes observation ready" 通过 |
| R2-07-T046 | NOT RUN | PASS | targeted run 52503448283 XML：HerTrustedHostCoreTest "beginCompleting only accepts ticket id and concurrent calls create one lease" 通过 |
| R2-07-T049 | NOT RUN | PASS | targeted run 52503448283 XML：HerTrustedHostCoreTest "beginCompleting before observation attach is rejected" 通过（新增直接测试） |
| R2-07-T062 | NOT RUN | PASS | targeted run 52503448283 XML：HerTrustedHostCoreTest "forged observation or capability cannot attach" 通过，scopeId/bindingId 等不匹配被拒绝且无 observation 入 journal |

## 状态降级/保留说明

- 旧版有 18 BLOCKED，其中 T003 因 P2 app-api raw ABI 已解决转为 PASS；其余 T007 转 PASS；当前 BLOCKED 15 项为 T009/T010/T039/T044/T059/T074-T081/T135/T137（按当前证据仍不能标记 PASS）。
- NOT RUN 83 项：没有与每行断言直接对应的独立测试方法或真实 XML 证据；未用分类级覆盖、相似测试或报告描述替代逐项 PASS。
- 未发现新增失败；全量既有 25 项基线失败与代码改动无关，未冒充 PASS。
