# Project Alice — Phase 2 実装状況・残作業一覧

- **基準日:** 2026-12-01
- **対象:** Phase 2 — Personal Memory
- **目的:** 現在の実装状況、未実装機能、設計上のブロッカー、今後の残作業を整理する
- **情報源:** 2026-12-01実施のリポジトリ・設計資料・テスト調査
- **注意:** 本資料は調査時点の作業ツリーを含む評価であり、すべての変更がGit Commitに反映されているわけではない。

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
- Audit Gap検出・Monitoring・Admin Recovery
- Manual Backup / Restore
- Data Lifecycle / Cleanup
- Security / Identity / Authorization
- Privacy / Data Governance
- Recovery Notification
- Phase 2 E2Eおよび要求IDとのテスト連携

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
| R-02 | Idempotency | PARTIAL | 全Operation API、応答不明時の再取得・再開 |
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
- Monitoring Metric / 閾値
- 異常履歴
- Admin Recovery
- Recovery Notification
- External Audit Preservation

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
| ⑦ | Security / Identity / Authorization | DESIGN_BLOCKED | Identity、Device Credential、Token、RBAC / Scope、Secret管理方式が未確定 |
| ⑧ | Privacy / Data Governance | DESIGN_BLOCKED | Privacy Permission、データ分類Matrix、個別データ制御が未確定 |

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
| T01 | R-01〜03 | Operation / Idempotency / Lock統合、Execution Worker、Checkpoint、Recovery連携 | Critical |
| T02 | R-04〜08 | Feature State、Recovery、Cancellation、Verification、Relation修復 | Critical |
| T03 | R-09 | Hash V1承認、全Event生成元接続、Snapshot / Hash統合 | Critical |
| T04 | R-09〜11 | Audit Gap、Monitoring、外部監査保全 | High |
| T05 | R-09 / R-13 | Admin Recovery、Hold / FAILED解決、Notification | High |
| T06 | R-07 | Relation CRUD、整合性検査、修復・保留統合 | High |
| T07 | R-15 / R-18 | Memory管理API、管理UI、Explicit Re-registration UX | High |
| T08 | R-16 | Preference UI、Permission境界、変更履歴統合 | High |
| T09 | R-17 | Manual Backup / Restore | High |
| T10 | R-19 | Recovery Conversation | Medium |
| T11 | R-12 | Cleanup / Retention Worker | High |
| T12 | R-20 | 共通API Error Contract | High |
| T13 | R-14 | 独立Execution Worker Runtime | Medium |
| T14 | Q7 / Q8 | Security / Identity / Privacy設計確定・実装 | Critical |
| T15 | Q6 / R-12 | Dependency / Retention Policy Registry、Cleanup競合ルール | High |
| T16 | 全ID | Requirement/Test ID連携、Phase 2 E2E、CI Gate | High |

※ T01〜T16は調査時点の大項目。実装着手前に、具体的な実装単位・依存関係・完了条件へ分割する。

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

- R-09 Audit Capacity
- R-10 Audit Gap
- R-11 Audit Monitoring
- R-13 Recovery Notification
- Admin Recovery
- External Audit Preservation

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

- R-14 Runtime Isolation
- R-19 Recovery Conversation
- R-20 API Error Contractの全体適用
- Requirement/Test ID連携
- Phase 2 E2E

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
- Audit Gap、Monitoring、Admin Recoveryが機能する。
- External Audit Preservationが検証される。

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
- AWS IAM / Streams / 運用監視を含む本番相当の確認が完了している。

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