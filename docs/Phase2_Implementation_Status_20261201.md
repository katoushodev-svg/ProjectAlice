# Project Alice — Phase 2 実装状況・残作業一覧

- **基準日:** 2026-12-01
- **対象:** Phase 2 — Personal Memory
- **目的:** 現在の実装状況、未実装機能、設計上のブロッカー、今後の残作業を整理する
- **情報源:** 2026-12-01実施のリポジトリ・設計資料・テスト調査
- **注意:** 本資料は調査時点の作業ツリーを含む評価であり、すべての変更がGit Commitに反映されているわけではない。
- **スコープ更新:** 2026-12-05。最終Phase 2実装範囲・優先度および確定したQ1〜Q3を追記。2026-12-06にG-01-B設計契約とGate分離を記録。実装状態表は調査時点の評価。

---

## 1. Phase 2 全体の状況

### 1.1 現状サマリー

Phase 2では、Memoryの登録・検索・選択・回答Contextへの利用、Preference API、Relation Reviewの公開制御、Operation/Auditの一部永続化など、基礎機能の実装が進んでいる。

一方、Phase 2全体を完了と判断できる状態には至っていない。

特に以下の領域が残っている。

- Operation実行・Recoveryの一連の処理
- Feature State管理
- Memory管理APIおよび管理UI
- Relation整合性管理
- Audit Gap検出・基本完全性保護・Admin Recovery（高度Monitoringは後続Phase）
- Manual Backup / Restore
- Data Lifecycle / Cleanup
- Security / Identity / Authorization
- Privacy / Data Governance
- Recovery Notification（Outbox / Workerを含む）
- Phase 2 E2Eおよび要求IDとのテスト連携

Recovery NotificationはPhase 2必須とする。Notification Outbox / WorkerはBackend内で実行する。チャネル等の具体的な詳細はR-13契約・設計に従う。

現時点では、R-01〜R-20のいずれも、要求全体としてIMPLEMENTEDと判定できる状態ではない。

### 1.2 実装状況の評価

| 領域 | 現状 |
|---|---|
| Memory Domain | 部分実装 |
| Memory Search / KW_V1 | 基礎機能実装済み |
| Ranking / Retrieval Diversity | 基礎機能実装済み |
| Memory Context / Budget | 基礎機能実装済み |
| Memory Preferences | Backend部分実装 |
| Relation | 部分実装 |
| Operation / Idempotency | 部分実装 |
| Distributed Lock | 基礎機能実装済み |
| Recovery | 部分実装 |
| Audit / Outbox | 配送基盤の主要部分実装済み |
| Backup / Restore | 未実装 |
| Cleanup / Retention | 未実装 |
| Security / Identity | 設計未確定・実装不足 |
| Privacy / Data Governance | 設計未確定・実装不足 |
| Management UI | 未実装 |
| Phase 2 E2E | 未確認・未実施 |

※ 個々のクラスやテストが存在することと、要求全体の完了は区別する。

### 1.3 最終スコープ優先度（2026-12-05）

以下はPhase 2で完成させる範囲と後続Phaseの分類である。P1も「Phase 2最小実装」としてPhase 2完成Gateに含める。安全性を支える要件をP2へ移さない。

| ID | 優先度 | Phase 2範囲 / 後続Phase境界 |
|---|---|---|
| R-01 | P0 | Operation Lifecycle、History、Checkpoint、結果確認・再起動復旧 |
| R-02 | P0 | 承認済みGeneric Idempotency仕様 |
| R-03 | P0 | Lease、Owner、Fencing、競合制御 |
| R-04 | P0 | ACTIVE / RECOVERING / DISABLEDとAPI Gate |
| R-05 | P0 | 安全停止、Retry、再起動後Recovery、手動復旧経路 |
| R-06 | P1 | 安全な処理境界でのCancellation |
| R-07 | P0 | Relation Transaction、Version検証、必要な整合性確認/修復 |
| R-08 | P0 | Strong Read、Recovery Verification、最低限Evidence |
| R-09 | P0 | 重要EventのTransactional Outbox保存・配送 |
| R-10 | P1 | Sequence/Outboxによる基本Gap検知と安全な保留 |
| R-11 | P2 | 高度Metric、統計的異常検知、Dashboard。基本Audit保護はP0に残す |
| R-12 | P1 | Phase 2対象データに限定した安全なCleanup |
| R-13 | P0 | 既存要件どおりのRecovery Notification |
| R-14 | P2 | 独立Runtime化は後続。Backend内WorkerのFencing/再起動復旧はP0維持 |
| R-15 | P1 | Memory管理に必要な基本UI接続 |
| R-16 | P0 | Preference API、回答利用Gate、Version管理 |
| R-17 | P0 | 手動暗号化Memory Backup / Restore |
| R-18 | P1 | 削除後の明示的再登録フロー |
| R-19 | P2 | Recovery専用会話領域・Merge・専用UI。通常会話継続はP0要件に従う |
| R-20 | P0 | 主要API共通Error Code/HTTP/安全なResponse |
| 横断①〜④ | P0 | 状態・DynamoDB整合性・重要Audit・主要Event Association |
| 横断⑤ | P0 | 手動Backup/Restoreの安全契約 |
| 横断⑥ | P1 | Phase 2データに限定したRetention/Cleanup。未解決・依存保護を維持 |
| 横断⑦〜⑧ | P0 | Security/AuthorizationとPrivacy Permissionの最低限 |

Q1：A — ローカル保存＋ユーザーによる外部保管。Q2：A — Authentication / Authorization / Scope / Privacy Permissionの最低限をPhase 2で完成。Q3：B — Notification Outbox / WorkerまでPhase 2で実装。3判断とも確定済みであり、未決事項に戻さない。G-01-B設計契約は`security-design.md` §31.18〜31.19、物理設計は`integrated/database-design.md` §49.9を正とする。System Scope Auditの実装・検証は未完了だが、設計Gateの未決事項ではない。

External Audit PreservationのPhase 2範囲は、Audit永続化、Transactional Outbox、承認済みIntegrity検証、配送状態管理、Retry / Hold、重大異常の検知・記録。外部保全サービスとの自動連携、別マシンへの自動複製、高度な外部保全運用は後続Phaseへ移す。Audit Hash V1はコード上の実装有無と設計承認の有無を分け、未承認仕様を承認済みとして扱わない。

### G-01 最終状態

| Gate | 状態 |
|---|---|
| G-01-A Backup / Restore | 基本方針確定、詳細契約の整合確認 |
| G-01-B Security / Privacy | 設計Gate CLOSED — API/Identity/Permission/Audit契約を統合済み。実装Gate OPEN — System Scope Event、`SYSTEM_SHA256_V1`、Security Payload、Snapshot検証、3 Action配送の実装とテストが残る |
| G-01-C Recovery Notification | 方針確定、R-13仕様に従って実装 |
| G-01-D API Error Contract | 基本方針確定、既存仕様との整合確認 |

Notification WorkerはBackend内で実行する。Backendと独立したWorkerプロセス、Worker種別ごとの独立Runtime、高度なCPU / Memory / Concurrency等のResource Isolationは後続Phaseへ移す。

### 1.4 スコープ変更履歴

| 日付 | 変更 | 理由 |
|---|---|---|
| 2026-12-05 | Q1〜Q3確定判断、G-01最終状態、R-13 Backend内Worker、R-14独立プロセス後続化、External Audit PreservationのPhase 2境界を反映。R-17を手動・ユーザー外部保管に限定し、R-12対象データ限定、R-11高度Monitoring/R-19専用会話の後続化を明記。 | 最終実装計画と確定回答を同期し、旧要件のPhase適用範囲を明確化するため。 |
| 2026-12-06 | G-01-B最小契約とR-09 System Scope Audit契約をSecurity / Database / Worker設計へ統合。設計GateをCLOSED、実装GateをOPENとして分離。 | 実装開始に必要な設計を固定し、`JCS_SHA256_V1`候補の承認状態を変えずに残作業を実装側へ移すため。 |

---

## 2. Git・開発環境の状態

### 2.1 Git状態

| 項目 | 調査結果 |
|---|---|
| Branch | `fix/phase2-memory-preferences-alignment` |
| HEAD | `3c2215bdf16198a04b947ee9ea1573d7491633be` |
| HEAD Commit | `feat: Audit Outboxのページング機能を実装` |
| mainとの差分 | HEADはmain / origin/mainと同じCommit |
| Tracked変更 | 13 path |
| Untracked | 29 path / group |
| Flutter生成物 | 未追跡PNG 44個を含む |

### 2.2 注意事項

- 作業ツリーにはAudit Workerのコード・テスト・設計書の変更が存在する。
- iOS project設定にも差分が存在する。
- R-01〜R-20および横断設計の統合資料、Phase 2 Backend設計、DB設計の一部は未コミット状態。
- Flutterテスト失敗により生成された未追跡PNG 44個が存在する。
- これらの変更・ファイルは、今後の作業で誤って削除・上書きしないこと。

**今後の実装作業では、既存のtracked / untracked変更を必ず保護する。**

ブランチ切り替え、Reset、Clean、Stash、削除などは、対象と影響を確認せずに実施しない。

---

## 3. R-01〜R-20 実装状況

| ID | 要求 | 状態 | 主な残作業 |
|---|---|---|---|
| R-01 | Operation Lifecycle | PARTIAL | Execution Worker、全状態遷移、Recovery連携 |
| R-02 | Idempotency | PARTIAL | RepositoryのBinding / Transaction基盤あり。Generic Request Digest、Versioned Secret、API適用、Cleanup連動期限は未実装 |
| R-03 | Distributed Lock | PARTIAL | Recovery優先制御、Operation Workerとの統合 |
| R-04 | Feature State | NOT_IMPLEMENTED | ACTIVE / RECOVERING / DISABLED管理 |
| R-05 | Recovery | PARTIAL | Recovery Orchestrator、再起動後の再開、15分期限、全体検証 |
| R-06 | Task Cancellation | NOT_IMPLEMENTED | Cancel要求、競合確定、CANCELLED遷移 |
| R-07 | Relation Consistency | PARTIAL | Relation業務更新、整合性検査、Recovery修復 |
| R-08 | Recovery Verification | NOT_IMPLEMENTED | Verification Evidence、Strong Read検証、証跡保存 |
| R-09 | Audit Capacity | PARTIAL | 全生成元接続、管理者解決、監視・通知・外部保全 |
| R-10 | Audit Gap | NOT_IMPLEMENTED | Gap検出、調査・修復履歴、管理者復帰 |
| R-11 | Audit Monitoring | NOT_IMPLEMENTED | Metric、閾値、異常履歴、Notification |
| R-12 | Operation Cleanup | NOT_IMPLEMENTED | Cleanup Job、Due Index、Checkpoint、Retention |
| R-13 | Recovery Notification | NOT_IMPLEMENTED | 通知Outbox、送信状態、Retry、通知先別管理 |
| R-14 | Runtime Isolation | NOT_IMPLEMENTED | 独立Execution Worker Runtime、再起動・Resource上限 |
| R-15 | Management UI | NOT_IMPLEMENTED | Memory管理画面 |
| R-16 | Memory Preferences | PARTIAL | Frontend設定UI、変更履歴・監査統合 |
| R-17 | Backup / Restore | NOT_IMPLEMENTED | Manual Export/Import、暗号化Archive、Restore Plan |
| R-18 | Explicit Re-registration UX | NOT_IMPLEMENTED | 削除後の明示的な再登録フロー |
| R-19 | Recovery Conversation | NOT_IMPLEMENTED | Recovery中の会話、仮保存・統合・削除 |
| R-20 | API Error Contract | PARTIAL | 共通Error Registry、HTTP Status、Severity Mapping |

### 3.1 R-01〜R-05：Operation / Recovery

現状、Operation Domain、Mapper、Repository、Memory登録用Idempotency、Distributed Lockなどの基礎部品が存在する。

しかし、以下の一連の処理が不足している。

- Operationの実行要求から完了までの統合処理
- Execution Workerによる処理
- Checkpointを利用した再開
- OperationとRecoveryの状態連携
- Feature Stateとの連携
- Recovery優先制御
- 再起動後の処理再開
- Retry上限・Timeoutの統合制御

### 3.2 R-06〜R-08：Cancellation / Relation / Verification

Relation判断、暗号化Review、Publish制御などの部品は存在する。

一方、以下が不足している。

- Task Cancellation
- CancellationとCompletionの競合制御
- Relation CRUD全体
- Relationの定期整合性検査
- RecoveryによるRelation修復
- Recovery Verification
- Verification Evidenceの永続化

### 3.3 R-09〜R-13：Audit / Monitoring / Notification

Audit Outboxの配送基盤は主要部分が実装されている。

Phase 2ではR-13 Recovery Notificationを必須とし、Notification Outbox / WorkerをBackend内で実行する。Claim / Lease / Fencing、Recipient別送信状態、Recovery ID + Event IDによる重複排除、Severity別通知、最大5回Retry、未送信・未解決状態の保持、Pending / Stale検査を含む既存要件を維持する。R-14の独立Workerプロセス、Worker種別ごとの独立Runtime、高度なResource Isolationは後続Phaseへ移す。R-11の高度Metric収集、統計的異常検知、Dashboardも後続Phaseへ移し、Audit完全性の最低限、重大異常時の安全停止、未解決状態の保持はPhase 2に残す。

確認できているもの：

- Outbox Claim
- Lease / Fencing
- Retry / Hold
- Reconciliation
- Polling Scheduler
- Streams Runtime
- Audit Hash V1の生成・検証
- 3 Action Transaction
- DynamoDB Local Integration Test

未実装・未確認のもの：

- 全業務Event生成元への接続
- Audit Gap検出
- 24時間照合
- 高度Monitoring Metric / 統計的閾値・Dashboard（後続Phase）
- 異常履歴
- Admin Recovery
- Recovery Notification
- External Audit Preservationの自動連携・別マシン複製・高度運用（後続Phase）

#### Audit Hash V1の承認状態

Audit Hash V1は実装およびテストが存在するが、現行設計書では未承認候補として記載されている。

したがって、実装済みであることと、正式仕様として承認済みであることは区別する。

正式承認前の配送可否とPolling Schedulerの自動起動との整合性を確認する必要がある。

### 3.4 R-14〜R-20：Frontend / Backup / Error Contract

現状のFrontendはConversation中心であり、Memory管理UIは確認できていない。

また、以下の機能が残っている。

- 独立Execution Worker Runtime
- Memory管理UI
- Preference設定UI
- Explicit Re-registration UX
- Manual Backup / Restore
- Recovery Conversation
- 共通API Error Contract

---

## 4. 横断設計①〜⑧の実装状況

| 横断設計 | 項目 | 状態 | 評価 |
|---|---|---|---|
| ① | State Management | PARTIAL | Operation状態の部品はあるが、Feature / Recovery / Worker Stateの統合不足 |
| ② | DynamoDB Consistency Model | PARTIAL | 条件付き書込み、Version、Fencing等はあるが、全処理のTransaction境界・再起動再開が未完 |
| ③ | Audit / Outbox | PARTIAL | 配送正常経路とLocal ITは確認。Gap、Monitoring、通知、管理者復旧等が不足 |
| ④ | Audit Event Association | PARTIAL | Operationの作成・開始イベントを確認。全業務Event生成元の網羅は未確認 |
| ⑤ | Backup / Restore | NOT_IMPLEMENTED | Archive、暗号化、Inspection、Plan / Executeが未実装 |
| ⑥ | Data Lifecycle / Retention | NOT_IMPLEMENTED | Dependency / Retention Registry、Cleanup Worker、Hold処理が未実装 |
| ⑦ | Security / Identity / Authorization | PARTIAL | 固定OWNER / Allowed Device Credential / Human Session / USER Scopeの方針を統合中。Device Credentialを根拠とするSession発行・関連付け、API/DB統合、Worker Capability詳細の実装・検証が未完了 |
| ⑧ | Privacy / Data Governance | PARTIAL | Permission Status、Category、Purpose、Provider方針、専用Table候補は承認・記録済み。Database Designへの物理設計反映、Audit Outbox原子性のAccepted設計との整合が未完了 |

### 4.1 重要な設計ブロッカー

特に以下は実装を進める前に設計を確定する必要がある。

**⑦ Security / Identity / Authorization**

- Identity管理方式
- Authentication方式
- Authorization方式
- RBAC / Scope
- Policy Registry
- Secret管理
- KMS / TLS等のセキュリティ境界

**⑧ Privacy / Data Governance**

- Privacy Permissionの永続化
- Permissionの伝播
- データ分類Matrix
- データ種別ごとの転送制御
- 暗号化・Backup規則

**② DynamoDB Consistency Model**

- Relation chunk budget
- Recovery Evidence
- KW_V1大規模更新
- Scan競合
- Transaction境界

**⑥ Data Lifecycle / Retention**

- Dependency Registry
- Retention Policy
- Cleanup Index
- Hold解除条件
- CleanupとAPI更新の競合制御

---

## 5. 領域別の詳細状況

### 5.1 Memory Domain / CRUD

実装済みの主なもの：

- PersonalMemory
- Memory登録Service
- DynamoDB Repository

不足しているもの：

- Memory List API
- Memory Detail API
- Memory Update API
- Memory Delete API
- Memory Confirm API
- 管理UIとの統合

### 5.2 Memory Search / KW_V1

実装済みの主なもの：

- Keyword Analyzer
- Posting / Index Projection
- Candidate Validation
- Read-back検証

不足・未確認のもの：

- 大規模再構築
- 並行更新時の再検査
- Recovery / Checkpoint契約
- 全体E2E

### 5.3 Ranking / Retrieval Diversity

実装済みの主なもの：

- Ranking Policy
- 重複排除
- Diversity
- Eligibility Policy
- Unit Test

不足しているもの：

- 最終回答までのE2E適用確認

### 5.4 Memory Context / Budget

実装済みの主なもの：

- Context Payload Serializer
- Context Budget
- 回答時検索
- 最終選択検証
- Preference再確認

不足しているもの：

- 全要件に対するAPI / E2E確認

### 5.5 Preference

実装済みの主なもの：

- Preference Domain
- Backend API
- Repository
- Version / If-Match系処理
- Answer Gate

不足しているもの：

- Frontend設定UI
- Permission境界
- 変更履歴・Audit統合

### 5.6 Relation

実装済みの主なもの：

- Relation判断
- Preview
- 暗号化Review Publish制御
- Key Reference
- 一部DynamoDB Local IT

不足しているもの：

- Relation CRUD全体
- 定期整合性検査
- Recovery統合
- Cleanup統合

### 5.7 Audit / Outbox

実装済みの主なもの：

- Audit Outbox Worker
- Audit Event Hash V1
- DynamoDB 3 Action Transaction
- Polling Scheduler
- Streams Runtime
- Retry / Hold
- Reconciliation

不足しているもの：

- 全Event生成元との接続
- Audit Gap
- Monitoring
- Admin Recovery
- External Preservation
- Notification

### 5.8 Backup / Restore

対応するBackendパッケージ・API・Workerは確認できていない。

Phase 2では手動暗号化Memory Backup / Restoreが対象となる。

自動BackupはPhase 2の対象外とする。

### 5.9 Cleanup / Retention

Cleanup Job、Due Index、Checkpoint、Retention実行機能が確認できていない。

### 5.10 Security / Privacy

Phase 2向けのAuthentication / Authorization実装やPrivacy Permission機構は確認できていない。

設計資料にも具体的な方式・分類の未確定事項が残っている。

---

## 6. テスト実施状況

### 6.1 Backend

| テスト分類 | クラス数 | 成功件数 |
|---|---:|---:|
| Unit | 39 | 262 |
| Audit Scheduler / Streams / Worker / Reconciliation Unit | 5 | 23 |
| API / HTTP Integration | 4 | 41 |
| DynamoDB Local Integration | 13 | 90 |
| **合計** | **61** | **416** |

※ 上記は調査時点で実行した対象テストの結果。AWS実環境での検証ではない。

### 6.2 Flutter

| 項目 | 結果 |
|---|---:|
| 全テスト | 254 |
| 成功 | 243 |
| 失敗 | 11 |

失敗した11件はConversationのgolden画像比較。

Root causeは未調査。

Phase 2 Memory UIを検証するテストは確認できていない。

### 6.3 E2E / CI

- Phase 2 E2Eテストは確認できていない。
- Requirement IDと実テストのBindingは未確認。
- Stable Requirement/Test IDによるCI Gateは未確認。
- iOS実機でのPrivate LAN E2Eは未実施。

### 6.4 本番相当の検証

DynamoDB Localでは一部のIntegration Testが成功しているが、以下は未検証。

- AWS Streamsの保持
- Shard Split / Parent-Child順序
- IAM
- AWS側の障害時Checkpoint
- 本番設定
- 本番相当の負荷・Recovery試験

---

## 7. 設計上の未解決事項・ブロッカー

| No. | 対象 | 未解決事項 |
|---|---|---|
| B01 | Audit Hash V1 | 正式承認状態と配送可否 |
| B02 | R-20 | Error Code Registry、HTTP Status、Severity等 |
| B03 | Q7 | Identity、認証、認可、RBAC / Scope、Secret管理 |
| B04 | Q8 | Privacy Permission、データ分類、転送・暗号化規則 |
| B05 | Q2 | Relation chunk budget、Recovery Evidence、KW_V1更新・Scan競合 |
| B06 | Q6 | Retention / Dependency Registry、Cleanup Index、Hold解除 |
| B07 | R-09 / Q3 | Admin Recovery、Audit Gap、Monitoring、Notification、External Preservation |
| B08 | 文書管理 | 設計資料の正本・承認状態・Repository Syncの整合性 |

### 7.1 文書同期

調査時点では、MANIFEST.mdに古いRepository Sync Gateの記述が残っている。

現行のPhase 2設計資料とR要求・横断設計の承認状態を確認し、文書の正本を明確にする必要がある。

---

## 8. Phase 2残作業一覧

以下は、調査結果をもとに整理した残作業の管理単位である。

| Task ID | 対象 | 作業内容 | 優先度 |
|---|---|---|---|
| T01 | G-01-A/B/D | Backup/Restore詳細契約、Security/Privacy具体方式、API Error Contractの既存仕様整合を設計・確認 | P0前提 |
| T02 | R-02 | IMP-001〜008に沿ってSchema/Projection、Key/Version、Generic Digest/Secret、Binding期限/API接続を完成 | P0 |
| T03 | R-01/R-03/R-04 | Operation状態・History/Checkpoint、Lock/Fencing、Feature StateをAPI/Worker経路へ統合 | P0 |
| T04 | R-01/R-05/R-08 | Backend内Worker、Pending再発見、結果不明照合、再起動再開、Recovery Verification | P0 |
| T05 | R-07 | Phase 2 Relation CRUDと整合性検査/安全修復をOperation/Recoveryへ接続 | P0 |
| T06 | R-09/R-13 | 重要Event生成元をOutboxへ接続し、Backend内Notification Outbox/Worker、Claim/Lease/Fencing、Recipient別状態、Recovery ID + Event ID重複排除、Severity別通知、Retry最大5回、未送信保持、Pending/Stale検査を実装 | P0 |
| T07 | R-10 | Sequence/Outboxによる基本Audit Gap検知、保留・証拠ベース調査 | P1 |
| T08 | R-12/横断⑥ | Phase 2データのみを対象に、依存/未解決/Backup保護付きCleanupを実装 | P1 |
| T09 | R-17/横断⑤ | 手動暗号化Memory Backup/Restore、Archive検証、権限・安全な切替/失敗保護 | P0 |
| T10 | R-15/R-16/R-18 | Memory管理基本UI、Preference UI、Explicit Re-registrationをAPI接続 | P1 |
| T11 | R-06 | 安全境界Cancellationと状態競合制御 | P1 |
| T12 | R-20 | 共通Error Contractを主要Phase 2 APIに適用 | P0 |
| T13 | 横断⑦/⑧ / G-01-B | CLOSED済み設計契約を実装。Session認証、USER Scope、Permission Default Deny、Security Audit Event／SYSTEM_SHA256_V1、Transaction原子性、Migration安全性を実装し、Unit/API/DynamoDB Localテストを完了 | P0 |
| T14 | P0/P1全体 | 要求ID/Test ID、DynamoDB Local IT、障害/再起動/競合テストと主要API E2E | 完成Gate |

後続Phaseへ移管：R-11高度Monitoring、R-14独立Runtime化・高度Resource Isolation、R-19 Recovery専用会話、R-17自動Backup/Cloud Backup/NAS自動二重保存/複数端末同期/Conversation History Backup、External Audit Preservationの自動連携・別マシン複製・高度運用。Backend内Workerの再起動復旧、R-13 Notification Outbox/Workerと通知要件、Phase 2 Audit永続化・Integrity検証・Retry/Hold・重大異常記録、手動Backup安全要件はPhase 2に残す。

※ T01〜T14は今回の最終実装計画上の大項目。実装着手前に、具体的な実装単位・依存関係・完了条件へ分割する。

### 8.1 R-02 Idempotency詳細タスク（2026-12-05更新）

以下はQ1〜Q94の決定本文と現在のHEAD / 作業ツリー上で確認した実装との差分である。AWS実環境検証はPhase 2対象外とし、いずれのTaskにも追加しない。Q93 / Q94は正式仕様へ反映済み。

#### R02-IMP-001：設計契約・API・Database整合性確定

- **Priority / Status:** Critical / PARTIALLY_IMPLEMENTED
- **Dependencies:** Q89〜Q92に基づくAPI・Database設計書同期、Export / Restore Execute Projectionの確定
- **Scope:** Q判断の追跡、Export / Restore Executeの対象、Digest Projection、Binding Key・Cleanup期限の資料間整合を確定する。
- **Files / Components:** `docs/R-02_Idempotency_正式仕様書.md`; `docs/integrated/api-design.md` §40.6、§40.18〜40.19、§44.4; `docs/integrated/database-design.md` §49.4; R-02 API/Application契約
- **Implementation / Done:** ExportとRestore ExecuteのSchema・Projectionが一意であること、既存Accepted PK/SKとQ92期限が資料間で整合すること、Q1〜Q94の全判断を追跡できること。
- **Tests:** 設計同期のレビュー。実装後はSchema / Projection仕様に基づくUnit Test。
- **AWS real environment verification:** なし（Phase 2対象外）。
- **Current gap:** Q93のKey構造とQ94の自動削除除外は正式仕様とタスクへ反映済み。API §40.6のExport非Idempotency記述がQ89と矛盾し、DB §49.4はQ92期限との同期が必要。PassphraseはQ89と既存Request SchemaからDigest対象と導けるが、Restore settings Projectionは未確定。

#### R02-IMP-002：Request Schema / Validation

- **Priority / Status:** High / DESIGN_REQUIRED
- **Dependencies:** IMP-001
- **Scope:** Export Schema V1、Restore Execute Schema V1、Strict Validation、Unknown / null / omittedの扱い、RFC 3339検証。
- **Files / Components:** 新規R-02 Application Validation / Schema Registry（Packageは実装時に既存構成へ合わせる）; API §40.4、§40.18
- **Implementation / Done:** Operation Type別Schemaがコード化され、Validation失敗時にDigest生成・Operation受付を行わない。
- **Tests:** Schemaごとの必須・任意・型・制約・Unknown・Null/Omitted・日付Unit Test、受付拒否Test。
- **AWS real environment verification:** なし（Phase 2対象外）。
- **Current gap:** API側のExport / Restore input constraintsは存在するがGeneric Operation Schema / Registryとして接続されていない。PassphraseはQ89に基づく適用解釈で含める。Restore ExecuteのPlan settings ProjectionとIf-Matchの扱いは未確定。

#### R02-IMP-003：Idempotency Key / Version Registry

- **Priority / Status:** High / PARTIALLY_IMPLEMENTED
- **Dependencies:** IMP-001、IMP-002
- **Scope:** UUID v4 / Variant厳密検証、小文字正規化、SHA-256 Key Hash、32-byte Binary属性、Schema × Digest Static Registry。
- **Files / Components:** `backend/src/main/java/com/projectalice/backend/operation/infrastructure/persistence/dynamodb/DynamoDbOperationKeys.java`; `DynamoDbOperationRepository.java`; 新規Key / Registry Component
- **Implementation / Done:** 厳密UUID検証と正規化、Binary Key Hash保存、欠番・再利用のないVersion Registry、許可組合せ検証。
- **Tests:** UUID境界 / Variant / Case、Hash固定値・32-byte、Registry組合せ・未知Version Unit Test。
- **AWS real environment verification:** なし（Phase 2対象外）。
- **Current gap:** RepositoryにはKey文字列のSHA-256 Hex化とQ93に合うPK/SK形状がある。UUID v4検証 / 入力小文字正規化、32-byte Binary属性、Static Version Registryは未接続。

#### R02-IMP-004：Generic Request Digest

- **Priority / Status:** High / NOT_IMPLEMENTED
- **Dependencies:** IMP-001、IMP-002、IMP-003
- **Scope:** RFC 8785 JCS、Projection、Domain Separation + 4-byte big-endian Length Prefix、HMAC-SHA-256、constant-time比較、64 KiB上限。
- **Files / Components:** 新規Generic Operation Digest Service / Canonical Projection。既存の`HmacMemoryIdempotencyDigester`は別契約であり、互換性を確認せず流用しない。
- **Implementation / Done:** 確定済みOperation Type別Projectionと固定Test VectorでDigest bytes / outputが一致し、Digest不一致を安全に判定する。
- **Tests:** JCS、Prefix bytes、HMAC vectors、64 KiB境界、Constant-Time比較呼出し、Schema別Projection Unit Test。
- **AWS real environment verification:** なし（Phase 2対象外）。
- **Current gap:** Generic Operation Repositoryは任意String Digestを受け取るだけ。Generic HMAC / JCS生成器は確認できない。

#### R02-IMP-005：Generic Secret Provider

- **Priority / Status:** High / NOT_IMPLEMENTED
- **Dependencies:** IMP-001、IMP-003
- **Scope:** Local Provider、AWS Secrets Manager Providerのコード、明示Active Version、起動時ロード、旧Version取得、HMAC Service内へのSecret隔離、Fail Closed。
- **Files / Components:** 新規Secret Provider / HMAC Service、Operation Configuration。Memory Mutation用Providerとは契約を分けて評価する。
- **Implementation / Done:** Active Secret取得失敗で起動失敗、Binding参照Version取得失敗で受付失敗。SecretをApplication Service / Repository / Logへ渡さない。
- **Tests:** Provider単体、起動時失敗、Active / old Version選択、欠落Version、ログ漏えい防止Unit Test。
- **AWS real environment verification:** なし（Phase 2対象外。AWS Providerのコード実装と実環境検証は区別）。
- **Current gap:** Memory用HMAC実装は存在するがGeneric契約（version selection、domain、HMAC input）と異なる。Generic Providerは未確認。Q94のためSecret / Digest Version自動削除やBinding参照Cleanupは追加しない。

#### R02-IMP-006：Binding Persistence / Expiry

- **Priority / Status:** Critical / PARTIALLY_IMPLEMENTED
- **Dependencies:** IMP-003、IMP-004、IMP-005
- **Scope:** Q93 Accepted PK/SK維持、Binary `keyHash`、Digest / Schema / Secret Version属性、createdAt / expiresAt、Cleanup完了後90日、Conditional Update。Version参照追跡や旧Version自動削除は含めない（Q94）。
- **Files / Components:** `DynamoDbOperationRepository.java`; `DynamoDbOperationKeys.java`; `DynamoDbOperationMapper.java`; `DynamoDbOperationRepositoryIT.java`; `DynamoDbOperationRepositoryTest.java`; `DynamoDbOperationPersistenceMapperTest.java`; DB §49.4 / Cleanup final transaction.
- **Implementation / Done:** Bindingが必要属性を往復し、Cleanup完了前に失効せず、Cleanup後に`max(createdAt+90d, cleanupCompletedAt+90d)`を論理判定してTTL物理削除待ちなしで原子的再利用できる。
- **Tests:** Mapper round-trip、Cleanup前後期限、TTL未削除、期限切れConditional Update、同時再利用、Transaction原子性のDynamoDB Local IT。
- **AWS real environment verification:** なし（Phase 2対象外）。
- **Current gap:** Operation / History / Binding作成Transaction、Strong Read、Conflict再取得、期限切れCleanup Binding再利用の基盤はある。現行BindingはKey Hash属性をString保存しVersion属性がなく、Cleanup完了前後のQ92期限は未実装。Q93で確定したPK/SK形状自体は既存形状と一致する。

#### R02-IMP-007：Application Acceptance / Error Mapping

- **Priority / Status:** High / NOT_IMPLEMENTED
- **Dependencies:** IMP-001〜IMP-006
- **Scope:** Generic Operation Type制約、Validation / Version / Binding再送、Digest / Secret選択・比較、ExportとRestore Executeへの接続、競合分類、Error Mapping。
- **Files / Components:** 新規Operation Application Use Case / API adapters; `OperationRepository`; `Conversation` API error mappingは既存パターン参照。Backup API controller / use caseは現行Backendに見当たらない。
- **Implementation / Done:** Same Key / Same Requestは既存Operationへ収束、異なるRequestは409、未登録Versionは422、Secret障害は503、期限切れBindingは仕様通り再利用。
- **Tests:** Application Unit Test、Export / Restore Execute API Integration Test、Transaction Cancellation Reason分類Test。
- **AWS real environment verification:** なし（Phase 2対象外）。
- **Current gap:** Operation Repository Portは存在するがGeneric Operation Application / Export・Restore API接続は確認できない。

#### R02-IMP-008：Integration / Concurrency / Security Test

- **Priority / Status:** High / PARTIALLY_IMPLEMENTED
- **Dependencies:** IMP-002〜IMP-007
- **Scope:** Repository / API / Concurrency / Version / Secret / digest Test一式。
- **Files / Components:** `backend/src/test/java/com/projectalice/backend/operation/infrastructure/persistence/dynamodb/DynamoDbOperationRepositoryIT.java`; `DynamoDbOperationRepositoryTest.java`; `DynamoDbOperationPersistenceMapperTest.java`; 新規Digest / Provider / API Test。
- **Implementation / Done:** Same-Key競合、異なるOperation Type / Request、Cross-User、期限切れ・Cleanup境界、秘密情報非漏洩、固定Vector、API結果、Transaction原子性のLocal Testが成功。
- **Tests:** Unit + DynamoDB Local IT + API Integration / concurrency Tests。AWS実環境を使わずに実行する。
- **AWS real environment verification:** なし（Phase 2対象外）。
- **Current gap:** Operation Repository ITはTransaction / Lock / parallel create / Binding reuseを扱い、Unit TestはDigestとOperation Type競合を扱う。Generic digest / API / same-Key concurrency / secret rotationを網羅する一式ではない。今回この文書更新ではテストを実行していない。

#### R-02推奨順序

```text
IMP-001 (設計Gate)
  ├─ IMP-002 (Request Schema / Validation)
  └─ IMP-003 (Key / Version Registry)
       ├─ IMP-004 (Generic Digest) ──┐
       └─ IMP-005 (Secret Provider) ─┴─> IMP-006 (Binding Persistence / Expiry)
                                           └─> IMP-007 (Application / API)
                                                  └─> IMP-008 (Integration / Concurrency / Security Tests)
```

IMP-002、IMP-003はIMP-001でスキーマ投影とKey / Database契約が確定した後、独立して並行実装可能。IMP-004とIMP-005はRegistry / Schemaの契約確定後に分担可能。IMP-006以降はそれらのインターフェースが安定してから進める。

---

## 9. 推奨実装順序

### Step 1：設計Gate

以下の未決事項を確定する。

1. Q7 Security
2. Q8 Privacy
3. R-20 API Error Contract
4. Audit Hash V1承認
5. Q2 DynamoDB Consistency関連
6. Q6 Data Lifecycle / Retention関連
7. 設計資料の正本・承認状態の同期

### Step 2：状態管理・Operation基盤

対象：

- R-01 Operation Lifecycle
- R-02 Idempotency
- R-03 Distributed Lock
- R-04 Feature State

### Step 3：Recovery基盤

対象：

- R-05 Recovery
- R-06 Task Cancellation
- R-08 Recovery Verification
- R-07 Relation Recoveryとの連携

### Step 4：Audit運用完成

対象：

- R-09重要Audit生成元・配送
- R-13 Recovery Notification（Phase 2必須）
- R-10基本Gap検知（P1）
- Admin Recoveryの安全な最低限経路

R-11高度MonitoringとExternal Audit Preservationの自動連携・別マシン複製・高度運用は後続Phaseへ移す。Audit永続化、Transactional Outbox、承認済みIntegrity検証、配送状態、Retry / Hold、重大異常の検知・記録はPhase 2に残す。

### Step 5：Memory管理機能完成

対象：

- R-07 Relation Consistency
- R-15 Management UI
- R-16 Memory Preferences
- R-18 Explicit Re-registration UX

### Step 6：データ保護・ライフサイクル

対象：

- R-12 Operation Cleanup
- R-17 Manual Backup / Restore
- Dependency / Retention Policy Registry

### Step 7：周辺機能・統合

対象：

- R-20 API Error Contractの全体適用
- Requirement/Test ID連携
- Phase 2 E2E

R-14の独立Runtime化とR-19 Recovery Conversationは後続Phase。Backend内Workerの永続状態と再起動復旧はStep 3のP0要件に残す。

---

## 10. Phase 2完了条件

Phase 2は、単に各機能のコードが存在することやUnit Testが成功することだけでは完了としない。

以下をすべて満たすことを完了条件とする。

### 10.1 設計

- R-01〜R-20の要求と横断設計①〜⑧の承認状態が文書間で一致している。
- 未決事項が実装へ流入していない。
- 設計の正本と承認状態が明確になっている。

### 10.2 Memory

- Memoryの登録・検索・選択・更新・削除・確認がBackend APIとFrontendで接続されている。
- Relationの整合性が保証されている。
- PreferenceとPrivacy Permissionが適切に反映される。
- Context Budget、Ranking、Retrieval Diversityが最終回答まで正しく適用される。

### 10.3 Operation / Recovery

- Operation / Lock / Recovery / Feature State / Workerの状態遷移が一貫している。
- Version / Fencing / Checkpointが正しく機能する。
- 再起動・重複要求・応答不明・競合・Timeoutに対応できる。
- Recovery後の整合性が検証される。

### 10.4 Audit

- 全Event生成元がAuditに接続されている。
- Hash / Snapshot検証が行われる。
- Claim / Lease / Retry / Hold / FAILED / Reconciliationが機能する。
- 3 Action TransactionとSequence整合性が保証される。
- Audit Gapの基本検知が機能し、R-13通知が既存要件どおり機能する。
- 高度Audit MonitoringおよびExternal Audit Preservationの自動連携・別マシン複製・高度運用は後続Phaseとする。Audit永続化、Transactional Outbox、承認済みIntegrity検証、配送状態、Retry/Hold、重大異常の検知・記録はPhase 2 Gateに残す。Hash V1は実装有無と設計承認を分離する。

### 10.5 Backup / Cleanup

- Manual Backup / Restoreが暗号化・検証・権限制御に対応する。
- Cleanup / RetentionがDependency、Hold、Recovery状態を考慮する。
- 失敗・再開・競合時のデータ保護が検証される。

### 10.6 Security / Privacy / API

- Authentication / Authorizationが全対象APIに適用されている。
- Privacy Permissionとデータ分類が全対象処理に適用されている。
- API Error Contractが全対象APIで統一されている。
- Security / PrivacyのNegative Testが存在する。

### 10.7 テスト・運用

- Requirement/Test IDが実テストにBindingされている。
- Unit / Integration / DynamoDB Local ITが成功する。
- 再起動・競合・重複・Unknown・障害系テストが成功する。
- iOS実機を含むPhase 2 E2Eが成功する。
- DynamoDB LocalでPhase 2のTransaction/競合/再起動テストが成功する。AWS IAM/Streamsの実環境検証は本書のローカル完了Gateに含めず、運用開始前の別Gateとして管理する。

---

## 11. 今後の進め方

今後は以下のルールでPhase 2を進める。

1. 本資料をPhase 2の実装状況を把握するための基準資料とする。
2. 未実装機能を着手する前に、関連する設計の承認状態を確認する。
3. 既存実装を再調査・再設計する場合は、明確な不整合や不足が確認できた場合に限定する。
4. 実装タスクは、実装対象・変更範囲・依存関係・テスト・完了条件を明確にしてから着手する。
5. 既存の未コミット変更・未追跡ファイルを保護する。
6. 実装完了と要求全体の完了を区別する。
7. Unit Testだけでなく、必要なIntegration Test・Recovery Test・E2Eを完了条件に含める。
8. 設計変更が必要な場合は、既存決定との関係を明確にしてから変更する。

---

## 12. 調査上の制約

- 本資料は2026-12-01時点の作業ツリーを含む調査結果に基づく。
- 未コミット変更を含むため、HEADだけの実装状況とは一致しない可能性がある。
- DynamoDB Localでの成功はAWS実環境での成功を保証しない。
- AWS Streams、IAM、本番設定、負荷・Recovery試験は未確認。
- Flutter golden testの11件の失敗原因は未調査。
- Phase 2 E2Eは未確認・未実施。
- 実DBにおけるAudit Hash分布、Backup対象データ量、Retention対象データの実態は未調査。

以上。
