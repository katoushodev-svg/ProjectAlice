# Project Alice — Phase 2 Backend Implementation Input
## 設計決定事項統合版

- 用途：Phase 2 Backendの残作業を実装するAI Coding Agentへの入力
- 対象：R-01〜R-20、横断設計①〜⑧、および既存Phase 2設計との整合
- 基本方針：確定済みの決定事項を変更せず実装する
- 注意：本書に記載された未決・矛盾・要確認事項を、実装エージェントの判断で確定してはならない

## 0.2 Phase 2最終スコープ決定（2026-12-05）

この節は既存R要件を削除せず、Phase 2と後続Phaseの適用範囲を示す。データ保全・整合性・障害時の安全停止と再開要件は維持する。本節および本書の最終スコープ記載を、Phase 2 Backendの実装基準とする。

| 領域 | Phase 2 | 後続Phase |
|---|---|---|
| R-11 Audit Monitoring | Audit完全性の最低限、重大異常の安全停止、R-13通知 | 高度Metric、統計的異常検知、Dashboard、監視設定運用 |
| R-12 Cleanup | Phase 2で扱うOperation/History/Binding/Memory/Relation/Preference/KW_V1データのみ。未解決状態・依存データの削除保護を維持 | Phase 2対象外の将来Data Type |
| R-13 Recovery Notification | Notification Outbox / WorkerをBackend内で実行。通知対象・Severity・Recipient別状態・重複排除・Retry・保持・Pending/Stale検査・Claim/Fencingを含む | なし（通知チャネル等の詳細は別途設計） |
| R-14 Runtime Isolation | Backend内Workerの永続状態、Fencing、Checkpoint、再起動後の安全な照合・再開 | Backendと独立したWorkerプロセス、Worker種別ごとの独立Runtime、高度Resource Isolation |
| R-17 Backup / Restore | 手動暗号化Memory Backup / Restore。ローカル保存後、ユーザーが外部保管。暗号・検証・Restore安全制御を含む | 自動Backup、Cloud Backup、NAS自動二重保存、複数端末同期、Conversation History Backup |
| External Audit Preservation | Audit永続化、Transactional Outbox、承認済みIntegrity検証、配送状態、Retry/Hold、重大異常の検知・記録 | 外部保全サービスとの自動連携、別マシンへの自動複製、高度な外部保全運用 |
| R-19 Recovery Conversation | R-04/R-05の通常Conversation継続、Memory安全停止・再要求案内 | Recovery専用一時会話、Merge、専用UI |
| 横断⑦/⑧ | Security/AuthorizationとPrivacy Permissionの最低限 | 高度なPolicy管理等。ただし未決事項の確定後に限る |

Q1：A — ローカル保存＋ユーザーによる外部保管。Q2：A — Authentication / Authorization / Scope / Privacy Permissionの最低限をPhase 2で完成。Q3：B — Notification Outbox / WorkerまでPhase 2で実装。これらは確定判断として扱い、未決事項に戻さない。G-01-B契約は`security-design.md` §31.18〜31.19、物理キー・Transactionは`integrated/database-design.md` §49.9を参照する。

### G-01 最終状態

| Gate | 状態 |
|---|---|
| G-01-A Backup / Restore | 基本方針確定、詳細契約の整合確認 |
| G-01-B Security / Privacy | 設計Gate CLOSED — §31.19でSystem Scope Event／`SYSTEM_SHA256_V1`／Security Payload／Legacy User互換を確定。実装Gate OPEN — Event/Outbox/Mapper/Verifier/Workerとテストは未実装 |
| G-01-C Recovery Notification | 方針確定、R-13仕様に従って実装 |
| G-01-D API Error Contract | 基本方針確定、既存仕様との整合確認 |

Notification WorkerはBackend内で実行する。R-14のBackendと独立したWorkerプロセス、Worker種別ごとの独立Runtime、高度なResource Isolationは後続Phaseへ移す。

External Audit PreservationはAudit永続化、Transactional Outbox、承認済みIntegrity検証、配送状態管理、Retry / Hold、重大異常の検知・記録をPhase 2に残す。外部保全サービスとの自動連携、別マシンへの自動複製、高度な外部保全運用は後続Phaseへ移す。Hash V1はコード上の実装と設計上の承認を分け、未承認であれば承認済みとして扱わない。

### 変更履歴

| 日付 | 変更 | 理由 |
|---|---|---|
| 2026-12-05 | Q1〜Q3、G-01最終状態、R-13 Backend内Worker、R-14独立プロセス後続化、External Audit PreservationのPhase 2境界を反映。 | 確定回答と最終適用範囲を実装基準として明確にするため。 |
| 2026-12-06 | G-01-B最小統合を反映。Phase 1未認証操作とPhase 2 Session保護操作を分離し、Worker Credentialを実行元認証、SYSTEM_WORKERを論理Principalとして区別。System Scope Audit契約を§31.19で確定。 | 承認済み境界を維持し、設計Gateと実装Gateを分離するため。実装・検証は未完了。 |

---

# 0. エージェントへの最重要指示

あなたはProject AliceのPhase 2 Backendの残作業を実装するエージェントである。

以下を必ず守ること。

1. 本書および参照元設計資料に記載された確定事項をSource of Truthとして扱う。
2. 既存実装・既存設計を確認してから変更する。既存仕様を推測で置き換えない。
3. 確定済みの設計を、実装の都合で簡略化・変更しない。
4. 未決事項を独自判断で確定しない。
5. 設計間に矛盾がある場合、該当実装を開始する前に矛盾と影響範囲を報告する。
6. DynamoDBのTransaction、Conditional Write、Version、Fencing Token、Checkpoint、Recoveryを必要に応じて組み合わせる。
7. 大規模・長時間処理を単一Transactionで実行しない。
8. 不明な状態で成功・失敗・削除・修復を推測しない。
9. Retryは回数上限と対象範囲を明確にし、入れ子による実質無制限Retryを防止する。
10. Audit、State History、Operational Log、Outbox、Worker Stateを混同しない。
11. Security境界を弱めない。Default Deny、最小権限、Content-free Loggingを維持する。
12. 実装前に関連する既存クラス・Repository・Service・DTO・Table設計・テストを確認する。
13. 既存の命名規則・パッケージ構成・例外処理・テスト方針を尊重する。
14. 実装完了時は、変更ファイル、設計との対応、テスト結果、未実装事項、設計上の懸念を報告する。
15. 本書と矛盾する変更が必要な場合、コードを変更する前に設計変更として提示する。

## 0.1 禁止事項

- 未確認の状態を成功扱いすること
- 根拠のない自動修復
- 既存のMemory削除契約を弱めること
- Audit Eventの通常更新・削除
- 未解決・調査中データのCleanup
- 古いVersion・Owner・Fencing Tokenによる更新
- WorkerによるBackendの状態管理ルールの迂回
- LLM出力を権限・承認・実行指示として直接扱うこと
- Secret、Token、Recovery Key、会話本文、Memory本文を通常Logへ出すこと
- 仕様が不明な機能を「一般的な実装」で補完すること

---

# 1. 基本アーキテクチャ

| 項目 | 決定 |
|---|---|
| Frontend | Flutter |
| Backend | Java / JDK 25 / Spring Boot 4.1.0 |
| Build | Maven 3.9.16 |
| Database | DynamoDB |
| Local Database | DynamoDB Local 3.3.0 |
| AI Provider | OpenAI APIを初期Providerとして利用 |
| AI Architecture | Alice CoreはOpenAIへ直接依存しない |
| PC Agent | Python |
| Browser Automation | Playwright |
| Repository | Monorepo |
| Memory Search | KW_V1 Keyword Inverted Index |
| Vector Store | 使用しない |

## 1.1 基本原則

- ローカル環境での動作を基本とする。
- Backendが状態変更・権限判定・最終確定のAuthorityを持つ。
- データ整合性を優先する。
- 不明な状態で削除・修復しない。
- 長時間処理・大量処理はOperationとCheckpointで管理する。
- 再試行・Recovery・停止・再開を前提にする。
- 信頼できる情報から再構築できる場合だけ自動修復する。
- Memory本体を正本とし、検索Indexは派生データとして扱う。

---

# 2. R-01〜R-20 決定事項

## R-01 Operation Lifecycle

- Statusは`PENDING`、`PROCESSING`、`UNKNOWN`、`PARTIAL_SUCCESS`、`FAILED`、`SUCCESS`、`CANCELLED`の7種。FAILEDは`TEMPORARY` / `PERMANENT`で分類する。
- State Transition、全Operation論理Attribute、物理Key、Transaction、Checkpoint、Pending / Execution Queue、Idempotency、Cleanupは[database-design.md §49](integrated/database-design.md)を正とする。
- `UNKNOWN`はRecoveryで実際の処理結果を確認して確定し、`PARTIAL_SUCCESS`は未完了Unitだけを再処理する。
- 終端状態は`SUCCESS`、`FAILED(PERMANENT)`、`CANCELLED`。Operation / Historyは終端から90日保持する。
- Operationの自動Retryは最大5回。超過後は自動Retryを停止して手動対応とする。手動Retryは別Counterで記録する。
- Operation作成Transactionは`PENDING`とし、Execution Outboxを作成しない。別の`PENDING → PROCESSING` Transactionで初めてExecution Request / Queue Indexを作る。
- PENDING IndexをMemory Tableへ同時作成し、5分ごとの8-Shard Queryで残存Operationを再開する。PENDINGのCancellationではIndexを同Transactionで削除する。
- Recovery後はRecoveryで確認した最終結果を正しい状態として反映する。

## R-02 Idempotency

- Idempotency Keyの有効期間は90日。
- Keyのスコープはユーザー単位。
- 同じKeyで異なるRequestが送られた場合は拒否する。
- 重要なRequest項目を個別に比較して同一性を判定する。
- Conditional Writeで最初の1件だけを作成する。
- 同一Requestの後続要求には既存Operationを返す。
- OperationとIdempotency KeyはDynamoDB Transactionで同時登録する。
- Response前に障害が発生した場合、同じKeyで既存Operationを取得する。
- DynamoDB TTLとアプリケーション側の期限判定を併用する。
- 対応Operation削除後はKeyの再利用を許可する。
- Generic Operation Bindingは`MEMORY_OPERATION#IDEMPOTENCY#USER#<encodedUserId>#<keyHash>` / `KEY`。Key Hashに`operationType`を含めず、Request Digestには`operationType`と意味のあるRequest項目を含める。
- Raw Keyは保存しない。Memory Mutation IdempotencyおよびConversation Idempotencyとは別Namespaceとする。
- Cleanup完了後はBindingのCleanup完了条件付きUpdateで再利用できる。古いTTL属性を同時に解除し、TTL物理削除を待たない。期限・置換条件はdatabase-design.md §49.4。

## R-03 Distributed Lock

- DynamoDBによるユーザー単位の分散Lockを使用する。
- Lease：60秒。
- Lease更新：20秒間隔。
- Owner IDで所有者を識別する。
- Fencing Tokenを使用する。
- 処理実行・更新時に所有権を検証する。
- Lock取得待機は最大30秒。
- Recoveryを通常処理より優先する。
- Operation作成はLock取得後に行う。
- LockはVersion検証の代替にしない。
- Lockの取得・更新・解放・競合・期限切れはOwner IDとFencing Tokenで保護する。
- Lock Itemは`MEMORY_OPERATION#LOCK#<encodedUserId>` / `STATE`を正本とする。Operation作成・状態遷移・Checkpoint更新のTransaction内でOwner / Fencing Token / Lease / 有効Recovery優先状態を条件検証する。Strong Readのみの事前確認で代替しない。

## R-04 Feature State

ユーザー単位で以下を管理する。

- ACTIVE
- RECOVERING
- DISABLED

決定事項：

- 重大な不整合を検知した場合はMemory機能を停止する。
- RECOVERING中の通常Memory APIはHTTP 503。
- DISABLED中の通常Memory APIはHTTP 423。
- 自動Recoveryは最大5回。
- 上限到達後は手動対応。
- 手動Recoveryの再開権限は管理者のみ。
- 管理者による手動再開時にRecovery試行回数をリセットする。

停止中の扱い：

- Conversation Historyへの保存は許可する。
- DISABLED中も通常会話は継続可能。
- Memory登録・再処理は禁止。
- Automatic Captureは禁止。
- 過去ConversationのMemory再処理は禁止。
- 明示的な「覚えて」はRecovery完了後に再要求してもらう。
- RECOVERING中の明示的なMemory登録要求は受け付けず、完了後に再要求を案内する。

## R-05 Recovery

- Exponential Backoff + Equal Jitter。
- 初期待機時間：5秒。
- 最大待機時間：60秒。
- 恒久障害と判定した場合は自動Retryを停止する。
- Retry回数はRecovery全体で通算する。
- Recovery全体のTimeout：15分。
- Timeout時はUNKNOWNに遷移し、結果を確認して判断する。
- Backend再起動後は保存済み状態を確認し、未完了部分だけ再実行する。
- 全Operationの終端状態とデータ整合性を確認してRecovery完了とする。
- Recovery失敗時はFeature StateをDISABLEDにする。
- PENDING Operationの再発見はR-01 Pending Index Pollerに委譲する。Recoveryは通常処理より優先し、Worker停止後の処理結果はCheckpointとAuthoritative Stateから確認する。

## R-06 Task Cancellation

- 実行開始前、および安全に停止できる実行中処理をキャンセル可能とする。
- キャンセル要求を記録し、安全な処理境界で停止する。
- CANCELLEDを独立した終端状態とする。
- 一部処理完了時はPARTIAL_SUCCESSとしてRecoveryで整合性を確認する。
- CANCELLEDの再実行は禁止。必要な場合は新しいOperationを作成する。
- Operation作成者と管理者にキャンセル要求権限を与える。
- キャンセル要求と正常完了が競合した場合、DynamoDB Conditional Writeで先に確定した状態を優先する。
- キャンセル要求に有効期限は設けない。
- 60秒で停止確認できない場合はUNKNOWNとし、強制中断せずRecoveryで結果を確認する。
- Recovery中のキャンセル要求は拒否する。
- 重複要求には既存のキャンセル要求状態を返す。
- 要求・拒否理由・Timeout・状態遷移を含む全履歴を記録する。
- `PENDING → CANCELLED`ではPending Indexを状態更新・History追加と同一Transactionで削除する。

## R-07 Relation Consistency

- 原則Transactionで更新する。
- Transaction上限を超える場合はOperationとRecoveryで補完する。
- Relationを一定件数ごとに分割し、複数の小さなTransactionで更新する。
- Relationの一意性保証とOperation単位の更新済み記録を併用する。
- 片側Relationの不整合は、正当性を確認できる場合だけ不足側を修復する。
- 条件付き書き込み・Version検証によるOptimistic Lockingを採用する。
- 競合時はRetryし、上限超過時はOperation失敗後にRecoveryする。
- Relation削除は分割削除、論理削除、非同期物理削除を組み合わせる。
- 論理削除済みRelationは通常参照から除外する。
- Recovery・監査処理では専用経路で参照可能とする。
- 論理削除と通常参照除外をもってOperation完了とする。
- 物理削除は別Cleanupで管理する。
- Relation新規作成時はMemoryのACTIVE状態を検証する。
- 孤立Relationを24時間ごとの定期整合性検査で検出する。
- 自動修復・削除は正当性を確認できる場合のみ実施する。
- ユーザー単位・ページングで検査する。
- Checkpointを保存し、Backend再起動後は再検証して続行する。
- 候補抽出は通常Read、最終確認はStrongly Consistent Read。
- チェック結果・不整合・修復結果は90日保持する。
- 自動修復できなかった不整合を管理者へ通知する。
- 変更前後・競合・Retry・Recovery修復履歴を記録する。

## R-08 Recovery Verification

- 修復対象と直接関連するデータを検証する。
- DynamoDBから再読み込みし、業務ルールに基づいて検証する。
- 最大5回まで再修復・再検証する。
- 上限超過後はDISABLEDへ遷移する。
- Strongly Consistent Readを使用する。
- 修復前後の差分・検証結果・Retry履歴・実行者を保存する。
- 不整合の種類に応じて自動修復と手動対応を分ける。
- Recovery OperationとFeature StateをTransactionで同時更新する。
- 競合時は最新状態を読み直して再検証する。
- 証跡はDynamoDBアイテムとして保存し、アプリケーション側で更新・削除を禁止する。
- 証跡保存が成功するまでACTIVEへ戻さない。
- 証跡は90日保持する。

## R-09 Audit Capacity

- DynamoDB On-Demandを採用する。
- Audit PartitionはユーザーID＋月単位。

```text
PK: USER#<userId>#AUDIT#<yyyyMM>
SK: <timestamp>#<auditId>
````

- Auditの重要度に応じて業務処理の継続可否を分ける。
- 重要Auditは状態変更・整合性・Security関連とする。
- 重要AuditにはTransactional Outboxを採用する。
- 業務データとAudit Outboxを同一DynamoDB Transactionで保存する。
- DynamoDB Streamsを通常経路、定期Pollingを補完経路とする。
- Event IDとOutbox状態で重複を検出する。Event Putは完全PK/SKの未使用を条件とし、同一Event ID・異なるキーの全体一意性はこの条件だけでは保証しない。
- Outbox Retryは最大5回。
- 5回目のRetryが確定して失敗した場合はFAILEDとして保持し、管理者通知・手動再処理を行う。5枠消費後に結果不明または未配送の場合は失敗と断定せず、保留・照合して管理者対応とする。
- 成功済みOutboxは7日保持。
- FAILED Outboxは管理者解決まで削除しない。
- Outboxは固定Shardに分散する。
- 初期Shard数：8。
- `shardId = hash(eventId) % 8`
- Polling：5分間隔。
- 1 Worker・1 Polling・1 Shardあたり評価最大100件。COMPLETED / FAILED / Sequence待ち / 保留も含め、取得・評価・Claim・配送完了は別々に計測する。
- 最大4 Shard並列はWorkerインスタンス単位であり、複数Worker全体の制限ではない。
- Audit専用Shard Lockは使用しない。Outbox Itemの条件付きClaimと`claimEpoch`でFencingする。
- Audit Event / Outboxの最大サイズ：64KB。
- 64KB超過時に切り捨てない。
- 64KB超過は関連業務処理の失敗とする。
- S3保存等の代替方式は採用しない。
- Throttling等はAudit専用のExponential Backoff + Equal Jitterで初回配送を除き最大5回Retryする。指数上限は初回5秒、最大60秒とし、待機は上限の半分以上・上限未満から選ぶ。`nextRetryAt`は確定失敗時刻と待機時間から算出し、Clockと乱数源は注入可能とする。Polling経路では実際のRetry開始は次の5分Polling以降となる。
- Mutable Sequence Counter / Audit Outbox / Delivery CursorはAudit Coordination Table、Audit Eventは専用Append-only Audit Event Tableに配置する。Key MapとTransaction境界は横断設計③およびdatabase-design.md §49.9を正とする。
- Conversation業務TransactionはConversation + Audit Coordination、Memory業務TransactionはMemory + Audit Coordinationとし、ConversationとMemoryの業務Itemを同一Transactionへ含めない。

## R-10 Audit Gap

- Outbox状態とユーザー単位Sequenceで欠落を検出する。
- Sequence Counter更新とOutbox保存を同一Transactionで実施する。
- 登録時の即時検知と24時間ごとの全体検査を行う。
- Outboxまたは信頼できる記録から再構築できる場合だけ自動修復する。
- 推測によるイベント生成は禁止。
- 欠落検知・原因調査・修復・検証をすべて記録する。
- Outbox状態を確認してから欠落を確定する。
- Checkpointと対象データ再確認後に再開する。
- ユーザー＋月単位で分割し、ページング検証する。
- 通常確認はEventually Consistent、最終確認はStrongly Consistent。
- 重大度はCRITICAL / WARNING / INFO。
- 重要ログ欠落、監査基盤の完全性を保証できない場合はCRITICAL。
- 大量欠落・長時間未解決・自動修復失敗・管理者対応必要はWARNING。
- 一時遅延・自動修復成功・誤検知等はINFO。
- 修復後の現在重大度はINFOにし、過去の重大度履歴は保持する。
- FAILED Outboxは同一Event ID / Sequenceで管理者解決・再配送し、Sequenceを飛ばさない。Delivery Cursorは直前Sequenceとの一致時のみ進行する。
- 欠落検知・調査・修復履歴は90日保持する。
- 未解決記録は解決まで保持する。
- CRITICAL時は影響範囲に応じてMemoryを停止する。
- Audit復旧・整合性検証後、管理者がACTIVEへ戻す。

## R-11 Audit Monitoring

**Phase 2範囲：** 高度なMetric収集、統計的異常検知、Dashboard、監視設定管理は後続Phase。Audit完全性の最低限と、重大な異常時の安全停止・R-13通知はPhase 2で維持する。

- Outbox/Audit整合性、DynamoDBエラー率、Throttling、Latency、リソース状況を監視する。
- 監視メトリクスは1分間隔で収集する。
- 重大イベントは即時記録する。
- メトリクス・異常履歴はDynamoDBに保存する。
- CloudWatchは必須構成に含めない。
- 1分ごとの平均・最大・最小・件数・エラー率・処理時間を保存する。
- メトリクスは90日保持する。
- 固定閾値を初期中心とし、データ蓄積後に統計的検知を有効化する。
- 設定ファイルを初期値とし、DynamoDBで上書き管理する。
- 設定変更履歴、範囲外設定拒否、Backend再起動なしの反映を可能にする。
- CRITICALは1回の超過でも即時判定。
- WARNINGは3回連続超過。
- INFOは記録のみ。
- 通知失敗は最大5回Retryし、未通知状態で保持する。
- 異常の状態変化時のみ通知する。
- 解消閾値を別に設定し、3回連続で満たしたら解消する。
- 3回連続欠損で監視異常と判定する。
- 監視異常の重大度・影響範囲に応じてMemoryを停止する。
- 3回連続正常取得＋整合性検証で監視復旧とする。
- Memory停止時は管理者手動復帰を維持する。
- 分散Lockと実行時刻単位の重複防止を使用する。
- 前回処理中なら次回をスキップする。
- 失敗したメトリクス保存は最大5回Retryし、未保存データを保持する。

## R-12 Operation Cleanup

**Phase 2範囲：** CleanupはPhase 2で扱うOperation、History、Binding、Memory、Relation、Preference、KW_V1関連データに限定する。未解決Operation/Recovery/Hold/Restore依存を削除しない保護条件、Fencing、Checkpoint、再開・削除後検証は維持する。将来Data Typeは本Phaseの対象へ先行追加しない。

R-12のOperation／History等のRetention Cleanup契約（終端後90日を含む）は維持し、MEMORY_EXPORTのArchive／専用DEK Cleanupを含めない。Export Artifact CleanupはOperationの終端化・Retentionと独立した処理、Job保持およびDue管理を持つ。R-12のJob／Checkpoint構造、Owner／Epoch／Lease／Fencing、Recoveryの基本パターンは再利用候補とするが、既存Job構造をExportへそのまま適用できるかは未確定である。Export専用Due管理のキー構造、Cleanup Retry間隔・上限も未確定とし、R-12の値を流用しない。

- DynamoDB TTL＋定期Cleanupを併用する。
- 終端状態・完了日時・関連データ整合性を確認して削除する。
- 論理削除後に分割物理削除する。
- 実行間隔：24時間。
- 1回最大500件。
- 論理削除＋Conditional Writeで競合制御する。
- 削除済みデータを再確認し、未完了部分だけ再開する。
- 最大5回自動Retry。失敗時は管理者通知。
- 開始・終了・対象ID・削除件数・失敗・Retry・Skip理由をAudit記録する。
- Audit記録は90日保持。未解決失敗は解決まで保持する。
- ユーザー単位分散Lock＋対象範囲別Checkpoint＋Fencing Tokenを使用する。
- 古いデータを優先し、蓄積量に応じ処理速度を調整する。
- 物理削除直前にTTL期限・終端状態・Version・関連削除状況をStrongly Consistent Readで確認する。
- Cleanup後に残存・孤立・件数を検証する。
- 通常処理を優先し、負荷に応じCleanup速度を調整・一時停止する。
- 管理者による停止・再開と危険検知時の自動停止を行う。
- 1回最大15分。安全な境界で停止・Checkpoint保存し、次回再開する。
- Operation / History / Checkpoint / Execution関連ItemにTTLを先行設定しない。Cleanupは90日経過・終端状態・Version・保護 / 依存条件を再検証し、最大500 Item / runで分割する。Operation削除とIdempotency BindingのCleanup完了化を最終Transactionで行う。
- Idempotency BindingのTTLはCleanup完了後にだけ設定する。TTL物理削除前でもCleanup完了を条件にKeyを置換できる。詳細Key / Cursor / Transactionはdatabase-design.md §49.10。
- 保護対象を設けず、90日経過後は削除する。ただし未解決・保護条件は横断設計⑥に従う。
- 件数照合、削除残存なし、関連整合性、Audit保存を完了条件とする。

## R-13 Recovery Notification

**Phase 2必須。** Notification Outbox / Workerを実装し、WorkerはBackend内で実行する。通知対象、Severity、Recipient別状態、Recovery ID + Event IDによる重複排除、最大5回Retry、未送信・未解決状態の保持、Pending / Stale検査、Transactional Outbox、Claim / Lease / Fencingを含む既存要件を維持する。具体的な通知チャネルは別途設計する。

- 通知対象はRecovery内容・重大度で決定する。
- 通常の自動Recoveryは管理者向け。
- ユーザー操作が必要、またはDISABLED遷移時はユーザーにも通知する。
- 軽微な内部修復は記録のみ。
- Recovery開始・重大状態変更・終了時に通知する。通常Retryごとは通知しない。
- 状態・対象Operation・影響範囲・原因・対応状況・次のActionを通知する。
- 管理者向けとユーザー向けで情報を分離する。
- 内部エラーやStack Traceを通常通知に含めない。
- SeverityはINFO / WARNING / CRITICAL。
- Recovery ID＋状態変更Event IDで重複排除する。
- 通知先ごとに状態を独立管理する。
- 最大5回Retry。失敗時は未通知状態で保持し、管理者が再送可能。
- 発生順を記録しつつ、重大度の高い通知を優先する。
- 通知イベントは24時間以内に送信する。
- 24時間超過後はCRITICALのみ自動再送を継続し、管理者にも通知する。
- WARNING / INFOは自動再送を停止し、未通知保持する。
- 通知履歴は90日保持。未解決未通知イベントは解決まで保持する。
- 通知専用DynamoDBテーブル＋Auditテーブルに保存し、Event IDで関連付ける。
- PENDING / SENDING / SENT / FAILEDに加え、Retry待ち・期限超過・手動対応待ちを管理する。
- Recovery状態変更とOutboxイベント作成を同一Transactionで行う。
- Streams＋Pollingを利用し、Notification WorkerはBackend内で実行する。Backendと独立したプロセス・Runtimeへの分離はR-14の後続Phase範囲とする。
- Conditional Claim＋Lease＋Fencing Tokenで競合制御する。
- 宛先側Idempotency Keyを利用する。未対応の場合は内部Event IDで重複排除する。
- Exponential Backoff + Jitter、最大5回Retry。
- エラーコードで一時・恒久障害を分類する。判定不能は一時的扱い。
- 恒久障害は自動RetryせずFAILED保持、管理者対応とする。
- 未完了・長時間滞留イベントを定期確認し、送信先結果と照合する。

## R-14 Runtime Isolation

**Phase 2範囲：** Backendからの独立プロセス化・Worker単位のResource Isolationは後続Phase。Backend内Workerの永続状態、Lease/Fencing、Checkpoint、Backend再起動後の結果照合・安全な再開はR-01/R-05のPhase 2要件として残す。

- WorkerはBackendと別プロセスに分離する。
- Workerごとに独立停止・再起動可能とする。
- 再起動回数に上限を設ける。
- CPU・Memory・Concurrency・Queue Sizeに上限を設ける。
- Checkpointから再開し、状態・所有権・整合性を検証してから処理する。
- DynamoDBを介した非同期通信を採用する。
- Worker種別ごとに固定優先度を設定する。
- WorkerごとにTimeoutを設定し、事前警告・安全停止・状態保存を行う。
- 開始・終了・状態遷移・Retry・Checkpointを記録する。
- Heartbeatに加えてDynamoDB接続・処理Queue状態を確認する。
- Schema Versionを付与し、互換性検証済みBackend/Workerの組み合わせだけ稼働させる。
- 更新時は新規受付停止、安全停止、Checkpoint保存、旧Worker停止確認後に新Workerを起動する。
- Workerごとに最小権限を適用し、実行時に対象・ユーザー範囲を検証する。
- Circuit Breakerを導入する。
- 再起動上限到達後は管理者承認を必須とする。

## R-15 Memory停止中のManagement UI

- Memory停止中もRecovery・再開・Audit確認などの管理機能を利用可能とする。
- 停止中の通常Memoryデータ変更は禁止。
- 操作ごとの権限分離・重要操作の再認証・理由入力・Auditを必須とする。
- Operation指定、Recovery開始・停止、Retry、Checkpoint再開、結果確認を可能にする。
- 安全制御の迂回は禁止。
- ユーザー単位・複数ユーザー・全ユーザー一括操作を可能にする。
- 一括操作前に対象・影響範囲を確認する。
- 通常は必要最小限の閲覧とする。
- 例外的な全データ閲覧には明示許可・再認証・理由・対象・内容のAuditを要求する。
- Recovery・Audit・Worker履歴を横断検索できるようにする。既存記録を参照し、重複保存しない。
- 状態変更イベント即時更新＋定期取得を併用する。
- Management UIはAliceのローカル環境からのみアクセス可能。
- Retry可能な操作はUIから再試行できるが、Operation重複・実行状態を先に確認する。
- CLIによる代替管理操作を許可する。UIと同じ認証・権限・Audit制御を適用する。
- 通常はマスキングする。解除時は再認証・理由・Auditを必須とする。
- 危険度に応じて確認方法を変え、重要操作は対象名再入力等を要求する。
- 自動ログアウト、重要操作時再認証、Session期限、同時ログイン数、強制失効を管理する。
- 操作時に最新データとVersionを検証する。
- 競合時は内容を表示し、確認後に再操作する。
- 取り消し可能ならUndo、不可なら補正操作を用意する。
- Backend側でCursor Pagination・検索・絞り込みを処理する。
- Export対象を指定可能とする。権限・マスキング・理由・Audit必須。
- Export形式はJSONとCSV。
- Management UI操作・閲覧履歴は90日保持する。

## R-16 Memory Preferences

- Preferenceは個別項目単位で管理する。
- 変更前後の値・変更日時・理由・変更元を記録する。
- User / Alice / Adminごとに権限と変更可能範囲を分離する。
- 明示的なユーザー発言は自動更新可能。
- 会話からの推定はユーザー承認後に更新する。
- 自動解決可能な矛盾は解決し、判断不能なものだけユーザーへ確認する。
- 一定期間経過したPreferenceは再確認対象として管理する。自動削除・無効化しない。
- 再確認対象Preferenceを利用するときにユーザーへ確認し、回答を反映する。
- Preferenceは論理削除後、一定期間後に物理削除する。
- Relation・検索Index・Cacheも追跡して削除する。
- 削除理由・削除元に応じて再登録可否を管理する。
- 再登録時はユーザー承認を必須とする。
- PreferenceはMemory本体とは独立してBackupする。
- 質問の意図・関連度に応じて取得し、有効性・矛盾・再確認状態を評価する。
- 明示的Preferenceを優先する。
- 推定Preferenceより現在のユーザー発言を優先する。
- Preference専用Context Blockに確度・情報源・有効性を含める。
- Token Budgetに応じて優先順位を付ける。
- 関連度・確度・重要度でToken Budgetから除外し、除外履歴を記録して必要時に再取得可能にする。
- Preference更新時に関連Cacheを削除し、Context Versionを管理する。
- 生成中の更新競合を検知し、必要なら再取得・再生成する。
- 外部送信済みRequestは強制差し替えしない。
- Version番号によるOptimistic Lockingを行う。
- 未解決競合はユーザーに確認する。
- 再確認期間はPreferenceの分類・性質ごとに設定可能とする。
- 無回答の場合は一定期間再質問を抑制し、既存Preferenceを維持して未確認状態を記録する。
- Restore時はPreference単位でVersion・更新日時を比較する。
- 通常変更履歴は90日、削除・復元・権限変更など重要履歴は長期保持する。

## R-17 Backup Export / Restore

Phase 2のBackup範囲は手動の暗号化Memory Backup / Restoreのみとする。自動Backup、Cloud Backup、NASへの自動二重保存、複数端末同期、Conversation History Backupは後続Phaseへ移す。手動操作に必要な暗号化、Archive検証、権限制御、Restore安全性と失敗時保護は維持する。日次・月次の自動生成、世代管理、定期検証等の自動運用は後続Phaseに適用する。保存先選択等の未決事項を独断で補わない。

R-17側の決定：

**Q1-A適用：** 手動Archiveはローカルに保存し、ユーザーが外部保管先へ保管する。システムによる自動Cloud保存・NAS等への自動複製は後続Phaseとする。外部保管先の具体仕様は推測で定めない。

- Backup対象：Memory本体、Relation、Preference、KW_V1 Index、Index Spec Version。
- Application-managed Logical Snapshotを採用する。
- DynamoDB PITR / Exportではなく、DynamoDB Local対応を優先する。
- 短時間の書き込み境界＋Change Historyで一貫性を確保する。
- Snapshot基準Version / Sequenceを記録し、その後の変更をChange Logで補完する。
- Change LogはMemory変更と同一DynamoDB Transactionで保存する。
- Change ID、対象ID、Type、Version、Sequence、Data、Timestampを記録する。
- Change Logは対応Backup GenerationがRestorableと検証されるまで保持する。
- Snapshot / Differential / Manifestを分離する。
- DifferentialはINSERT / UPDATE / DELETE、対象ID、Before/After Version、Sequence、変更Data、Timestampを保持する。
- Snapshot / Differential / Manifestの形式は手動Backupにも適用する。
- 日次Full Snapshot、月次Generation、日次実行、日次30世代・月次12世代保持は自動Backup導入後の運用要件とする。
- Local Disk＋External Storageへの自動二重保存、LocalからExternalへの非同期Copy、個別状態管理は後続Phaseへ移す。手動Export後の保存先・利用者による保管方法は関連API/UI契約に従い、未決事項を推測で固定しない。
- Dual Saveの両Checksum検証、NAS/Filesystem Mountを含む初期External TargetおよびStorage Interfaceは後続Phaseの設計資産として保持する。
- Temp Fileへ書き込み、Size / Checksum検証後にAtomic Renameする。
- AES-256-GCMで暗号化する。
- Master Key（KEK）＋GenerationごとのDEKを使用する。
- ManifestにWrapped DEK / Key Versionを保存する。
- Key Storeは独立Componentとし、OS非依存・将来KMS移行可能とする。
- Offline Recovery Key Backupを別媒体・別場所に保管する。
- Recovery Passphraseは管理者設定。Passphrase自体は保存しない。
- KDFはArgon2id。Random Salt・Version・Parameterを管理する。
- Master Key Rotationは90日ごと＋緊急Rotation。
- RotationはDEK Rewrapで行い、旧Keyは移行・検証完了まで保持する。
- 手動Exportで返却する完成ArchiveはDecrypt / Read / Structure / Consistency / Manifestを検証する。Local/External二重保存後検証、定期検証および全Backupの24時間ごとの検証は自動二重保存/自動Backup導入後に適用する。Restore前のArchive検証はPhase 2で必須。Restore Testは含めない。
- Retry最大5回。恒久エラーは停止し、FAILEDを保持して管理者対応。
- Dual Local+External Saveの成功時刻に基づく書き込み停止、管理者による猶予期間変更は自動二重保存導入後の運用要件として後続Phaseへ移す。
- RetentionとRestorability / Dependencyを検証してから削除する。
- 未解決Backup / Restore Generationは削除しない。
- Restoreはユーザー単位が基本。Data Type単位の部分Restoreも可能だが、依存データが必要なら含めるか拒否する。
- Restoreは一時領域に展開し、事前Backup・検証後に切り替える。
- Restore中は対象ユーザーのMemory Read / Search / Updateを停止する。Conversation Historyと他ユーザーは継続する。
- Checkpointから再開するが、状態・Version・所有権・Fencing・Integrityを再検証する。
- Auto Rollbackを行う。失敗時は現行データを維持する。
- Restore対象と関連データを検証する。最終確認はStrongly Consistent Read。
- Adminのみ実行可能。再認証・理由・対象User / Generation / Data Type・最終確認・Audit必須。
- Restore前に現行状態を手動暗号化Backupとして取得し、検証してからRestoreを開始する。自動Local / External二重保存は後続Phase。
- Generation Version Pointer方式を使用する。
- Active Generationをユーザー単位でConditional Updateする。
- 通常検索はActive Generationのみ参照する。
- 旧GenerationはRollback用に保持し、成功後90日保持する。未解決なら延長する。
- Backup / Restoreは独立Operation Lifecycleで管理する。

### R-17 / Export・Import運用の追加決定

- Export受付は`POST /api/v1/memory-backups/export`、Generic Operation Bindingの必須Idempotency-Keyを用いた`202 Accepted`とする。同一Key / Requestは既存Operationへ収束し、異なるRequestは409とする。Export Reservationは同じOperation IDを参照し、別Operationを作成しない。
- Operation内部状態`PROCESSING`をAPI上`RUNNING`と表示する。Archive生成後も`PROCESSING`を維持する。
- Download Session方式CではBackendの転送正常終了とFlutterの完了通知を個別に記録し、両方の成功後だけSUCCESSとする。
- ダウンロード中断はFAILEDとし、再開不可とする。再取得は新しいOperationを作成し、Export全体を再実行する。
- Export対象Snapshotの取得Timeoutは30秒とする。
- Export JSONはBackend管理の一時領域に暗号化して保存し、完了・失敗・期限切れ時に削除する。
- BackupのKEK / DEK基盤を再利用し、Exportごとに専用DEKを発行する。Exportデータ削除と同時に当該DEKを破棄する。
- Import検証では可能な限り複数のエラーを集約して返す。エラー時はOperationをFAILEDとし、Staging Generationを破棄する。部分Importは行わない。

## R-18 Explicit Re-registration UX

- 再登録時にMemory内容・再登録理由・削除理由・過去の変更履歴を表示する。
- 承認は1件だけに適用する。
- 承認期限は設けない。承認時のMemory Versionが変わるまで有効。
- 未完了Requestがあれば既存Requestと承認状態を返す。
- 完了済みなら既存結果を返す。
- 再登録不可の理由・代替手段・再登録可能条件を提示する。
- 新しいMemory IDを発行する。
- 旧Memoryとの履歴上の関連付けを保持する。
- 旧Relationの正当性を確認して再作成する。
- Recovery Verificationで検証する。
- Memory・Relation・検索Indexの整合性検証完了後に検索対象へ戻す。
- 要求・承認・ID・Relation・Index・検証結果・拒否・競合・Retry・失敗・Recovery履歴をAudit記録する。
- Checkpointから未完了部分を再開し、処理済み部分を再検証する。
- R-16の矛盾解決ルールを適用する。
- 完了・一部成功・失敗・注意事項を個別に通知する。
- ユーザー本人が要求・承認し、Aliceが再登録する。
- Version検証と最新状態の再評価を行う。
- 自動解決できない競合は中止してユーザーに再確認する。
- Retry最大5回。承認状態・Checkpointを保持して通知する。
- 削除後90日間は再登録可能。
- 90日経過後は旧Memoryを復元せず、削除履歴を参考に新規作成する。
- 新旧Memoryの履歴関連付けは保持する。
- Recovery Verification・Audit保存まで完了した場合のみ正常完了とする。

## R-19 Recovery中の会話

**Phase 2範囲：** Recovery専用の一時領域、会話Merge、専用UIは後続Phaseへ移す。R-04/R-05に定める通常Conversationの継続、Memoryの安全停止、Recovery後の再要求案内は維持する。Conversation History BackupはPhase 2対象外。

- Recovery中も会話を継続する。
- Recovery状態をユーザーへ通知する。
- Memory関連要求を記録し、Recovery完了後に再要求を案内する。
- Recovery開始前に取得したMemory Contextは、整合性確認できた場合のみ利用する。
- Recovery中の会話履歴をMemory候補として再評価し、ユーザー承認後に登録する。
- Recovery中に明示された「覚えて」は完了後に再要求する。
- 生成中のMemory Contextを再検証し、検証できない場合は生成を中断し、安全なContextで再生成する。
- Recovery中の会話を一時領域に分離し、Recovery State・Operation IDと関連付ける。
- 通常Conversation Historyへの統合成功後に一時領域データを削除する。
- 統合失敗時は削除せず、Retry・Recovery対象として保持する。
- 最大5回自動Retry。保存失敗した会話データは一時領域に保持する。
- 非同期Workerで統合前後の整合性を検証する。
- ユーザー単位で会話件数・総容量に上限を設ける。上限前に警告し、超過時は新規保存を制限する。
- 会話データ自体を暗号化する。
- 鍵の分離管理・Rotation・復旧手順を整備する。
- 通常アクセスはユーザー本人とAliceの会話処理に必要な範囲に限定する。
- Admin閲覧は明示許可・再認証・理由入力を要求する。
- 管理者アクセス対象・閲覧内容・実行者をAudit記録する。
- Recovery中の会話データは一時領域に保持し、統合・検証・削除の既存契約を維持する。通常Conversation History BackupはPhase 2対象外とし、一時領域の保持・統合を通常履歴Backupの実装と混同しない。
- Recovery解決まで既存データを保持する。
- 容量上限に達した場合は新規保存を制限し、既存データは削除しない。
- 削除・訂正要求は即時隔離し、Recovery完了後に適用・検証する。
- Message ID・Conversation ID・順序番号・内容Hashで重複検出する。
- 統合済みCheckpointで再実行時の重複を防ぐ。
- 発生日時・順序番号で統合し、通常会話との競合を検出・再検証して確定する。
- 既存履歴とRecovery中会話を統合検索し、整合性・アクセス権限を検証できたデータだけ参照する。
- 保存・統合進捗、失敗、削除・訂正要求、容量制限などを表示する。
- 削除・訂正反映、重複・欠落、順序・件数・Checkpoint・Backup状態、Audit保存を確認して完了とする。
- これらが完了するまで一時領域を削除しない。

## R-20 API Error Contract

すべてのAPIエラーで共通形式を使用する。

```
{
  "code": "DOMAIN_CATEGORY_NUMBER",
  "message": "localized message",
  "requestId": "request identifier",
  "timestamp": "error timestamp",
  "details": {},
  "retryable": false
}
```

決定事項：

- Backend全体でError Code Registryを一元管理する。
- Error Code形式は`DOMAIN_CATEGORY_NUMBER`。
- 例：`MEMORY_VALIDATION_4001`
- Error CodeとHTTP Statusの対応を中央管理する。
- Error CodeのVersion・非推奨・廃止を管理する。
- Admin向け詳細情報は通常Responseから分離し、権限に応じて開示する。
- Stack Trace等の内部情報を一般ユーザーへ返さない。
- `retryable`は一時/恒久障害、Operation状態、Idempotency、Retry上限、Recovery状態を考慮してBackendが実行時判定する。
- Validation ErrorはField単位。Nested Inputに対応する。
- Error LogにUser ID、Correlation ID、Retry履歴を含め、機密情報をマスキングする。
- API Error Logと重要Audit Eventを分離する。
- Severity：INFO / WARNING / ERROR / CRITICAL。
- Client表示はError、操作Context、権限、Recovery状態に応じて変更する。
- ClientにはError CodeとLocalization Parameterを返す。
- 初期対応言語は日本語・英語を想定する。
- Backend側のLocalization済みMessageをFallbackとして利用する。
- Correlation IDでAPI、Operation、Worker、Recovery、Notificationを横断追跡する。
- Retry推奨待機時間とHTTP `Retry-After`に対応する。
- Retry時は状態・権限・Versionを再検証する。
- すべてのAPI Errorを重要Audit Eventとするわけではない。
- Error Stormは集約・重複抑制し、重要記録を保護する。
- R-11 Monitoringを再利用する。
- 通常Errorは90日、重大Errorは長期保持、未解決・調査中は解決まで保持する。
- 後方互換性、Deprecation、Migration Noticeを管理する。
- Unknown Error Codeは安全に処理し、Backendへ記録・報告する。

# 3. 横断設計① State Management

## 3.1 状態ドメイン

以下を独立管理する。

1. Operation State
2. Feature State
3. Recovery State
4. Worker State

## 3.2 Authority

- Backendが状態遷移の正当性を中央管理し、最終確定する。
- Workerは状態変更を直接確定しない。
- WorkerはBackendへ変更要求・処理結果を報告する。
- BackendはVersion、Owner、Fencing Token、遷移合法性を検証する。
- 状態管理責務を単一の巨大なクラスに集約しない。
- Operation / State History / Checkpointの物理契約とPENDING再開はdatabase-design.md §49に従う。WorkerはOperation状態を直接確定せず、BackendがVersion / 遷移 / Lock Fenceを検証して確定する。

## 3.3 原子性・履歴

- 関連状態は可能な限り単一DynamoDB Transactionで更新する。
- Transaction上限超過時は段階的状態遷移＋Checkpoint。
- Current StateとState Historyを別管理する。
- State HistoryとAudit Eventは別責務。
- 状態変更とState History保存は同一Transaction。
- 重要イベントだけAudit Outboxへ記録する。
- Worker実行が必要ならExecution Outboxも必要に応じ同一Transactionへ含める。
- Operation作成ではPENDING Indexを作り、Execution Outboxは作らない。PENDING → PROCESSING TransactionでOperation、History、Pending Index削除、Execution Request / Queue Index、Worker State REQUESTEDを確定する。
- Operation / History / CheckpointはMemory Table。同一Operation Partitionに配置し、State HistoryはAppend-only。

## 3.4 競合・遷移

- Version、Conditional Write、Fencing Tokenを使用する。
- 古いVersion・古いFencing Tokenによる更新を拒否する。
- 不正な状態遷移をBackendで拒否する。
- 要求者・理由・対象・現在状態を記録する。
- 状態遷移グラフはBackendコード内に固定する。
- 実行時に自由変更できる設定にしない。
- 状態遷移の自動テストを実装する。
- Operation Versionは状態遷移、Checkpoint Versionは対象Checkpoint Item、Fencing TokenはLock Itemの所有権を検証する。Version役割を混同しない。

## 3.5 OutboxとWorker

- 状態変更を先にTransactionで確定する。
- 外部処理・Worker実行はCommit後に非同期実行する。
- Worker起動要求の正本はOutboxとする。
- Outbox未処理要求は再配信可能にする。
- 起動要求状態とWorker実行状態を分離する。
- REQUESTEDとRUNNINGを別状態にする。
- OutboxはAt-Least-Once配信。
- Conditional Claim、Lease、Fencing Token、Idempotencyで重複実行を防ぐ。
- Execution Queue Claim / Lease / Delivery RetryはWorker State `REQUESTED` / `RUNNING`およびOperation自動Retry / Recovery Retryと別管理する。共通Key / Transactionはdatabase-design.md §49.7を正とする。

# 4. 横断設計② DynamoDB Consistency Model

## 4.1 Transaction

- 原子性が必要な最小単位だけTransactionにする。
- 大規模・長時間処理はOperationとRecoveryで分割する。
- 固定件数チャンクを基本とする。
- DynamoDBのハードリミット超過時は安全性優先で再分割する。
- Relation標準チャンクサイズは50件。
- Transaction全体は100 Items・4MB以内を考慮する。

## 4.2 公開制御

- 全チャンク完了まで通常参照から除外する。
- Recovery/Adminには専用参照経路を設ける。
- 検索・会話・通常Relation参照すべてに公開制御を適用する。
- 全チャンク完了だけでは公開しない。
- 整合性検証・最終確定後に通常参照へ公開する。

## 4.3 Checkpointと冪等性

- 各Transaction成功直後にCheckpointを保存する。
- 可能な限りデータ更新とCheckpoint更新を同一Transactionに含める。
- Operation ID、Chunk ID、Target Version、Conditional Writeで重複適用を防ぐ。
- Chunkのデータ更新・完了記録・Checkpoint更新を同一Transactionで確定する。
- Operation Version変化時にCheckpoint全体を再書込しない。Checkpoint VersionとLock Fencingを対象Itemごとに検証する。完了Unitは再実行せず、開始済みUnitは外部副作用を照合してから再開する。
- 完了済みChunkを再実行しても二重適用しない。

## 4.4 Version競合

- 競合時は最新状態を再取得する。
- Operationが有効か再評価する。
- 有効な場合だけRetryする。
- 有効でなければRecoveryまたは管理者対応へ移行する。

## 4.5 Transaction Error分類

| 分類                  | 方針                           |
| ------------------- | ---------------------------- |
| Version不一致          | 再取得・再評価                      |
| Conditional Failure | 状態・権限・所有権再検証                 |
| Concurrent Conflict | Backoff後に再取得・再評価             |
| Throttling          | Exponential Backoff + Jitter |
| 一時Service Error     | Exponential Backoff + Jitter |
| Hard Limit超過        | 分割または処理失敗                    |
| 恒久エラー               | 処理失敗                         |
| 未知エラー               | 安全側に処理し、Recovery要否を評価        |

## 4.6 Operation完了

以下をすべて満たすこと。

- 全Chunk完了
- 件数整合性
- 重複なし
- 欠落なし
- Relation整合性
- 必要なRecovery Verification完了

最終Transactionでは対象Version、Verification Evidence、Worker所有権、Fencing Token、更新中フラグを確認し、Operation成功、State History、更新中フラグ解除、通常参照への公開を原子的に確定する。

## 4.7 Read Consistency

Eventually Consistent Read：

- 通常Memory Search候補取得
- 通常Relation参照

Strongly Consistent Read：

- Operation状態
- Feature State
- Recovery Verification
- 最終権限確認
- 更新後の最終整合性検証

GSIはStrongly Consistent Readに対応しない。最終確認にはBase Tableを使用する。

## 4.8 MemoryとIndex

- Memory本体を正本とする。
- MemoryとKW_V1 Indexは可能な限り同一Transactionで更新する。
- 大規模Index更新はOperation・Checkpoint・Recoveryで管理する。
- Index更新・検証完了まで検索対象に公開しない。
- Memory単位でINDEX_UPDATING / VERIFICATION / ACTIVEを管理する。
- 通常検索はACTIVEのみ対象とする。
- KW_V1 IndexはMemory本体から再計算し、差分だけ修復する。
- Memory Version、Index Spec Version、Operation ID、Fencing Tokenを検証する。
- Missing / Extra / Duplicate Posting、不要Term Digest、Term Kind / Weight不整合を検出する。
- 更新時および24時間ごとに整合性検査する。
- 修復直前にVersionを再検証する。
- 検査開始後に変更されていた場合は古い結果を破棄し、最新状態を再検査する。
- 不整合解消・再検証成功・Checkpoint保存・Audit保存まで完了としない。

## 4.9 削除参照

- Memory / Relation / Preferenceは論理削除後に物理削除。
- Operationは終端状態・保持期間を確認して削除。
- State History / AuditはRetentionと未解決状態を考慮する。
- Outboxは処理状態・解決状態を考慮する。
- BackupはGenerationと復元可能性を確認する。
- 論理削除データは通常検索・通常会話から除外する。
- Recovery / Audit / 再登録 / Adminは専用条件・権限で参照可能とする。

# 5. 横断設計③ Audit / Outbox Model

## 5.1 AuditとOperational Log

- Audit EventとOperational Logを完全に分離する。
- Audit Eventは専用DynamoDB Tableで管理する。
- Audit EventはAppend-Only。
- 通常更新・削除は禁止。
- 物理削除は保持期間経過後の専用Retention Cleanupだけ許可する。
- CleanupもAudit対象とする。

Audit Key：

```
PK: USER#<userId>#AUDIT#<yyyyMM>
SK: <timestamp>#<auditId>
```

可変のUser Sequence Counter / Audit Outbox / Delivery CursorはAudit Coordination Tableに分離する。Audit Event TableはAppend-onlyとし、State Historyや可変Outbox Itemを混在させない。物理KeyとTransactionはdatabase-design.md §49.9を正とする。

## 5.2 Transactional Outbox

- 重要業務データとOutboxを同一Transactionで保存する。
- Outbox登録失敗時は関連業務処理をCommitしない。
- Event IDは業務処理時に生成し、Retry・再配信でも変更しない。
- Audit Event Putは完全PK/SKの未使用を条件とし、既存Eventを上書きしない。同一Event ID・異なるキーの全体一意性はこの条件だけでは保証しない。
- Audit Event Put・Outbox COMPLETED更新・Delivery Cursor更新を同一Transactionで確定する。
- Worker停止後も重複登録しない。

Outbox状態：

- PENDING
- PROCESSING
- COMPLETED
- RETRY_WAIT
- FAILED
- Conditional Claim＋Lease＋Fencing Token＋Heartbeatを使用する。
- 最大5回Retry。
- FAILEDは解決まで削除しない。
- 管理者通知・手動再処理に対応する。
- Audit Outbox配送RetryとExecution Outbox配送Retryは別Counter・別State Itemとし、それぞれ最大5 Retry。Operation automatic/manual RetryおよびRecovery全体Retryも別Counter / 上限 / Failure処理とする。

## 5.3 Event Sequence

- ユーザー単位のStrict Sequence。
- 業務データ更新と同一TransactionでSequence Counter更新とOutbox登録を行う。
- CounterはVersion付きOptimistic Locking。
- 競合時は最新Counter取得後にRetryする。
- 同一ユーザー内のCounter競合は許容する。
- Sequence欠番時は後続イベントの確定処理を停止し、Outbox状態を確認して原因調査・Recoveryする。
- 推測で欠番イベントを生成しない。
- Sequence Counter / Outboxは同一Audit Coordination Table内で更新する。Memory / Conversationの各業務Transactionは自身の業務TableとCoordination Tableのみを含み、ConversationとMemory業務データを一Transactionへ結合しない。
- Delivery Cursorは`lastDeliveredSequence + 1`のEventだけを進行させる。FAILED Eventは管理者解決後に同じEvent ID / Sequenceで再配信し、Gapを飛ばさない。

## 5.4 配信

- DynamoDB Streamsを通常配送経路とする。
- PollingはFallback・未処理イベント再発見・配信漏れ補完に使う。
- Polling：5分間隔、Query Page Size 100。1 Worker・1 Polling・1 Shardあたり最大100件を評価し、最大4 ShardをWorkerインスタンス単位で並列処理する。
- 初期Shard数：8。
- `LastEvaluatedKey`でページを継続し、Shardごとにプロセス内Cursorを保持する。永続Scan Cursor、GSI、Audit専用Shard Lockは追加しない。厳密な公平性、再起動をまたぐ公平性と最大待機時間は保証しない。
- StreamsとPollingで共通Claim機構を使う。
- 同一Eventの二重処理を防止する。
- Worker Instance UUIDをOwnerとし、Lease 60秒・Heartbeat 20秒。Claim成功ごとに`claimEpoch`を1増加する。`attemptCount`は初回を除くRetry枠で、通常の`RETRY_WAIT`からのRetry Claim成功時のみ増加する。Lease切れ再Claim・結果照合では増加しない。
- 5枠消費後も照合目的の再Claimは可能だが、新しい配送Retryは行わない。5回目のRetry確定失敗はFAILEDとし、未配送・結果不明は保留・照合して管理者対応とする。
- 分類不明・Transaction結果不明・整合性調査は既存`RETRY_WAIT`と`lastErrorCode`で区別する。保留コード、コード欠落、Retry時刻欠落は通常Claimしない。旧WorkerをFenceしてから照合し、照合不能なら自動配送しない。管理者解決・再開は認可と操作記録を必要とする。
- 配送完了はEvent Put・Outbox COMPLETED更新・User Delivery Cursor更新の3 Actionを同一Transactionで行う。完全PK/SKと必要属性を照合し、既存Eventの上書きおよびEvent Putを省略した2 Action修復は禁止する。取消理由が不明、空、Action数と不一致または未知の場合はUNKNOWNとして保留する。

## 5.5 Audit保存障害

- 業務データとOutboxのTransaction成功時点で業務処理は成立する。
- Audit Tableへの転送失敗だけを理由に業務データをRollbackしない。
- 初回配送を除き最大5回Retryし、5回目の確定失敗はFAILED保持・管理者通知。5枠消費後の未配送・結果不明は保留・照合して管理者対応とする。
- Audit欠落の可能性はR-10 Gap Reconciliationへ連携する。
- Memory機能への影響はSeverityと整合性リスクに応じて制御する。

## 5.6 Audit Event Data

- 共通フィールド＋イベント固有Payload方式。
- Event ID、User ID、Sequence、Event Type、Severity、Actor、Target、Operation ID、Recovery ID、Correlation ID、Timestamp、Schema Version、Payload等を扱う。
- Payloadは必要最小限の操作事実・対象ID・変更差分。
- Memory本文など機密性の高い内容は原則直接保存しない。
- 最大64KB。超過時に切り捨てず、関連業務処理を失敗させる。

## 5.7 Hash Preservation

- Hash ChainではなくEvent単位SHA-256。
- Canonical JSONで正規化してHashを計算する。
- Hash対象はEventの業務フィールド。
- Hash値自身・後から変化する処理状態等は対象外。
- Hash方式・正規化Versionを保存し、過去Eventも当時の方式で検証できるようにする。
- 保存直後、24時間ごと、管理者調査・Recovery時に検証する。
- Hash不一致はCRITICAL。
- 不一致Eventは隔離し、自動修復しない。
- 元データ・Hashを保持し、管理者が調査・修復判断する。
- 修復履歴は新しいAudit Eventとして記録する。

#### Hash Version 1 仕様候補（未承認）

以下を実装可能な候補として具体化する。記載内容は人間の承認前の候補であり、既存仕様の確定・承認を意味しない。

- Canonical JSONはRFC 8785 (JCS)、Hash AlgorithmはSHA-256とする。JCS出力のUTF-8バイト列をHashし、小文字16進数で保存する。Version識別子候補は`JCS_SHA256_V1`。過去Versionの検証器は維持し、未知Versionは`UNSUPPORTED_VERSION`とする。
- 固定メンバーは`eventId`, `userId`, `sequence`, `eventType`, `severity`, `actorType`, `actorId`, `targetType`, `targetId`, `operationId`, `recoveryId`, `correlationId`, `timestamp`, `schemaVersion`, `payload`。`eventHash`・`hashVersion`と運用管理属性は含めない。`eventId`, `userId`, `eventType`, `timestamp`, `sequence`, `schemaVersion`は必須。`severity`, Actor / Target, `recoveryId`等は任意とし、欠落とNULLをCanonical投影上のJSON `null`に統一する。`operationId`と`correlationId`の必須性はEvent Type別Payload Schemaに従う。
- Payload Schema Version 1候補は`OPERATION_CREATED`と`OPERATION_PROCESSING_STARTED`に適用し、JSON Objectの必須文字列`operationId`, `correlationId`のみを許可する。両値はEvent本体の同名属性と一致必須。余分なプロパティ、NULL、重複キー、不正JSONは拒否し、JSON解析不能は`INVALID_EVENT`とする。未確認のEvent TypeやPayload形式を追加しない。生成時のJSON文字列手組みはエスケープ不備の可能性があるため、実装時はJSONライブラリで生成する。
- `sequence`はCanonical投影上で10進文字列とし、Domainの`long`型とDynamoDBのNumber型は変更しない。
- `timestamp`はEvent属性の完全値を使用し、UTC・ISO 8601・小数秒9桁固定で表す。`Instant`のナノ秒を保持し、丸め・切り捨ては行わず、不足桁はゼロ埋めする。DynamoDB Event Keyの既存ミリ秒精度形式は変更しない。Unicode正規化は行わない。
- EventとSnapshotには同一の`eventHash`と`hashVersion`を保存し、Hashは両者の永続化前に生成する。2属性はペアとして管理し、片方のみ存在する状態は不整合。Event / Snapshot間の不一致は正常配送不可、未知Versionは`UNSUPPORTED_VERSION`とする。
- 既存Hashを本候補準拠とみなさず、一括再計算・書換えをしない。正式仕様承認後の新規Eventから適用する。Hash未設定Eventは`VALID`とせず、既存Eventの再計算は独立した信頼できる証拠がある場合のみ検討する。

**残る判断事項:** 本候補への人間の承認、実DBの既存データ分布・移行対象件数、独立した信頼できる証拠の要件。Payload Schema Version 1は現行Factoryで確認できた2 Event Typeだけを対象とし、他形式の既存データが見つかった場合は推測で包含せず別途判断する。Hash未検証配送は本番で許可しない。

## 5.8 Audit Outbox Workerの確定実装契約

Audit Outboxは`PENDING → PROCESSING → COMPLETED`、または確定障害に伴う`RETRY_WAIT` / `FAILED`で処理する。`RETRY_WAIT`は一時Retryと保留の双方に使い、保留コード・未知/欠落コード・`nextRetryAt`欠落を通常Retryしない。初回配送はRetry回数に含めず、Retry Claim成功時のみ`attemptCount`を増やし、最大5回とする。5回目の確定失敗は`FAILED`、結果不明・未配送は保留し、FAILEDは管理者解決待ちとする。

障害分類は例外クラスだけで決めず、DynamoDB応答、Cancellation Reasons、処理結果の確実性に基づく。一時的障害は最大5回Retry、恒久的障害は`FAILED`、結果不明は保留してFence後にReconciliation、整合性異常は保留して管理者調査とする。`ConditionalCheckFailed`は`NOT_ELIGIBLE`として状態を再評価する。Transaction取消理由がAction数と一致しない、空、未知、または不明なら自動Retryせず保留する。

Retry BackoffはAudit専用Equal Jitter。指数上限は5/10/20/40/60秒、待機時間は上限の半分以上かつ上限未満とし、Clockと乱数源を注入する。Lease切れ再Claim・Reconciliation ClaimではRetry回数を増加させない。

DeliveryはEvent Put、Outbox `COMPLETED`更新、Delivery Cursor更新の3 Actionを単一Transactionで確定する。Owner、Epoch、Lease、`claimPurpose=DELIVERY`、Sequence / Cursor条件を検証し、Event Putを省略する修復は禁止する。Transaction結果不明、Event/Outbox/Cursorの不一致、照合不能では自動配送しない。旧WorkerをFenceした後にEvent・Outbox・Cursorを照合する。

Pollingは5分間隔で固定8 Shard、Query Page Size 100、1 Worker・1 Polling・1 Shardあたり最大100件評価、Workerインスタンスごと最大4 Shard並列とする。StreamsとPollingは同一Claim機構を使う。GSI、Shard Lock、永続Scan Cursor、新しいStateは追加しない。Event HashのCanonical JSON仕様・検証が未確定の間は本番配送を有効化しない。管理者認可・操作記録・復旧機能が未実装の間は自動復旧しない。

## 5.9 外部監査保全サービス

**Phase 2適用範囲：** Auditの永続化、Transactional Outbox、承認済みIntegrity検証、配送状態管理、Retry / Hold、重大な異常の検知・記録はPhase 2に残す。外部監査保全サービスとの自動連携、別マシンへの自動複製、高度な外部保全運用は後続Phaseへ移す。本節の詳細要件は後続Phase向け設計資産として保持する。Audit Hash V1は実装状況と設計承認状態を分離し、未承認なら承認済み扱いしない。

- Audit EventのHashをDynamoDBとは独立したサービスへ保存する。
- Alice Backend / Audit Workerとは別プロセス・コンテナ。
- 専用HTTP APIで連携する。
- 初期はローカルネットワーク内からのみ接続可能。
- 初期実装からサービス間認証および接続先検証を行う。具体方式（TLS / mTLS等）は実装設計で決定する。
- 同一ホスト上のコンテナ分離はホスト管理者侵害に対する完全な独立性を持たないことを認識する。
- Audit保存後に非同期保全する。
- Hash＋最小Metadataだけ保存し、Audit Event本体・Memory本文は保存しない。
- 専用永続Storage / Docker Volumeを使用する。
- 外部保全データもAppend-Only。
- 保持期間・削除条件はAudit Eventと同じ。
- 未解決・調査中Eventは両方とも削除しない。
- 24時間ごとにDynamoDBと外部保全先を照合する。
- 不一致は隔離し、自動修復しない。
- 外部保全障害時はSeverityに応じてMemory機能を制御する。

# 6. 横断設計④ Audit Event Association Model

- Primary ID＋Related ID List方式。
- Event作成時点で既知の関連IDだけを記録する。
- 後から判明した関連は新しいAudit Eventで記録する。既存Eventは変更しない。
- Operation / Recovery / Correlation IDの逆引きIndexを持つ。
- Adminの全ユーザー横断検索には専用権限・再認証・理由・検索条件・Actor・時刻・結果範囲のAuditが必要。
- Event内容閲覧は検索権限と別権限にする。
- ユーザー単位Sequenceを維持する。
- 複数ユーザー検索ではユーザーごとに順序を保つ。異なるユーザー間Sequenceを比較しない。
- 欠損参照・逆引きIndex不整合を検出し、Recoveryで処理する。
- 推測修復は禁止。
- Retentionによる期限切れは不整合ではない。
- 登録時と24時間ごとに検査する。
- Audit Event Table内にGSIを配置する。
- GSIはEventually Consistent。最終確認はBase TableのStrongly Consistent Read。
- Operation ID / Recovery ID / Correlation IDごとにGSIを設け、User IDをキーに含める。

Audit Event Schemaの主要項目：

- Event ID
- User ID / User Sequence
- Event Type / Severity / Actor
- Target Type / Target ID
- Operation ID / Recovery ID
- Correlation ID
- Related IDs
- Timestamp / Schema Version
- Payload / Hash

# 7. 横断設計⑤ Backup / Restore Model

## 7.1 Snapshot / Differential

- 短時間の書き込み境界＋Change Historyを採用する。
- Snapshot基準Version / Sequenceを記録する。
- その後の変更はChange Logで補完する。
- Change LogはMemory変更と同一DynamoDB Transactionで保存する。
- Change ID、対象ID、Type、Version、Sequence、Data、Timestampを記録する。
- Change Logは対応Backup GenerationがRestorableと検証されるまで保持する。
- DynamoDB PITR / ExportではなくApplication-managed Logical Snapshot。
- Backup対象はMemory、Relation、Preference、KW_V1 Index、Index Spec Version。
- Operation / Audit / Outbox / Conversation History / Worker StateはBackup対象外。
- Snapshot / Differential / Manifestを分離する。
- DifferentialはINSERT / UPDATE / DELETEを保持する。
- Snapshot / Differential / Manifestの形式は手動Backupにも適用する。
- 日次Full Snapshot、月次Generation、日次実行、日次30世代・月次12世代保持は自動Backup導入後の運用要件とする。

## 7.2 Storage / Encryption

- Local保存後にExternalへ非同期Copy。
- Local / External状態を個別管理する。
- 両方のChecksum検証後にDual Save成功。
- Storage Interfaceを抽象化する。
- 初期External Targetは別LAN機器 / NAS。
- 初期External StoreはFilesystem Mount。
- Temp Fileへ書き込み、Size / Checksum検証後にAtomic Rename。
- AES-256-GCM。
- Master Key（KEK）＋GenerationごとのDEK。
- ManifestにWrapped DEK / Key Version。
- Key Storeは独立Component。
- Offline Recovery Key Backupを別媒体・別場所に保管。
- Recovery Passphraseは管理者設定。Passphrase自体は保存しない。
- KDFはArgon2id、Random Salt、Version、Parameterを管理する。
- Master Keyは定期・緊急Rotation。
- 定期Rotationは90日。
- RotationはDEK Rewrap。旧Keyは移行・検証完了まで保持する。

## 7.3 Verification / Retention

- Backup生成時・Local保存後・External保存後にDecrypt / Read / Structure / Consistency / Manifestを検証する。
- 定期検証および全保存Backupの24時間ごとの検証は自動Backup導入後に適用する。Restore Testは含めない。
- Retry最大5回。恒久エラーは停止しFAILED保持。
- 最後の成功Dual Save＋Verificationから初期7日を超えた場合Memory書き込みを停止する。Conversation Historyは継続する。
- 猶予期間は管理者が安全範囲内で変更可能。変更をAuditする。
- Restorability / Dependencyを検証してから削除する。
- 未解決Backup / Restore Generationは削除しない。

## 7.4 Restore

- ユーザー単位が基本。
- Data Type単位の部分Restoreも可能。ただし依存データが必要なら含めるか拒否する。
- 一時領域に展開し、事前Backup・検証後に切り替える。
- Restore中は対象ユーザーのMemory Read / Search / Updateを停止する。
- Conversation Historyと他ユーザーは継続する。
- Checkpointから再開するが、状態・Version・所有権・Fencing・Integrityを再検証する。
- Auto Rollbackを行う。
- 切替前は旧データを保持し、失敗時は現行データを維持する。
- Restore対象・関連データのMemory / Relation / Preference / KW_V1 / 件数 / 重複 / 欠損 / Version / Sequence / Manifest / Checksum / Encryptionを検証する。
- 最終確認はStrongly Consistent Read。
- Adminのみ実行可能。
- 再認証・理由・対象User / Generation / Data Type・最終確認・Audit必須。
- Restore前に現行状態をLocal / ExternalへBackupし、検証する。
- Generation Version Pointer方式。
- Active Generationをユーザー単位でConditional Updateする。
- 通常検索はActive Generationのみ参照する。
- 旧GenerationはRollback用に保持し、成功後90日保持する。未解決なら延長する。
- Backup / Restoreは独立Operation Lifecycleを持つ。

### 7.5 Manual Export / Import Operation

- Export受付はGeneric Operation Bindingを正本とするIdempotency-Key必須の`202 Accepted`。新規受付ではOperation、Binding、Crypto Slot、Snapshot / Export Reservationを単一Transactionで作成する。同一KeyのBinding照合を先に行い、同一RequestはReplay、異なるRequestは409。新規受付のCrypto Slot競合時はTransaction全体を取り消しOperation / Bindingを残さず409とする。Export Reservationは同じOperation IDを参照し、新しいOperationを作らない。
- Operation内部`PROCESSING`をAPI上`RUNNING`とする。Archive Seal後も`PROCESSING`のままDownload Sessionを待つ。
- Download Session方式CはBackend転送正常終了とFlutter完了通知の両方を要件とし、二結果が成功した場合のみSUCCESSを確定する。各結果はVersion／Owner／Fencing条件で別々に永続化し、重複成功通知のみ冪等に扱う。
- Backend転送正常終了とFlutter完了通知の両方が永続化された時点でSUCCESSとする。転送失敗・中断・Snapshot期限切れまたは期限内通知未着はFAILEDとし、転送を再開しない。再試行は新OperationでExport全体を実行する。
- Snapshot取得Timeoutは30秒。
- Export JSONは既存の暗号化Temp File／Size・Checksum検証／Atomic Rename境界へ保存する。Artifact LocatorはBackend内部だけで保持し、APIへ公開しない。専用一時領域の設定、プロセス権限、Path検証および削除確認を適用する。物理保存先・Locator形式・OS権限値は未確定とし、Restore専用Directory / Quotaを流用しない。
- Backup KEK / DEK基盤を再利用し、Exportごとに専用DEKを用いる。Operation終端化とCleanupを分離し、Archive削除とDEK破棄を個別記録・再試行する。双方の完了までCrypto Controlを`CLEANUP_PENDING`に保持し、新Exportへ再利用しない。Cleanup失敗でOperation結果を変更しない。
- Import検証は可能な限りエラーを集約する。エラー時はFAILED、Staging Generation破棄とし、部分Importを行わない。

#### 7.5.1 Export Download Worker / Recovery / Cleanup

Workerは既存Operation Pending Poller／Queue Claim／Distributed Lockを使い、Owner、Fencing Token、Lease、Operation Versionを状態変更・Checkpoint確定時に検証する。Memory Snapshot取得（30秒上限）、Strict Export JSON v1検証、Backup KEK/DEK基盤による専用DEKの発行、暗号化Temporary Artifact作成・Sealまで実行し、Seal後はOperationを`PROCESSING`に保つ。Download Session発行・単回Archive転送・Flutter完了通知はAPI層から同じOperation／Session永続状態へ接続する。

受付時はGeneric Binding、Operation、Crypto Slot、Snapshot / Export Reservationを一つのTransactionで確定する。既存Binding ReplayをCrypto Slot競合より優先し、新規RequestのSlot競合ではOperation / Bindingを残さない。

Download Sessionの期限はSnapshot Metadataの既存固定15分期限をExport上限として共用する。転送開始前かつSnapshot有効中に限りSession再発行を許し、転送開始後は再発行・再開しない。転送成功とFlutter通知の双方を条件付きで永続化した時点でOperationをSUCCESSにし、転送失敗・中断・期限切れまたは期限内の通知未着でFAILEDにする。転送中停止および転送成功記録前の停止は結果不明として扱い、既存Lock Lease満了後にRecoveryが照合して失敗側へ確定する。転送成功記録後の停止はSnapshot期限まで通知を待ち、期限切れでFAILEDにする。新しいRecovery猶予は設けない。15分が実際のダウンロードに十分かは未検証である。

Snapshot、暗号化Artifact、Crypto Control、Operation Binding、Cleanup JobおよびLockを再起動時にStrong照合する。OperationのSUCCESS／FAILEDとCleanup状態は独立させる。TXL-027でOperation終端とCleanup要求を記録し、Archive削除・専用DEK破棄はTransaction外で個別に実行する。各結果をTXL-028で永続化し、双方の削除確認までCrypto Controlを`CLEANUP_PENDING`に保つ。R-12のJob／Checkpoint、Owner／Epoch／Lease／FencingおよびRecoveryの基本パターンを再利用候補とし、Export Artifact Cleanup自体はR-12 Operation Retention Cleanupから独立させる。Export専用Job保持とDue管理を設け、TXL-029でCleanup完了とCrypto Slot解放を確定する。既存R-12 Job構造をそのまま適用できるか、Export専用Due管理のキー構造、Cleanup Retry間隔・上限・最終状態、Artifact物理保存先・Locator形式は未確定である。

未検証事項はSnapshot既存15分期限の運用妥当性、Artifact物理保存先・Locator形式、R-12 Cleanup Job／Due IndexのExport独立Cleanupへの適合性、Cleanup Retry間隔・上限・最終運用状態である。Cleanup失敗中はCrypto Controlを`CLEANUP_PENDING`に維持し、Operation結果を変えず、新Exportへ再利用しない。

Integration Testでは、Idempotency Replay／409、既存Operation ID参照、Snapshot境界・30秒Timeout、暗号化Artifact、Download SessionのUser／Device／Operation束縛、転送／通知の両順序、重複・競合通知、切断、Session期限切れ、Process停止後のRecovery、Fencing不一致、Artifact／DEK Cleanup成功・失敗、Audit／History／Transaction整合性を確認する。

# 8. 横断設計⑥ Data Lifecycle / Retention Model

## 8.1 Deletion Dependency

物理削除は以下をすべて満たす場合のみ許可する。

- 保持期間終了
- 未解決Operation / Recoveryなし
- 必要な参照なし
- Backup / Restore依存なし
- Legal / Admin Holdなし
- 削除後の整合性を保証できる

その他の決定：

- R-01〜R-20のデータ種別ごとの既存Retention Policyを維持する。
- 新しい共通保持期間を作らない。
- Dependency RegistryをBackend内JSON/YAMLで管理する。
- RegistryはVersion管理し、Git管理する。
- 有向Graphで依存関係を表現する。
- Cycle検出時は削除停止・Admin通知。
- 未登録Data Typeは物理削除禁止。
- Registry不正時はBackend起動失敗。
- Registry変更はコード変更としてReview・テスト・Releaseする。
- 依存先を先に削除する。
- 依存先削除失敗時は親を物理削除しない。
- 成功済みChunkは戻さずCheckpointから再開する。
- 初期実装は依存順の逐次処理。

## 8.2 Retention Policy

- Retention Policy RegistryをBackend内で一元管理する。
- Data Typeごとの保持期間・論理/物理削除条件・保護条件を定義する。
- Dependency Registryと連携する。
- PolicyはGit管理・起動時検証。
- Policy変更は既存データにも適用する。
- 未解決・保護対象は引き続き保護する。
- Policy変更前後の削除対象件数を評価する。
- 起算EventはData Typeごとに定義する。
- 起算日時は保持し、Policy変更で書き換えない。
- 期限到達後は通常利用から除外し、物理削除待ちとして管理する。
- 削除直前に保護条件を再検証する。
- Legal / Admin HoldはRetention Policyから独立管理する。
- Hold中は論理・物理削除禁止。
- Hold解除は権限・再認証・理由・Audit必須。
- Cleanup対象は専用Cleanup Indexで抽出し、元データをStrongly Consistent Readで再検証する。

## 8.3 Cleanup

- Cleanup Workerによる非同期削除。
- BackendがCleanup Operationを登録する。
- Workerは依存関係に従って削除する。
- Checkpoint・最大5回Retry・完了後整合性検証。
- Cleanup管理用の専用DynamoDB Tableを設ける。
- 元データとCleanup管理Tableは可能な限り同一Transactionで更新する。
- 更新漏れは24時間ごとに検査し、元データから再構築可能にする。
- 完了Recordは90日保持する。
- 未処理・処理中・Retry待ち・未解決失敗は解決まで保持する。
- 1回最大15分、最大500件。
- 分散Lock＋Fencing Token＋Conditional Claim。
- 削除直前にVersion・状態・保持期限・Hold・依存関係を再検証する。
- 異常な削除件数・整合性不一致・DynamoDBエラー急増時は新規削除停止。
- 実行中処理は安全境界で停止・Checkpoint保存。
- 再開には原因解消と整合性確認が必要。
- 管理者操作には再認証・理由・Auditを適用する。
- 保護条件を無視する強制削除は禁止。
- ユーザー操作とCleanupが競合した場合、Conditional Write / Transactionで先に確定した状態を優先する。
- Operation / History / Checkpoint / Execution関連Itemは90日経過後のR-12 Cleanupだけが物理削除し、TTLによる先行削除を許さない。関連Item削除後、Operation削除とIdempotency Binding Cleanup完了化を同一最終Transactionで確定する。Idempotency TTLはCleanup完了後にだけ設定し、完了後の条件付きBinding置換はTTL物理削除を待たない。
- Backend全体で同じRegistry Versionを読み込んだことを確認してから新規Cleanupを開始する。
- Policy Rollbackは旧内容を新Versionとして再適用する。Semantic Versionを巻き戻さない。
- 物理削除済みデータはPolicy Rollbackで復元しない。
- Cleanup全体・対象データ単位のAuditを記録する。
- Backupにないデータの復元は保証しない。
- 完了条件は削除漏れなし、依存/Relation/Index孤立なし、管理Table整合性、Checkpoint/Operation/Audit保存、異常・Recovery処理の確認。

# 9. 横断設計⑦ Security / Identity / Authorization

## 9.1 文書の位置付け

⑦は統合草案であり、Q1〜Q50全原文との完全照合は未完了。 以下は同文書に記載されたセキュリティ原則として引き継ぐ。未確定の具体仕様は実装時確認とし、推測で固定しない。

## 9.2 Identity

- Alice Backendを固定OWNERのIdentity Authorityとする。利用者は1名、User IDは固定し、登録・切替・複数OWNERは提供しない。
- 認証と認可を分離する。
- 保護対象操作はすべてサーバー側で認可する。
- 人間主体と機械主体を分離する。
- Phase 2の論理Principalは`OWNER`と共通`SYSTEM_WORKER`。UserはBackendがPrincipalから導出するScopeであり、Admin Roleやcross-user Scopeを追加しない。
- Workerは人間の権限を継承しない。
- WorkerごとのMachine Credentialは実行元の認証に使用する。認可上の論理Principalは共通`SYSTEM_WORKER`とし、Backendが処理種別からCapabilityを決定する。Credentialごとに許可するWorker処理を制限し、RequestからCapabilityを任意指定させない。Human Session / OWNER / Privacy Permissionを継承させない。
- 表示名・メールアドレス等の変更可能属性を権限主体IDにしない。

## 9.3 Authentication

- Apple Passkey / WebAuthn、OAuth Provider、別途の人間認証を使用しない。
- Allowed Device CredentialをOWNER利用許可の根拠とし、Human Session発行時に既存の検証処理を通す。
- 初回・追加端末登録、Rotate、Revoke、全端末紛失時の復旧はMac mini Local Administrationで実施する。既存端末承認やPublic Pairing APIは追加しない。
- Human Sessionは256-bit Opaque Token、SHA-256 Digestのみ保存、12時間固定期限、Userあたり最大5件、Refresh Tokenなし、Sliding Expirationなし、サーバー側失効を維持する。
- Token原文、Digest Key、SecretをURL、分析Log、Crash Reportへ載せない。

## 9.4 Authorization

- RBAC + Scope。
- RoleとScopeの双方を検査する。
- クライアントが提示するRole / Scopeを信頼しない。
- 最小権限を基本とする。
- 認可は主体種別、操作、対象Resource、対象Scope、実行Contextを評価する。
- 未許可操作は拒否する。
- Policy RegistryをPolicyの正本として扱う。
- Policy取得不能・不正形式・Version不整合時は安全側に扱う。
- Scope文法、継承、Owner例外等の詳細は未確定。

## 9.5 Secret / Key

- Secret StoreをProvider API Key、署名鍵、暗号鍵、Worker Credentialの保管境界とする。
- SecretをSource Code、通常設定ファイル、設計資料、通常Log、Client配布物へ埋め込まない。
- アクセス主体・目的・環境を制限する。
- Secret参照を監査する。
- 暗号鍵とApplication Secretを分離する。
- 鍵そのものを保護対象データと同じ場所に保存しない。

## 9.6 Network / Tailscale

- 内部・外部を問わず通信経路を暗号化する。
- Service間通信では相手認証と接続先検証を行う。
- TailscaleはPrivate Network到達性と境界縮小に使用する。
- Tailscale接続だけをApplication Authentication / Authorizationの代替にしない。
- 不要な公開Portを閉じる。
- Tailscaleの到達可能性とアプリケーション認可を分離する。

## 9.7 PC Agent / Delegation

- PC Agentにフルアクセスを許可できる機能要件を保持する。
- ただし「フルアクセス」の具体的対象・範囲は未確定であり、推測して実装しない。
- 許可は対象端末・Agent Identityに結び付ける。
- 明示的な付与・取消を可能にする。
- Agent Credentialを別端末・別Workerへ横流ししない。
- 委任Tokenは委任元の権限を超えない。
- 委任元・委任先・Resource・Operation・Scope・理由・期限・Correlation IDを追跡可能にする。
- 委任Tokenは可能な限り短命・単一目的・失効可能とする。

## 9.8 Security Monitoring / AI

- 認証失敗、Token異常、権限変更、Policy変更、Secret参照、Agent許可・取消、委任利用、Node登録・失効を監視対象とする。
- Security Eventは内容最小化する。
- Secret、完全なToken、Recovery Key、機微なユーザーデータを含めない。
- AI自動対応は明示的Policyと操作上限の内側だけで行う。
- 証跡不足・Policy不整合・低信頼度・監視停止時は不可逆操作を実行しない。
- 自動封じ込めと人間承認が必要な操作を区別する。

# 10. 横断設計⑧ Privacy / Data Governance

## 10.1 位置付け

- データ利用目的、Privacy Permission、データ分類、本人の閲覧・Export・訂正、保持・削除とAudit接続を定める。
- ⑦ Security Authorizationを置き換えない。
- 個別API、DB Schema、Wire DTOを新設しない。
- 既存Phase 2のDeletion、Audit、Outbox、Retention、Backup / Restore契約を維持する。

## 10.2 Privacy PermissionとSecurity Authorization

両者は別レイヤー。

- Privacy Permission：データをどの目的で処理してよいかというユーザーの選択。
- Security Authorization：認証された主体が特定操作・対象・Scopeへアクセスできるかという認可。

Privacy Permissionは以下の代替にならない。

- RBAC
- Scope
- Security Policy
- PC Agent / Browser AgentのExecution Permission
- Approval
- Authentication State

一方の許可・拒否・撤回で他方を暗黙に変更しない。

## 10.3 Q1〜Q18

| Q   | 決定                                        |
| --- | ----------------------------------------- |
| Q1  | A：ユーザーデータは機能提供に限定。品質改善・モデル改善などへの二次利用を行わない |
| Q2  | B：Aliceによる能動的な情報収集を許可                     |
| Q3  | B：データ種別ごとに事前許可を得る                         |
| Q4  | A：データ種別単位でPermissionを管理                   |
| Q5  | A：許可は撤回まで維持                               |
| Q6  | A：撤回時は新規取得のみ停止                            |
| Q7  | B：取得済みデータは継続利用可能。ただしQ1の機能提供目的の範囲内         |
| Q8  | A：外部送信には別途許可が必要                           |
| Q9  | A：Provider × データ種別の組み合わせで事前許可             |
| Q10 | A：未承認の送信先は拒否                              |
| Q11 | A：外部送信前に情報を自動最小化                          |
| Q12 | A：外部送信AuditにはMetadataのみ記録                 |
| Q13 | C：Privacy Permissionは会話を通じて管理             |
| Q14 | Privacy同意設定の変更に再認証不要。ただしPrivacy同意設定の変更に限定 |
| Q15 | A：Permissionを変更できるのはユーザー本人のみ              |
| Q16 | A：Permission付与・変更には明示的確認が必要               |
| Q17 | A：すべてのPermission変更をAuditへ記録               |
| Q18 | A：Permission状態が不明・取得不能ならDefault Deny      |

補足：

- Q14は既存Security再認証を弱めない。
- 認証器登録・削除、Recovery、Credential変更、Security Authorization変更、高影響操作には既存Security要件を適用する。
- Q1の二次利用禁止とSecurity Monitoring / Incident Response / Recovery等の運用セキュリティ目的を混同しない。
- Q11の最小化は外部送信Payloadの最小化を意味する。元のユーザーメッセージを無断で書き換えない。
- Q13の会話管理は既存Management UI / CLIを置き換えない。
- Privacy PermissionはSecurity AuthorizationやAgent実行Permissionを代替しない。

## 10.4 Q19 / Q20 撤回

Q19：

- 撤回時は実行中処理も可能な限り停止する。
- 停止のAuthorityはBackend。
- 停止不能・結果不明の処理を成功・停止済みと推測しない。
- 既存Operation、Outbox、Idempotency、Fencing、Recoveryの状態管理に従う。

Q20：

- Backendで撤回が確定するとAlice全体へ即時適用する。
- 対象：Conversation、Worker、PC Agent、Browser Agent。
- Backend Authorityと既存Permission Versionを維持する。
- BackendおよびAgent / Executorは実行時に有効なPermission Version・Scope・Device / Executor Bindingを検証する。
- 失効済みPermission、古いVersion、古い割当・Fenceによる遅延実行をDefault Denyで拒否する。
- 「即時」は撤回の効力がBackend確定時に生じるという意味。
- 新しい伝播Protocol、API、SLOは本書で追加しない。

## 10.5 Q21 本人によるデータ操作

Q21-A：

- Aliceが保持するユーザーデータについて、本人による閲覧・Export・訂正を可能にする。
- Audit・内部管理情報など変更できないデータは訂正対象外。
- Memory BackupだけにExport対象を限定しない。
- Q21はPrivacy上の要件であり、具体API・DB Schema・Wire DTO・Export形式を本書で新設しない。
- 既存Memory Backup / Restore契約は維持する。
- 既存Memory BackupがQ21全体のExport要件を満たすと解釈しない。

## 10.6 Q22 Audit

- Audit Eventは既存方針どおり保持する。
- 保持中はAppend-Only。
- 通常削除は禁止。
- 保持期間後の物理削除は専用Retention Cleanupのみ許可。
- 未解決・調査中の記録はCleanup対象外。
- Append-Onlyは永久保存を意味しない。
- ⑧独自の永久保存義務を追加しない。

## 10.7 Q23 Data Classification

3段階分類：

1. 一般データ
2. 個人データ
3. 高機微データ

具体的なデータ項目別割当、分類別の暗号化・共有・Backup・外部転送制御は未確定。 既存仕様にない分類Matrixを推測で追加しない。

## 10.8 Deletion / Retention / Backup

- Memory削除は既存Phase 2契約を維持する。
- 削除対象のMemory本文とContent-bearing Revisionを削除する。
- 削除内容を通常検索可能な場所に残さない。
- Pending Work / Cache / Projection等は既存契約に従って無効化・Cleanupする。
- Content-free Operation Auditは最小Metadataとして保持可能。
- Memory本文、Revision Snapshot、Conversation本文、Fingerprint入力、SecretをAuditへ記録しない。
- 既にユーザーがExportしたArchiveはUser-owned Fileであり、Alice側のMemory削除・Delete-allで変更・削除しない。
- Delete-allにおいてConversation History、Memory Preferences、既存Export BackupはMemory削除対象外。
- Audit EventとOperational Logを分離する。
- Audit Eventは保持中Append-Only。
- 誤りの訂正は既存Event更新ではなく新しいAudit Eventで表す。
- 成功Outboxは7日保持。
- FAILED Outboxは管理者解決まで保持。
- Security Event LogはContent-free補助証跡で、Audit Table / Outboxとは別系統。
- 既存Retention Registryの規則を維持する。
- TTLをRetention短縮・削除完了・Quota解放の根拠にしない。
- 既存Logical Expiration、Cleanup Ordering、Strong確認、Recoveryを維持する。

# 11. 実装時に守る横断的な数値・制約

| 項目                           | 決定値                 |
| ---------------------------- | ------------------- |
| Operation保持                  | 終端遷移から90日           |
| Operation automatic Retry    | 最大5 Retry            |
| Operation manual Retry       | FAILED(TEMPORARY)のみ。数値上限なし |
| Idempotency Key有効期間          | 90日                 |
| Distributed Lock Lease       | 60秒                 |
| Distributed Lock Renew       | 20秒                 |
| Lock取得待機                     | 最大30秒               |
| Recovery全体Timeout            | 15分                 |
| Recovery Retry               | 最大5回                |
| Relation標準Chunk              | 50件                 |
| AWS TransactWriteItems       | 最大100 Action / 4 MiB  |
| Alice Memory Transaction     | 最大25 Action / 512 KiB |
| Transaction Data Size        | 4MB以内を考慮            |
| DynamoDB Item Size           | 400KB以内を考慮          |
| Audit Event / Outbox         | 最大64KB              |
| Audit Outbox Retry           | 最大5 Retry            |
| Execution Outbox Retry       | 最大5 Retry            |
| Outbox Polling               | 5分                  |
| Audit Polling評価件数            | 1 Worker・1 Polling・1 Shard最大100件 |
| Audit Polling並列               | Worker単位で最大4 Shard |
| 初期Outbox Shard               | 8                   |
| Relation整合性検査                | 24時間ごと              |
| Audit Gap検査                  | 24時間ごと              |
| Audit Hash検証                 | 24時間ごと              |
| Audit / Monitoring履歴         | 原則90日。ただし未解決・調査中は保持 |
| Cleanup                      | 24時間ごと              |
| Cleanup 1回最大件数               | 500件                |
| Cleanup 1回最大時間               | 15分                 |
| Notification Retry           | 最大5回                |
| Notification履歴               | 90日。未解決は解決まで保持      |
| Backup検証                     | 24時間ごと（自動Backup後続Phase） |
| Backup日次世代                   | 30（自動Backup後続Phase） |
| Backup月次世代                   | 12（自動Backup後続Phase） |
| Backup Key Rotation          | 90日                 |
| Backup初期猶予期間                 | 7日                  |
| Restore後旧Generation保持        | 90日。未解決なら延長         |
| Explicit Re-registration可能期間 | 削除後90日              |
| Preference通常変更履歴             | 90日                 |
| Management UI操作・閲覧履歴         | 90日                 |

※数値は各設計の適用対象に限って使用する。すべての処理に同一のRetry・Retentionを一律適用しない。

# 12. 実装前に解決・確認が必要な事項

以下は確定事項ではない。エージェントは独自判断で補完してはならない。

## 12.1 解決済みのBackup範囲

Phase 2は手動暗号化Memory Backup / Restoreのみ。自動Backup、Cloud Backup、NASへの自動二重保存、複数端末同期、Conversation History Backupは後続Phase。Memory / Relation / Preference / KW_V1 Index / Index Spec VersionをBackup対象とする。暗号化・Archive検証・Restore安全制御は手動操作に必要な範囲でPhase 2に適用し、自動世代運用・二重保存・定期検証は後続Phase。R-19 Recovery専用の一時会話領域・Mergeは後続Phaseだが、通常Conversation継続とMemory安全停止は維持する。

## 12.2 R-01 / R-06

- R-01の7 Status、Failure Type、State Transition、Operation Attribute、Retry、Cancellation、Persistence Key / Transactionはdatabase-design.md §49で確定済み。設計未決事項ではなく実装・自動テスト項目として扱う。
- R-06の安全停止条件、UNKNOWN判定、PENDING Index削除は同SectionおよびR-06決定に従う。Cancellation仕様を実装時に拡張しない。

## 12.3 R-20

- Error Code Registryの具体Data Structure。
- Error CodeとHTTP Statusの全対応表。
- R-20の4段階SeverityとR-10 / R-11 / R-13の3段階SeverityのMapping。
- Error CodeのVersion / Deprecation運用。
- Error LogとAudit Eventの具体的な境界。

## 12.4 横断設計①〜③

- R-01 State History / Audit Coordination / Audit Event / Pending Index / Execution Outboxの共通Key・Attribute・Transaction・Worker境界およびSequence Gapはdatabase-design.md §49で確定済み。実装対象へ移し、未決事項として扱わない。
- External Notificationの送信成功・応答消失時の状態管理。
- 外部監査保全サービスの具体実装・別マシン移行方式。サービス間認証・接続先検証は初期実装要件とし、その具体方式は実装設計で決定する。

## 12.5 横断設計②

- Relation ChunkのTransaction内Item数計算。
- Recovery Verification Evidenceの保存内容・Digest・Validator Version・対象範囲。
- KW_V1 Index大規模更新の分割方式。
- 全体Scan中の並行更新・再検査の具体方式。

## 12.6 横断設計⑥

- Data TypeごとのDependency Registry定義。
- Retention Policy Registryの具体データ。
- Data Typeごとの起算Event・保護条件。
- Cleanup Indexの具体設計。
- Legal / Admin Holdの対象・解除条件。
- Cleanupとユーザー操作が競合した場合の具体的なAPI・状態遷移。

## 12.7 横断設計⑦

⑦は統合草案であり、以下は要実装時確認。

- 固定OWNER User IDをConfigurationへ安全に設定する具体手段。
- Device CredentialからSession発行・SessionとのDevice ID / Credential Version結合を行うApplication / API実装。
- RBAC / Scopeの具体定義。
- Policy Registryの保管場所・変更・承認・配布方式。
- Secret Store / KMS / HSMの採用方式。
- Tailscale / TLS / mTLSの具体構成。
- PC Agentの「フルアクセス」の具体範囲。
- 委任Tokenの具体Protocol・失効方式。
- Security MonitoringとAI自動対応の許可範囲。

⑦の未確認事項をPhase 2 Backend実装時に推測して先行実装しない。

## 12.8 横断設計⑧

- Q20の分散伝播SLO・受領確認・Offline時の反映。
- Q19で安全に停止できない処理の具体的扱い。
- Q21の閲覧・Export対象の具体網羅範囲、形式、期限、実装方式。
- Q21の訂正可能データの個別一覧。
- Q23のデータ項目別分類Matrix。
- 分類ごとの暗号化・共有・保管・外部転送ルール。
- Privacy Permission状態の保存先・同期方式。
- Audit EventのPrivacy Permission固有Schema。

# 13. 実装の進め方

1. 現在のBackend実装・Branch・未Commit差分を確認する。
2. R-01〜R-20と横断設計①〜⑥に対応する既存実装を調査する。
3. 実装済み・一部実装・未実装・設計矛盾を一覧化する。
4. 既存テストと不足テストを確認する。
5. 重大な矛盾・未決事項が関係する実装は保留し、先に確認を求める。
6. 既に確定し、矛盾のない範囲から実装する。
7. 各実装を設計ID（R-xx / 横断設計Qxx）へ紐付ける。
8. 状態遷移・Transaction・Retry・Recovery・Cleanup・Auditの境界テストを実装する。
9. Backend再起動・Worker停止・重複配信・Version競合・途中失敗を検証する。
10. 完了時に未実装・未確認・設計矛盾を明示する。

## 13.1 実装完了報告

必ず以下を報告する。

- 実装した設計ID
- 変更ファイル一覧
- 追加・変更したDomain / Service / Repository / API / Worker
- DynamoDB変更内容
- Transaction / Conditional Write / Version / Fencingの適用箇所
- Retry / Recovery / Checkpointの適用箇所
- Audit / Outboxの記録内容
- 追加・変更したTest
- 実行したBuild / Test Command
- 成功・失敗結果
- 未実装事項
- 未解決の設計矛盾
- 実装時に新たに発見した既存設計との不整合

# 14. Source of Truth / 参照資料

実装時は以下の原文を必ず参照する。

1. `Project Alice — Phase 2 残課題決定事項（R-01〜R-19）`
   - R-01〜R-20
   - 横断設計① State Management
   - 横断設計② DynamoDB Consistency Model
   - 横断設計③ Audit / Outbox Model
   - 横断設計④ Audit Event Association Model
   - 横断設計⑤ Backup / Restore Model
   - 横断設計⑥ Data Lifecycle / Retention Model
2. `Security-Identity-Authorization-Model-07.md`
   - 横断設計⑦ Security / Identity / Authorization
   - 統合草案であり、未確認事項を含む
3. `Privacy-Data-Governance-Model-08.md`
   - 横断設計⑧ Privacy / Data Governance
   - Q1〜Q23の決定台帳
   - 既存設計との責務境界
   - 未決・未確認事項

原文に記載された詳細条件・例外・数値は、本書の要約だけでなく原文も確認すること。 原文間に矛盾がある場合は、どちらかを勝手に優先せず、矛盾として報告すること。

以上。

