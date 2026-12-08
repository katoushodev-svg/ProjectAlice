# Project Alice — Phase 2 設計決定事項（R-01〜R-20・横断設計）

- 対象：R-01〜R-20、横断設計①〜⑧。本文に収録した決定事項と、別資料参照・未決事項を区別する。
- 状態：R-01〜R-20は決定済み。横断設計①・②・④〜⑥は決定済み。横断設計③は部分決定（Hash V1の具体候補は承認待ち）。横断設計⑦・⑧のPhase 2最小Security / Privacy設計契約は確定済み。G-01-B設計GateはCLOSED、実装GateはOPEN。
- 用途：Phase 2実装・詳細設計・横断レビューの参照資料。記載範囲外の詳細や未決事項を確定仕様とは扱わない。

## Phase 2最終スコープ決定の追記（2026-12-05）

この追記は、R-01〜R-20および横断設計の既存要件を無断で削除・変更せず、Phase 2で実装する範囲と後続Phaseへ移す範囲を明確にする。既存の機能安全性、データ整合性、障害時の安全停止・復旧要件は維持する。旧記述のうちPhase 2から外れる運用要件は、後続Phaseの設計資産として保持する。この追記と同期したPhase 2 Backend実装計画を、以後のPhase 2 Backend実装基準とする。

- Q1：A — ローカル保存＋ユーザーによる外部保管。
- Q2：A — Authentication / Authorization / Scope / Privacy Permissionの最低限をPhase 2で完成。
- Q3：B — Notification Outbox / WorkerまでPhase 2で実装。
- G-01-A Backup / Restore：基本方針確定、詳細契約の整合確認。
- G-01-B Security / Privacy：設計Gate CLOSED、実装Gate OPEN。System Scope Audit契約は`security-design.md` §31.19、物理キー・Transactionは`integrated/database-design.md` §49.9を参照。実装とテストは未完了。
- G-01-C Recovery Notification：方針確定、R-13仕様に従って実装。
- G-01-D API Error Contract：基本方針確定、既存仕様との整合確認。
- R-13 Recovery NotificationはPhase 2必須。Notification Outbox / WorkerはBackend内で実行し、Claim / Lease / Fencing、Recipient別送信状態、Recovery ID + Event IDによる重複排除、Severity別通知、最大5回Retry、未送信・未解決状態の保持、Pending / Stale検査を含め、既存要件を維持する。
- R-17 Phase 2範囲は手動の暗号化Memory Backup / Restore。Archiveはローカル保存し、ユーザーが外部保管する。自動Backup、Cloud Backup、NASへの自動二重保存、複数端末同期、Conversation History Backupは後続Phaseへ移す。手動Backup / Restoreの暗号化、検証、権限制御、失敗時保護は維持する。
- R-12 CleanupはPhase 2で扱うデータ種別に限定する。未解決Operation / Recovery / Hold / Restore依存の削除保護、条件付き更新、再開・整合性検証は維持する。
- 横断設計⑦ Security / Identity / Authorizationと⑧ Privacy / Data Governanceの最低限はPhase 2必須。確定した最小統合契約は`security-design.md` §31.18〜31.19を正とする。カテゴリ別Payload分類が未確定のデータはDefault Denyとする。
- R-14のBackendと独立したWorkerプロセス、Worker種別ごとの独立Runtime、高度なResource Isolation、R-11の高度Monitoring、R-19 Recovery Conversationは後続Phase。ただしBackend内Workerの状態永続化、Fencing、再起動後の安全な再開、およびR-04/R-05で定める通常Conversation継続・Memory安全停止はPhase 2で維持する。R-13 Notification WorkerはBackend内で実行する。
- External Audit Preservationは、Audit永続化、Transactional Outbox、承認済みIntegrity検証、配送状態、Retry / Hold、重大異常の検知・記録をPhase 2に残す。外部監査保全サービスとの自動連携、別マシンへの自動複製、高度な外部保全運用は後続Phaseへ移す。Audit Hash V1はコード上の実装状況と設計承認状態を分け、未承認の仕様を承認済みとして扱わない。

### 変更履歴

| 日付 | 変更 | 理由 |
|---|---|---|
| 2026-12-05 | Q1〜Q3の確定判断、G-01状態、R-13 Backend内Worker、R-14独立プロセス後続化、External Audit PreservationのPhase 2境界を追記。 | ユーザー確定回答を正式な実装範囲に反映し、Worker責務と外部保全のPhase境界を明示するため。 |
| 2026-12-06 | G-01-B最小統合とR-09 System Scope Audit契約を正本へ統合。設計Gate CLOSED、実装Gate OPENを明記。 | `SYSTEM_SHA256_V1`とSecurity Event契約を確定し、`JCS_SHA256_V1`候補を変更せずに設計上のBlockerを解消するため。 |

---

# R-01 Operation Lifecycle

1. Recovery後の状態は、Recoveryによる最終結果で上書きする。
2. UNKNOWN状態はRecoveryで実際の処理結果を確認して確定する。
3. PARTIAL_SUCCESSは未完了対象を再処理する。
4. FAILEDは一時的な障害と恒久的な障害に分けて扱う。
5. 完了状態はSUCCESSおよび恒久的なFAILEDとする。
6. Operationの保持期間は完了状態への遷移から90日とする。
7. Operationの状態遷移履歴は全遷移を記録する。
8. 状態遷移履歴の保持期間はOperation本体と同じ90日とする。
9. 再試行には回数上限を設ける。
10. 再試行上限は最大5回とし、超過時は手動対応とする。

補足：
- R-06-3でCANCELLEDを独立した終端状態として追加した。
- R-01の完了状態定義にもCANCELLEDを追加する必要がある。

# R-02 Idempotency

1. Idempotency Keyの有効期間は90日とする。
2. 対応するOperation削除後はKeyの再利用を許可する。
3. 同じKeyで異なるリクエストが送られた場合は拒否する。
4. リクエストの重要な項目を個別に比較して同一性を判定する。
5. 条件付き書き込みによって最初の1件だけを作成する。
6. 後続の同一リクエストには既存Operationの情報を返す。
7. OperationとIdempotency KeyはDynamoDB Transactionで同時登録する。
8. Keyのスコープはユーザー単位とする。
9. 応答前に障害が発生した場合は、同じKeyで既存Operationを取得する。
10. DynamoDB TTLで自動削除し、期限判定はアプリケーション側でも実施する。

# R-03 分散ロック

1. DynamoDBを利用してユーザー単位の分散ロックを管理する。
2. Lease期間は60秒とする。
3. Leaseは20秒ごとに更新する。
4. Fencing Tokenを使用する。
5. Owner IDによってロック所有者を識別する。
6. ロック所有権を処理実行時に検証する。
7. ロック取得は最大30秒待機する。
8. Recoveryを通常処理より優先する。
9. Operation作成はロック取得後に行う。
10. ロック関連の再試行には上限を設ける。
11〜15. 分散ロックの所有権・期限切れ・競合・再試行・解放について、Fencing TokenとOwner IDによる所有権検証を前提とした制御を適用する。

# R-04 Feature State

1. Feature Stateはユーザー単位で管理する。
2. 状態はACTIVE / RECOVERING / DISABLEDの3種類とする。
3. 重大な不整合を検知した場合はMemory機能を停止する。
4. RECOVERING中はHTTP 503、DISABLED中はHTTP 423を返す。
5. 自動Recoveryは最大5回までとし、上限到達後は手動対応とする。
6. 手動Recoveryの再開権限は管理者のみとする。
7. 管理者による手動再開時にRecovery試行回数をリセットする。
8. 停止中の機能制御：
   - Conversation Historyへの保存は許可する。
   - DISABLED中も通常会話は継続できる。
   - Memoryへの登録・再処理は禁止する。
   - Automatic Captureは禁止する。
   - 過去の会話の再処理は禁止する。
   - 明示的な「覚えて」はRecovery完了後に再要求してもらう。
9. RECOVERING中の明示的な「覚えて」要求は受け付けず、Recovery完了後に再要求してもらう。

# R-05 Recovery

1. Exponential Backoff + Jitterを採用する。
2. 初期待機時間は5秒とする。
3. 最大待機時間は60秒とする。
4. Jitter方式はEqual Jitterとする。
5. 恒久的な障害と判定した時点で自動再試行を停止し、手動対応とする。
6. Recovery全体で再試行回数を通算する。
7. Recovery全体のタイムアウトは15分とする。
8. タイムアウト時はUNKNOWNに遷移し、結果確認後に判断する。
9. Backend再起動後は保存済み状態を確認し、未完了部分だけ再実行する。
10. 全Operationの終端状態とデータ整合性を確認してRecovery完了とする。
11. Recovery失敗時はFeature StateをDISABLEDへ遷移させる。

# R-06 Task Cancellation

1. 実行開始前、および安全に停止できる実行中の処理をキャンセル可能とする。
2. キャンセル要求を記録し、安全な処理境界で停止する。
3. CANCELLEDを独立した終端状態として追加する。
4. 一部処理完了時はPARTIAL_SUCCESSとして扱い、Recoveryで整合性を確認する。
5. CANCELLEDの再実行は禁止する。必要な場合は新しいOperationを作成する。
6. Operation作成者と管理者にキャンセル要求権限を与える。
7. キャンセル要求と正常完了が競合した場合、DynamoDB条件付き書き込みで先に確定した状態を優先する。
8. キャンセル要求に有効期限は設けず、安全な停止まで保持する。
9. 60秒でタイムアウトしUNKNOWNへ遷移する。強制中断はせずRecoveryで結果を確認する。
10. キャンセル要求・拒否理由・タイムアウト・状態遷移を含む全履歴を記録する。
11. Recovery中のキャンセル要求は拒否する。
12. 重複要求には既存のキャンセル要求状態を返す。

# R-07 Relation Consistency

1. Transactionを基本とし、制約を超える場合はOperation・Recoveryで補完する。
2. Relationを一定件数ごとに分割し、複数の小さなTransactionとして更新する。
3. Relationの一意性保証とOperation単位の更新済み記録を併用する。
4. Relation片側不整合は、正当性を確認できる場合のみ不足側を自動修復し、監査履歴に記録する。
5. 条件付き書き込み・バージョン検証による楽観的排他制御を採用する。競合時は再試行し、上限超過時はOperation失敗後にRecoveryする。
6. Relation削除はOperationによる分割削除と論理削除・非同期物理削除を併用する。
7. 論理削除済みRelationは通常参照から除外し、Recovery・監査処理では参照可能とする。
8. 論理削除と通常参照からの除外をもってOperation完了とする。物理削除は別Cleanup処理で管理する。
9. Relation新規作成時にMemoryのACTIVE状態を検証し、Transaction・条件付き書き込みで削除との競合を制御する。
10. 定期整合性チェックで孤立Relationを検出する。
11. 孤立RelationはRecoveryで確認し、正当性を確認できるものだけ自動修復・削除する。
12. 定期整合性チェックは24時間ごとに実行する。
13. 定期チェックは通常処理と並行実行し、バージョン検証で競合対象を再確認する。
14. 定期チェックの一時障害は自動再試行し、恒久障害は管理者に通知する。
15. 定期チェックはユーザー単位＋一定件数ごとのページングで実施する。
16. チェックポイントを保存し、Backend再起動後は対象データ状態を再確認して続行する。
17. 候補抽出は通常読み取りとし、必要なデータをStrongly Consistent Readで再確認する。
18. チェック結果・不整合・修復結果は90日保持する。
19. 自動修復できなかった不整合のみ管理者に通知する。
20. Relationの変更前後の値・競合・再試行・Recovery修復履歴まで記録する。

# R-08 Recovery Verification

1. 修復対象と直接関連するデータを検証する。
2. DynamoDBから再読み込みし、業務ルールによる整合性検証を行う。
3. 最大5回まで再修復・再検証し、上限超過後はDISABLEDへ遷移する。
4. Strongly Consistent Readを使用する。
5. 修復前後の差分・検証結果・再試行履歴・実行者などを保存する。
6. 不整合の種類に応じて自動修復・手動対応を振り分ける。
7. Recovery Operation・Feature StateをTransactionで同時更新する。
8. 競合時は最新状態を読み直して再検証する。
9. 証跡は通常のDynamoDBアイテムとして保存し、アプリケーション側で更新・削除を禁止する。
10. 証跡保存が成功するまでACTIVEに戻さない。
11. 証跡保持期間は90日とする。

# R-09 Audit Capacity

1. DynamoDB On-Demandを採用する。
2. 監査ログPartitionはユーザーID＋月単位とする。
   - PK: USER#<userId>#AUDIT#<yyyyMM>
   - SK: <timestamp>#<auditId>
3. 監査ログの重要度に応じて業務処理の継続可否を分ける。
4. 重要監査ログは状態変更・整合性・セキュリティ関連とする。例：Operation状態遷移・キャンセル、Memory/RelationのCRUD、Recovery、Feature State、権限・認証。
5. 重要監査ログにはTransactional Outboxを採用し、業務データと監査イベントを同一DynamoDB Transactionで保存する。
6. DynamoDB Streamsを通常経路、定期ポーリングを補完経路とする。
7. イベントIDの一意性保証とOutbox処理状態管理で重複排除する。
8. Outboxイベントは最大5回自動再試行する。
9. 上限到達後はFAILED状態で保持し、管理者通知と手動再処理を行う。
10. 成功済みOutboxイベントは7日間保持する。FAILEDは管理者解決まで削除しない。
11. Outboxは固定数のShardに分散する。
12. 初期Shard数は8とし、設定値で管理する。
13. shardId = hash(eventId) % 8 とする。
14. 定期ポーリングは5分間隔とする。
15. 1回のポーリングで各Shard最大100件を処理する。
16. 最大4 Shardずつ並列処理する。
17. Shard単位の分散ロックで複数Backend間の競合を制御する。
18. 監査イベント最大サイズは64 KBとする。Outbox・監査ログ両方に適用し、超過時に切り捨てない。
19. 64 KB超過は業務処理失敗とする。S3保存などの代替方式は採用しない。
20. DynamoDBスロットリング等はExponential Backoff＋Jitterで最大5回再試行する。失敗時は関連業務処理も失敗とする。

# R-10 Audit Gap

1. Outbox状態＋イベント連番で欠落を検知する。
2. 連番はユーザー単位で採番する。
3. Transaction内でカウンター更新とOutbox保存を行う。
4. 関連データを照合して原因調査・修復する。
5. イベント登録時の即時検知＋24時間ごとの全件チェックを行う。
6. Outboxまたは信頼できる処理記録から再構築できる場合のみ自動修復する。推測による生成は禁止。
7. 欠落検知から原因調査・修復・検証まで全過程を記録する。
8. Outboxの処理状態を確認してから欠落を確定する。
9. チェックポイント＋対象データ再確認後に再開する。
10. ユーザー＋月単位で分割し、ページング検証する。
11. 通常確認はEventually Consistent、欠落候補の最終確認はStrongly Consistentとする。
12. イベント重要度・欠落件数・経過時間・修復可能性等で重大度を分類する。
13. CRITICAL / WARNING / INFOの3段階とする。
14. 重要ログ欠落、または監査基盤の完全性を保証できない場合はCRITICALとする。
15. 通常ログの大量欠落・長時間未解決・自動修復失敗・管理者対応必要などはWARNINGとする。
16. 一時的遅延・自動修復成功・実際には欠落していないケースなどはINFOとする。
17. 修復後は現在の重大度をINFOに変更し、過去の重大度は履歴保持する。
18. 欠落検知・調査・修復履歴は90日保持する。未解決は解決まで削除しない。
19. CRITICALの原因・影響範囲に応じてMemoryを停止・継続する。
20. 監査基盤復旧・整合性検証後、管理者が手動でACTIVEへ戻す。

# R-11 Audit Monitoring

**Phase 2適用範囲：** 高度なMetric収集、統計的異常検知、Dashboard、詳細な監視設定管理は後続Phaseへ移す。基本のAudit完全性、重大な異常の安全停止、未解決状態の保持およびR-13の必須通知はPhase 2で維持する。

1. Outbox・監査ログの整合性に加え、DynamoDBエラー率・スロットリング・処理時間・リソース状況を監視する。
2. 監視メトリクスは1分間隔で収集し、重大イベントは即時記録する。
3. 監視メトリクス・異常履歴ともDynamoDBに保存する。CloudWatchは必須構成に含めない。
4. 1分ごとの集計値（平均・最大・最小・件数・エラー率・処理時間など）を保存する。
5. 監視メトリクスは90日保持する。
6. 固定閾値＋統計的変化による異常検知を採用する。初期は固定閾値中心とし、統計的検知はデータ蓄積後に有効化する。
7. 設定ファイルを初期値とし、DynamoDBで上書き管理する。管理者変更履歴、範囲外設定拒否、Backend再起動なしでの変更を可能にする。
8. 設定変更イベントによる即時反映＋定期的な再読み込みで補完する。設定バージョンを管理し、不正設定は直前の正常設定を維持する。
9. 重大度別異常判定：CRITICALは1回の超過でも即時、WARNINGは3回連続、INFOは記録のみ。
10. 重大度に応じて通知する。CRITICAL即時、WARNING通常、INFO記録のみ。
11. 通知失敗は最大5回再試行し、未通知状態で保持する。
12. 異常の状態変化時のみ通知する。
13. 解消用閾値を別に設定し、3回連続で満たしたら解消とする。
14. 欠損を独立管理し、3回連続欠損で監視異常と判定する。
15. 監視異常の重大度・影響範囲に応じてMemory機能の継続・停止を判断する。
16. 3回連続正常取得＋データ整合性検証で監視復旧とする。Memory停止時は管理者手動復帰ルールを維持する。
17. 分散ロック＋実行時刻単位の重複防止を採用する。前回処理中なら次回スキップする。
18. 停止期間の長さに応じて対応する。短時間は最新時点から再開、長時間は欠損として記録する。
19. 成功時は集計値、失敗時は詳細情報も保存する。スキップ理由と対象時刻も記録する。
20. 最大5回再試行し、未保存データを保持して後から再保存する。

# R-12 Operation Cleanup

**Phase 2適用範囲：** Cleanup対象はPhase 2で実装するOperation、History、Binding、Memory、Relation、Preference、KW_V1関連データに限定する。未解決Operation / Recovery / Hold / Restore依存を削除しない条件、Fencing、再開、削除後検証は維持する。Phase 2に存在しない将来Data TypeのCleanupは後続Phaseで追加する。

1. DynamoDB TTL＋定期バッチによる補完を採用する。
2. 終端状態・完了日時を基本に、削除前に関連データ整合性を確認する。
3. 論理削除状態にして分割物理削除する。
4. 24時間ごとに実行する。
5. 1回あたり最大500件とする。
6. 論理削除＋条件付き書き込みで競合制御する。
7. 削除済みデータを再確認し、未完了部分だけ再開する。
8. 最大5回自動再試行し、失敗時は管理者通知する。
9. 開始・終了・対象ID・削除件数・失敗・再試行・スキップ理由を監査記録する。
10. 監査記録は90日保持する。未解決の失敗は解決まで保持する。
11. ユーザー単位の分散ロック＋対象範囲ごとのチェックポイント管理を行い、Fencing Tokenを使用する。
12. 古いデータを優先し、蓄積量に応じて処理速度を調整する。最大値は設定で制限する。
13. 物理削除直前にTTL期限・終端状態・バージョン・関連データ削除状況をStrongly Consistent Readで最終確認する。
14. Cleanup完了後、Operation残存・関連データ孤立・件数照合を検証し、結果を監査記録へ保存する。
15. 通常処理を優先する。DynamoDB負荷に応じCleanup速度を動的調整し、必要なら一時停止する。
16. 管理者による停止・再開＋危険検知時の自動停止を行う。自動停止は条件回復後に自動再開、手動停止は管理者再開とする。
17. 1回最大15分とする。安全な境界で停止・チェックポイント保存し次回再開する。正常中断として記録する。
18. 管理画面で最終実行状態・処理済/残件数・時間・チェックポイント・ユーザー別/対象範囲別進捗・失敗理由を表示する。一定間隔更新とし、リアルタイムは不要。
19. 保護対象を設けず、90日経過後は削除する。
20. 対象件数と処理結果照合、削除残存なし、関連データ整合性、監査記録保存をすべて満たした場合のみ完了とする。

# R-13 Recovery Notification

**Phase 2適用範囲：必須。** Notification Outbox / WorkerはBackend内で実行する。通知対象、Severity、Recipient別送信状態、Recovery ID + Event IDによる重複排除、最大5回Retry、未送信・未解決状態の保持、Pending / Stale検査、Transactional Outbox、Claim / Lease / Fencing、Streams / Polling等の既存要件を維持する。通知チャネルの具体方式は別途設計する。R-14の独立Workerプロセス・Runtime化・高度Resource Isolationは後続Phase。

1. Recoveryの内容・重大度に応じて通知対象を変更する。通常の自動Recoveryは管理者向け、ユーザー操作が必要・DISABLED遷移時はユーザーにも通知、軽微な内部修復は記録のみ。
2. 開始・重大な状態変化・終了時に通知する。通常の再試行ごとは通知しない。
3. 状態・対象Operation・影響範囲・原因・対応状況・次のアクションを通知する。管理者向けとユーザー向けで情報を分け、内部エラーやスタックトレースは通常通知に含めない。
4. INFO / WARNING / CRITICALの3段階。INFO=通常開始/正常完了、WARNING=再試行中/一時障害/対応待ち、CRITICAL=DISABLED/重大整合性問題/管理者対応必要。
5. Recovery ID＋状態変化イベントIDで重複排除する。通知先ごとに状態を独立管理する。
6. 最大5回自動再試行し、失敗時は未通知状態で保持する。管理者が確認・再送可能とする。
7. 発生順を維持しつつ、重要度の高い通知を優先する。元の発生順は記録する。
8. 通知イベントは24時間以内に送信する。期限超過後は管理者対応とする。
9. 24時間超過後はCRITICALのみ自動再送継続し、管理者にも通知する。WARNING・INFOは自動再送停止し未通知保持する。
10. 通知履歴は90日保持する。未解決未通知イベントは解決まで削除しない。
11. 通知専用DynamoDBテーブル＋Auditテーブルの両方に保存し、イベントIDで関連付ける。
12. PENDING / SENDING / SENT / FAILEDに加え、再試行待ち・期限超過・手動対応待ちを管理する。通知先ごとに独立状態とする。
13. Recovery状態変更とOutboxイベント作成を同一DynamoDB Transactionで実行し、Transactional Outboxで配送分離する。
14. DynamoDB Streams＋定期ポーリング＋Backend内で独立して動作するNotification Workerを採用する。独立プロセス・Runtime化はR-14の後続Phase範囲とする。
15. 条件付きClaim＋Lease＋Fencing Tokenで同時実行と古いWorker更新を防止する。
16. 通知先・重大度ごとに処理し、通知先ごとの並列数・バッチサイズを設定する。CRITICALを優先する。
17. Lease期限切れ後の再取得＋チェックポイント再開＋送信先側の冪等性キーを採用する。送信先が未対応なら内部イベントIDで重複排除する。
18. Exponential Backoff＋Jitter、重大度別の待機時間を適用し、最大5回再試行する。
19. エラーコードで一時的・恒久的に分類する。判定不能は一時的扱いとする。恒久的障害は自動再試行せずFAILED保持、即時管理者対応とする。
20. 定期的に未完了・長時間滞留イベントを確認し、送信先結果と照合する。自動修復可能な不整合は修復し、それ以外は管理者対応とする。

# R-14 Runtime Isolation

**Phase 2適用範囲：** Backendとは別プロセスの独立Runtime、個別Resource上限、独立Lifecycle等は後続Phaseへ移す。Phase 2でもBackend内Workerの永続状態、Lease/Fencing、Checkpoint、Backend再起動後の照合・安全な再開はR-01/R-05に従って必須とする。

1. WorkerをBackendとは別プロセスとして分離する。
2. Workerごとに独立して停止・再起動し、再起動回数に上限を設ける。
3. CPU・メモリ・同時実行数・キューサイズに上限を設ける。
4. チェックポイントから再開し、状態・所有権・データ整合性を検証してから処理続行する。
5. DynamoDBを介した非同期通信を採用する。
6. Workerの種類ごとに固定優先度を設定する。
7. Workerごとにタイムアウトを設定し、事前警告・安全な停止・状態保存を行う。
8. 開始・終了・状態遷移・再試行・チェックポイントを記録する。
9. Heartbeatに加え、DynamoDB接続・処理キュー状態を確認する。
10. Schema Versionを付与し、互換性検証済みのBackend・Worker組み合わせだけ稼働を許可する。
11. 新規受付停止・安全な停止・チェックポイント保存を行う。旧Worker停止確認後に新バージョンを起動する。
12. Workerの種類・障害重大度・影響範囲に応じて通知先を変更する。
13. Circuit Breakerを導入し、通信復旧を確認してからWorkerを再開する。
14. Workerごとの最小権限に加え、実行時にも操作対象・ユーザー範囲を検証する。
15. 停止理由・処理状態・依存先正常性を検証し、再起動上限到達時は管理者承認を必須とする。

# R-15 Memory停止中のManagement UI

1. Memory停止中もRecovery・再開・監査確認などの管理機能を利用可能とする。停止中の通常Memoryデータ変更は不可。
2. 操作ごとの権限分離・重要操作の再認証・理由入力・監査記録を必須とする。
3. 対象Operation指定、Recovery開始・停止、再試行、チェックポイント再開、結果確認を許可する。安全制御の迂回は禁止する。
4. ユーザー単位・複数ユーザー・全ユーザーの一括操作を許可する。実行前に対象・影響範囲確認を必須とする。
5. 通常は必要最小限の閲覧とする。例外的な全データ閲覧には明示許可・再認証・閲覧理由/対象/内容の監査記録を要求する。
6. 操作履歴を検索・絞り込み可能にし、Recovery・監査・Worker履歴を横断表示する。既存記録を参照し、重複保存しない。
7. 状態変更イベント即時更新＋定期取得を併用する。再接続時は最新状態を再取得・検証する。
8. Management UIはAliceのローカル環境からのみアクセス可能とする。
9. エラー時に再試行可能な操作はUIから再試行可能とする。再試行前にOperation重複・実行状態を確認する。
10. CLIによる代替管理操作を許可する。UIと同じ認証・権限・監査制御を適用し、操作履歴・状態を共通管理する。
11. 通常はマスキングし、解除時は再認証・理由入力・監査記録を必須とする。
12. 危険度に応じて確認方法を変更する。重要操作は対象名の再入力などを要求する。
13. 自動ログアウト・重要操作時再認証・セッション有効期限・同時ログイン数・強制失効を管理する。
14. 操作時に最新データとバージョンを検証する。競合時は内容を表示し、確認後に再操作する。
15. 取り消し可能な操作は安全に取り消し、取り消せない操作には補正操作を用意する。再認証・理由・監査記録を適用する。
16. Backend側でカーソルページング・検索・絞り込みを処理する。
17. 状態変更イベント即時更新＋定期取得を採用する。画面・データ重要度に応じて更新頻度を調整する。
18. エクスポート対象を指定可能とする。権限・マスキング・理由入力・監査記録を必須とする。
19. JSON・CSVの両方を提供する。
20. Management UIの操作・閲覧履歴は90日保持する。

# R-16 Memory Preferences

1. Preferenceは個別項目単位で管理する。
2. 変更前後の値・変更日時・変更理由・変更元を記録する。
3. ユーザー・Alice・管理者の変更元ごとに権限と変更可能範囲を制限する。
4. 明示的な発言は自動更新する。会話からの推定はユーザー承認後に更新する。
5. 自動解決可能な矛盾は解決し、判断できないものだけユーザーに確認する。
6. 一定期間経過したPreferenceを再確認対象として管理する。自動削除・無効化はしない。
7. 再確認対象Preferenceの利用時にユーザーへ確認し、回答を反映する。
8. Preferenceは論理削除後、一定期間経過したら物理削除する。Relation・検索インデックス・キャッシュも追跡して削除する。
9. 削除理由・削除元に応じて再登録可否を管理し、再登録時はユーザー承認を必須とする。
10. PreferenceをMemory本体とは独立してバックアップする。
11. 質問の意図・関連度に応じて取得し、有効性・矛盾・再確認状態も評価する。
12. 明示的Preferenceは優先し、推定Preferenceは現在のユーザー発言を優先する。
13. Preference専用Context Blockに確度・情報源・有効性を含め、Token Budgetに応じて優先順位を付けて投入する。
14. 関連度・確度・重要度を総合評価してToken Budgetから除外し、除外履歴を記録して必要時に再取得可能にする。
15. Preference更新時に関連キャッシュ削除＋コンテキストのバージョン管理を行う。生成中の更新競合を検知し、必要に応じ再取得・再生成する。外部送信済みリクエストは強制差し替えしない。
16. バージョン番号による楽観的排他制御、最新状態を再取得して再評価、自動解決できない競合はユーザーに確認する。
17. Preferenceの分類・性質に応じて再確認期間を変更する。期間は設定値で調整可能とする。
18. 再確認に回答がない場合、一定期間は再確認を行わず、既存Preferenceを維持し未確認状態を記録する。
19. バックアップ復元時はバージョン・更新日時を比較してPreference単位で復元する。
20. 通常の変更履歴は90日、削除・復元・権限変更など重要履歴は長期保持する。

# R-17 Backup Export / Restore

**Phase 2適用範囲：** 手動による暗号化Memory Backupと手動によるMemory Restoreを対象とする。Archiveはローカル保存し、ユーザーが外部保管する。自動Backup、Cloud Backup、NASへの自動二重保存、複数端末同期、Conversation History BackupはPhase 2対象外とし、後続Phase向けの決定事項として保持する。手動操作に必要な暗号化、Archive検証、Restore前後の整合性・権限制御・失敗時保護はPhase 2で維持する。日次・月次の自動生成、世代運用、定期検証等は後続Phaseとする。

1. Memory本体＋Relation＋Preference＋検索インデックスをバックアップする。
2. 稼働中に整合性のあるスナップショットを確定し、差分バックアップを組み合わせる。
3. 1日1回バックアップする。
4. 最新30世代の日次＋月次バックアップ12世代を保持する。
5. ローカルディスク＋外部ストレージに二重保存する。
6. AES-256ファイル暗号化、鍵の分離管理、ローテーション・復旧手順を整備する。
7. 作成時・保存後・保存済みバックアップ全体を定期検証する（復元テストは含めない）。
8. 最大5回自動再試行し、失敗時は管理者通知・手動再実行とする。
9. 整合性のあるスナップショットを確定し、バックアップ中の変更を差分記録して整合性を再検証する。
10. ユーザー単位＋データ種類別（Memory・Relation・Preferenceなど）に復元する。
11. 差分復元＋復元前状態の退避を行い、失敗時ロールバック可能とする。
12. 復元対象ユーザーのMemory機能を停止しConversation Historyは継続する。復元対象外ユーザーは通常利用を継続する。
13. Memory・Relation・Preference・検索インデックスの整合性を検証し、Recovery Verification完了までMemoryを再開しない。
14. 自動バックアップ、手動バックアップ・復元は管理者のみ実行可能とする。
15. チェックポイントから未完了部分を再開し、再開前に処理済みデータを再検証する（再開不能時のロールバックは必須条件に含めない）。
16. 対象件数・差分・失敗理由・再試行履歴を監査記録する。
17. 差分の依存関係を管理し、破損時には新しいフルバックアップを作成する。
18. 復元可能な世代を確認して期限切れバックアップを削除する。削除結果を監査記録し、異常時は自動削除を停止する。
19. 一定期間バックアップできなければMemoryへの新規書き込みを停止する（期間は実装設定で決定）。
20. チェックサム検証＋ローカル/外部二重保存＋世代管理の整合性確認で完了とする。監査記録保存やRecovery Verificationは完了条件に含めない。

# R-18 Explicit Re-registration UX

1. Memory内容・再登録理由・削除理由・過去の変更履歴を表示して確認する。
2. 承認は承認した1件だけに適用する。
3. 承認期限は設けない。承認時のMemoryバージョンが変わるまで有効とする。
4. 未完了要求があれば既存要求を返し、承認状態も共有する。完了済みなら既存結果を返す。
5. 再登録不可の理由・代替手段・再登録可能になる条件や操作を提示する。
6. 新しいMemory IDを発行し、旧Memoryとの履歴上の関連付けを保持する。
7. 旧Relationの正当性を確認して再作成し、Recovery Verificationで検証する。
8. Memory・Relation・検索インデックスの整合性検証完了後に検索対象へ戻す。
9. 要求・承認・ID・Relation・検索インデックス・検証結果に加え、拒否・競合・再試行・失敗・Recovery履歴を監査記録する。
10. チェックポイントから未完了部分を再開し、再開前に処理済みデータを再検証する。
11. R-16の矛盾解決ルールに従って自動評価する。
12. 完了結果・Memory内容・Relation・検索インデックスの状態に加え、失敗・一部成功・注意事項も個別に通知する。
13. ユーザー本人が要求・承認し、Aliceが再登録を実行する。
14. バージョン検証と最新状態の再評価を行い、自動解決できない競合は中止してユーザーに再確認する。
15. 最大5回自動再試行し、失敗後も承認状態・チェックポイントを保持してユーザー通知する。
16. 新旧Memory間に履歴上の関連付けを保持し、ライフサイクルは独立管理する。
17. 関連度・削除理由・削除日時で候補順位付けする。曖昧な場合はユーザーに追加確認する。
18. 削除後90日間、再登録可能とする。
19. 90日経過後は旧Memoryを復元せず、削除履歴を参照して新規登録を支援し、旧Memoryとの履歴関連付けを保持する。
20. Memory本体・ユーザー承認・旧Memoryとの関連付け・Relation・検索インデックスを確認し、Recovery Verification・監査記録保存まで完了した場合に正常完了とする。

# R-19 Recovery中の会話

**Phase 2適用範囲：** Recovery専用の一時会話領域、Conversation Merge、Recovery Conversation UI等は後続Phaseへ移す。通常Conversation継続とRecovery中のMemory安全停止・再要求案内など、R-04/R-05で定める基礎動作はPhase 2で維持する。Conversation History BackupはPhase 2対象外。

1. Recovery中も会話を継続し、Recovery状態を通知する。Memory関連要求を記録し、完了後に再要求を案内する。
2. Recovery開始前に取得済みのMemoryコンテキストは、整合性確認できた場合のみ利用する。
3. Recovery中の会話履歴をMemory候補として再評価し、ユーザー承認後に登録する。Recovery中に明示された「覚えて」は完了後に再要求する。
4. 生成中のMemoryコンテキストを再検証し、検証できない場合は生成中断して安全なコンテキストで再生成する。
5. Recovery開始時とMemory関連機能の利用時に通知する。
6. Recovery中の会話を一時領域に分離し、Recovery状態・Operation IDと関連付ける。
7. 通常Conversation Historyへの統合成功後に一時領域データを削除する。統合失敗時は削除せず再試行・Recovery対象として保持する。
8. 最大5回自動再試行し、保存失敗した会話データも一時領域に保持する。
9. 非同期Workerで統合前に整合性を検証し、統合後に重複・欠落を検証する。
10. ユーザー単位で会話件数・総容量に上限を設定する。上限前に警告し、超過時は新規保存を制限する。上限値は設定可能とする。
11. 会話データ自体を暗号化し、鍵の分離管理・ローテーション・復旧手順を整備する。
12. ユーザー本人とAliceの会話処理に必要な範囲のみ通常アクセス可能とする。管理者閲覧は明示許可・再認証・理由入力を要求し、アクセス対象・閲覧内容・実行者を監査記録に残す。
13. Recovery中の会話データは通常のConversation Historyバックアップに含める。
14. Recovery解決まで既存データを保持し、容量上限に達した場合は新規保存を制限する。既存データは削除しない。
15. 削除・訂正要求を即時隔離し、Recovery完了後に適用・検証する。
16. メッセージID・Conversation ID・順序番号・内容ハッシュで重複を検出し、統合済みチェックポイントで再実行時の重複を防止する。
17. 発生日時・順序番号で統合し、通常会話との競合を検出して順序を再検証してから確定する。
18. 既存履歴とRecovery中の会話データを統合検索し、整合性・アクセス権限を検証できたデータだけ参照する。
19. 保存・統合の進捗や失敗に加え、削除・訂正要求、容量制限などユーザーに関係する対応状況も表示する。
20. 通常履歴への統合後、削除・訂正要求の反映、重複・欠落、順序・件数・チェックポイント・バックアップ状態を検証し、監査記録まで保存して完了とする。一時領域はそれらが完了するまで削除しない。

---

# 横断レビューで確認する技術的注意点

以下は決定事項を変更するものではなく、実装前に実現性・整合性を検証するための確認事項。

## R-09 Audit Capacity
- DynamoDB Streamsの少なくとも1回配信を前提とした重複排除。
- Streamsとポーリングの二重経路におけるClaim/Idempotency。
- On-Demandのパーティションスループット。
- DynamoDB Transactionのサイズ・アクション数制限。
- 64KBイベントと業務データを同一Transactionで保存する場合のサイズ制約。
- `hash(eventId) % 8`のShard数変更時の互換性。
- 月単位Partitionとユーザー連番採番の競合。
- DynamoDBのみで1分間隔監視を実現する場合の運用負荷。

## R-17 Backup Export / Restore
- DynamoDBで一貫性のあるスナップショットを実現する方法。
- バックアップ中の差分捕捉方法。
- ローカル・外部二重保存の非同期失敗処理。
- AES-256と鍵管理の具体方式。
- 日次バックアップと差分バックアップ方針の具体的な整合。
- バックアップ世代と差分依存関係。
- ユーザー単位・種類別復元時の関連データ整合性。

## R-01 / R-06
- CANCELLEDをOperationの完了状態定義に追加する。
- R-01の再試行・終端状態・保持期間とR-06のキャンセル状態を統合して整理する。

## R-19
- 通常バックアップにRecovery中の一時データを含める具体的な方法。
- 削除・訂正要求による隔離と、Recovery中の一時データ保持との整合性。
- 統合完了判定におけるバックアップ状態の具体的な確認方法。
- R-19-20の最終検証とR-19-7の一時領域削除タイミングの整合性。

---

# Project Alice — R-20・横断設計 決定事項

- 対象：Phase 2
- 対象範囲：
  - R-20 API Error Contract
  - 横断設計① State Management
  - 横断設計② DynamoDB Consistency Model
- ステータス：設計方針決定済み
- 更新日：2026-11-13

---

# 1. R-20 API Error Contract

## 1.1 共通エラーレスポンス

すべてのAPIエラーで共通のエラーレスポンス形式を使用する。

共通フィールド：

- `code`：エラーコード
- `message`：エラーメッセージ
- `requestId`：リクエスト識別子
- `timestamp`：エラー発生日時
- `details`：追加情報
- `retryable`：再試行可能かどうか

## 1.2 エラーコード管理

1. Backend全体で一元管理するエラーコードレジストリを設ける。
2. エラーコードをカテゴリ別に分類する。
3. エラーコードのバージョン管理と非推奨管理を行う。
4. 命名規則は「ドメイン＋カテゴリ＋番号」とする。

例：

`MEMORY_VALIDATION_4001`

## 1.3 HTTP Status管理

1. エラーコードごとにHTTP Statusを固定する。
2. HTTP Statusとの対応関係は中央で管理する。
3. エラーコードとHTTP Statusの不整合を検出する。

## 1.4 管理者向け詳細情報

1. 一般ユーザー向け情報と管理者向け詳細情報を分離する。
2. 管理者向け詳細情報は権限に応じて開示する。
3. 一般ユーザー向けレスポンスに内部スタックトレース等を含めない。

## 1.5 Retryable判定

`retryable` は単純なエラー種別だけで決めない。

以下を考慮してBackendが実行時に判定する。

- 一時的エラーか恒久的エラーか
- Operationの現在状態
- Idempotencyの状態
- Retry上限
- 関連するRecovery状態

## 1.6 Validation Error

1. Validation Errorではフィールド単位のエラー情報を返す。
2. 各エラーにフィールド名、エラーコード、メッセージを含める。
3. ネストした入力項目にも対応する。

## 1.7 エラーログ

1. APIエラーのログにUser ID、Correlation ID、Retry履歴を含める。
2. 個人情報・機密情報はマスキングする。
3. APIエラーのログと重要なAudit Eventは区別する。
4. 重要なAudit EventはR-09のTransactional Outbox方針に従う。

## 1.8 Severity

エラーの重要度は以下の4段階とする。

- INFO
- WARNING
- ERROR
- CRITICAL

判定にはユーザーへの影響とデータ整合性への影響を考慮する。

## 1.9 クライアント表示

1. エラー内容、ユーザー操作の文脈、権限、Recovery状態に応じて表示を変更する。
2. クライアントにはエラーコードとローカライズ用パラメータを返す。
3. Backend側のローカライズ済みメッセージをフォールバックとして利用する。
4. 初期対応言語は日本語・英語を想定する。

## 1.10 Correlation ID

1. API、Operation、Worker、Recovery、Notificationを横断するCorrelation IDを使用する。
2. 親子関係を保持し、処理全体を追跡できるようにする。

## 1.11 Retry情報

1. エラー種別、Operation状態、Retry上限を考慮してRetryタイミングを決定する。
2. 推奨待機時間をレスポンスに含める。
3. HTTP `Retry-After` にも対応する。
4. Retry実行時には現在の状態・権限・Versionを再検証する。

## 1.12 エラーとAuditの関連付け

1. APIエラーを記録する。
2. 関連するOperation、Recovery、権限変更、状態遷移と関連付ける。
3. すべてのエラーを重要Audit Eventとして扱うわけではない。
4. 重要Audit Eventと通常ログの保存経路は分離する。

## 1.13 後方互換性

1. API Error Contractの後方互換性を維持する。
2. 非推奨化には標準的な移行期間を設ける。
3. 非推奨通知と廃止プロセスを管理する。

## 1.14 未知のエラーコード

1. クライアントが未知のエラーコードを受け取っても安全に処理できるようにする。
2. Backend側で未知のコードをログに記録する。
3. Backendへの報告と互換性監視に含める。

## 1.15 エラーストーム対策

1. 同一エラーの大量発生を集約する。
2. 重複通知・重複記録を抑制する。
3. Severityとエラー種別に応じて優先順位を付ける。
4. 重要なエラー記録が大量の通常エラーに埋もれないようにする。

## 1.16 エラー監視

1. エラーコード、API、User単位で分析する。
2. 発生数、急増、異常傾向を検出する。
3. Severityに応じて通知する。
4. R-11の監視基盤を再利用する。

## 1.17 保持期間

- 通常エラー：90日
- 重大エラー：長期保持
- 未解決・調査中エラー：解決まで保持

## 1.18 完了条件

以下がすべて成立した場合にR-20を完了とする。

- 共通エラー形式が統一されている。
- エラーコードとHTTP Statusの管理が統一されている。
- ログ・Auditの責務が分離されている。
- Retry制御が統一されている。
- ローカライズに対応している。
- 後方互換性を考慮している。
- セキュリティ上の情報開示制御が成立している。
- 異常検出と監視が成立している。
- クライアント側の表示制御が成立している。
- 関連システム間の整合性が取れている。

---

# 2. 横断設計① State Management

## 2.1 状態管理の基本方針

以下の4つの状態領域を独立して管理する。

1. Operation State
2. Feature State
3. Recovery State
4. Worker State

各状態は独立した責務を持ち、Backendが全体の整合性を保証する。

## 2.2 状態変更の責務

1. Backendが状態変更の正当性を中央管理する。
2. Workerは状態変更を直接確定せず、Backendに変更要求・処理結果を報告する。
3. Backendは要求された状態変更が正当か検証する。
4. 状態管理の責務は分離し、単一の巨大な状態管理クラスに集約しない。

## 2.3 状態の原子性

1. 関連する状態は、可能な限り単一のDynamoDB Transactionで更新する。
2. Transactionの制約を超える場合は段階的な状態遷移とCheckpointで管理する。

## 2.4 排他制御

状態更新には以下を使用する。

- Version
- Conditional Write
- Fencing Token

古いVersionや古いFencing Tokenによる更新は拒否する。

## 2.5 状態と履歴

1. 現在状態と状態履歴の両方を保存する。
2. State HistoryとAudit Eventは別の責務として管理する。
3. 両者は関連付け可能にする。

## 2.6 状態更新と履歴保存

1. 状態変更とState Historyの保存は同一Transactionで行う。
2. Audit Outboxへの記録はR-09で定義した重要イベントに該当する場合のみ行う。
3. Worker実行が必要な場合はExecution Outboxも必要に応じて同一Transactionに含める。

## 2.7 不正な状態遷移

1. Backendが不正な状態遷移を拒否する。
2. 要求者、理由、対象、現在状態を記録する。
3. 不正な状態変更要求と、実データの不整合を区別する。
4. 実データの不整合はRecovery Verificationへ送る。

## 2.8 状態遷移ルール

1. 状態遷移ルールはBackendコード内に固定する。
2. 実行時に自由変更できる設定にはしない。
3. 明示的な状態遷移グラフを定義する。
4. 状態遷移の自動テストを実装する。

## 2.9 状態変更後の外部処理

1. 状態変更を先にTransactionで確定する。
2. 外部処理やWorker実行はCommit後に非同期で行う。
3. 必要な処理はOutbox経由で起動する。

## 2.10 OutboxとWorker状態の分離

1. OutboxをWorker起動要求の正本とする。
2. 未処理の起動要求は再配信できるようにする。
3. 起動要求の状態と実際のWorker実行状態を分離する。
4. `REQUESTED` と `RUNNING` は別状態として扱う。

## 2.11 状態管理の処理フロー

1. Backendが状態遷移の正当性を検証する。
2. Current State、State History、必要なAudit Outbox、必要なExecution OutboxをTransactionで確定する。
3. Commit後にStreamsまたはPollingでOutboxを処理する。
4. Workerが処理結果をBackendへ報告する。
5. BackendがVersion、Owner、Fencing Token、状態遷移ルールを検証する。
6. 正当な場合のみ状態を更新する。

## 2.12 実装上の重要な制約

- Outboxの配信はAt-Least-Onceを前提とする。
- 重複処理を防ぐため、Conditional Claim、Lease、Fencing Token、冪等性を使用する。
- Outboxの処理状態とWorkerの実行状態を混同しない。
- State HistoryとAudit Eventを混同しない。
- Workerが古い状態を根拠に更新できないようにする。

---

# 3. 横断設計② DynamoDB Consistency Model

## 3.1 Transactionの基本方針

1. 原子性が必要な最小単位でTransactionを使用する。
2. 大規模・長時間処理はOperationとRecoveryで管理する。
3. すべての処理を巨大なTransactionにまとめない。

## 3.2 チャンク分割

1. チャンク分割は固定件数を基本とする。
2. サイズベースの動的チャンク分割は基本方式にしない。
3. DynamoDBのハードリミットを超える場合は、安全性を優先して実行前に再分割する。

## 3.3 Relationチャンク

1. Relationの標準チャンクサイズは50件。
2. 将来変更できる構成とする。
3. Transaction内の他の更新アイテムも含めて上限を確認する。
4. DynamoDBのTransaction上限を超えないようにする。

## 3.4 通常参照への公開制御

1. 全チャンクが完了するまで対象データを通常参照から除外する。
2. Recovery・管理者向けには専用の参照経路を設ける。
3. 検索・会話・通常Relation参照など、すべての通常参照経路で公開制御を適用する。
4. 全チャンク完了だけでは公開しない。
5. 整合性検証と最終確定が完了してから通常参照へ公開する。

## 3.5 Checkpoint

1. 各Transaction成功直後にCheckpointを保存する。
2. 可能な限りデータ更新とCheckpoint更新を同一Transactionで行う。
3. 中断・再起動後はCheckpointから再開する。

## 3.6 チャンクの冪等性

以下を使用して重複適用を防ぐ。

- Operation ID
- Chunk ID
- Target Version
- Conditional Write

チャンクのデータ更新、完了記録、Checkpoint更新は同一Transactionで確定する。

完了済みチャンクを再実行しても、データが二重適用されないようにする。

## 3.7 Version競合

1. 競合時は最新状態を再取得する。
2. Operationが現在も有効か再評価する。
3. 有効な場合のみ再試行する。
4. 有効でない場合はRecoveryまたは管理者対応へ移行する。

## 3.8 Transactionエラー分類

| エラー分類 | 処理方針 |
|---|---|
| Version不一致 | 再取得・再評価 |
| Conditional Failure | 状態・権限・所有権を再検証 |
| Concurrent Conflict | Backoff後に再取得・再評価 |
| Throttling | Exponential Backoff + Jitter |
| 一時的なService Error | Exponential Backoff + Jitter |
| ハードリミット超過 | 分割または処理失敗 |
| 恒久エラー | 処理失敗 |
| 未知のエラー | 安全側に処理し、Recovery要否を評価 |

## 3.9 Operation完了条件

以下をすべて満たした場合のみOperationを完了とする。

- 全チャンクが完了している。
- 件数の整合性が確認できている。
- 重複がない。
- 欠落がない。
- Relationの整合性が確認できている。
- 必要なRecovery Verificationが完了している。

## 3.10 最終確定Transaction

検証完了後、最終Transactionで以下を確認・更新する。

- 対象Version
- 有効なVerification Evidence
- Worker所有権
- 更新中フラグ

最終Transactionで以下を原子的に確定する。

- Operation成功
- 必要なState History保存
- 更新中フラグ解除
- 通常参照への公開

大規模な整合性検証は別処理として実行し、対象Versionに紐付けたEvidenceを保存する。

## 3.11 読み取り整合性

読み取りの用途に応じて使い分ける。

### Eventually Consistent Read

- 通常のMemory Search候補取得
- 通常のRelation参照

### Strongly Consistent Read

- Operation状態確認
- Feature State確認
- Recovery Verification
- 最終的な権限確認
- 更新後の最終整合性検証

GSIはStrongly Consistent Readに対応しないため、最終確認には基底テーブルを使用する。

## 3.12 排他制御

1. 楽観的排他制御を基本とする。
2. VersionによるConditional Writeを使用する。
3. 長時間・複数レコードにまたがる排他が必要な処理では分散ロックを使用する。
4. 分散ロックを使用してもVersionとFencing Tokenの検証は省略しない。

## 3.13 削除ライフサイクル

データ種別ごとに削除方式を分離する。

| データ種別 | 削除方針 |
|---|---|
| Memory | 論理削除後、物理削除 |
| Relation | 論理削除後、物理削除 |
| Preference | 論理削除後、物理削除 |
| Operation | 終端状態・保持期間を確認して削除 |
| State History | 保持期間と未解決状態を考慮 |
| Audit | 保持期間と未解決状態を考慮 |
| Outbox | 処理状態・解決状態を考慮 |
| Backup | 世代・復元可能性を確認して削除 |

## 3.14 論理削除データの参照

1. 論理削除されたデータは通常検索・通常会話から除外する。
2. Recovery、Audit、再登録、管理者向け処理では専用条件と権限により参照可能とする。

## 3.15 MemoryとIndexの整合性

1. Memory本体とIndexは可能な限り同一Transactionで更新する。
2. Index更新が大規模な場合はOperation、Checkpoint、Recoveryで管理する。
3. Memory本体を正本とする。
4. Index更新と検証が完了するまで検索対象として公開しない。

## 3.16 Memory単位の検索公開状態

Memory単位で検索可能状態を管理する。

状態例：

- `INDEX_UPDATING`
- `VERIFICATION`
- `ACTIVE`

通常検索では`ACTIVE`のMemoryのみを対象とする。

## 3.17 KW_V1 Index修復

1. Memory本体から期待されるKW_V1 Indexを再計算する。
2. 現在のIndexとの差分を検出する。
3. 差分のみを修復する。
4. Memory Version、Index仕様Version、Operation ID、Fencing Tokenを検証する。

差分検出対象には以下を含める。

- Missing Posting
- Extra Posting
- Duplicate Posting
- 不要なTerm Digest
- Term Kindの不整合
- Weightの不整合

## 3.18 整合性検査の実行タイミング

1. データ更新時に整合性検査を実施する。
2. 24時間ごとに全体検査を実施する。
3. R-07のRelation整合性検査と方針を合わせる。

## 3.19 修復前のVersion再検証

1. 検査開始時のVersionを保存する。
2. 修復直前に対象Versionを再検証する。
3. 検査中に対象が変更されていた場合、古い検査結果は破棄する。
4. 最新状態を再検査する。

## 3.20 整合性検査・修復の完了条件

**修復・再検証・監査保存まで成功して初めて完了とする。**

以下をすべて満たすこと。

- 対象範囲の不整合が解消されている。
- 修復後の再検証が成功している。
- Checkpointが保存されている。
- Audit記録が保存されている。

修復処理が終了しただけでは完了としない。

---

# 4. 横断設計の実装時共通制約・注意事項

## 4.1 DynamoDB Transaction

実装時には以下の制約を必ず確認する。

- TransactWriteItemsのアクション数上限：100
- Transaction内のデータ合計サイズ上限：4MB
- 1アイテムのサイズ上限：400KB
- 同一Transaction内で同じアイテムを複数回対象にしない。
- 同一アイテムに対する条件判定と更新が必要な場合は、更新アクション内のCondition Expressionに統合する。

※具体的な制約値と適用条件は実装時にAWS公式ドキュメントで再確認する。

## 4.2 Outboxの重複配信

OutboxはAt-Least-Once配信を前提とする。

以下を共通利用する。

- Conditional Claim
- Lease
- Fencing Token
- Idempotency
- 処理済み判定

StreamsとPollingが同じイベントを取得しても、二重処理されないようにする。

## 4.3 TTL

DynamoDB TTLは削除時刻を厳密に保証するものではない。

そのため以下を採用する。

- アプリケーション側でも有効期限を判定する。
- Cleanup処理を最終的な削除管理手段とする。
- TTLによる削除とアプリケーションの状態管理を混同しない。

## 4.4 未解決データの保持

90日保持の一般ルールよりも、未解決・調査中データの保護を優先する。

未解決のAudit、Outbox、Notification等は、解決するまでCleanup対象から除外する。

## 4.5 Index公開制御

Memory本体が正しくてもIndexが不整合であれば検索対象にしない。

Memory本体、Index、公開状態の整合性を確認してから`ACTIVE`にする。

## 4.6 全体検査の注意事項

DynamoDBの全体Scanは、テーブル全体のスナップショット整合性を保証するものとして扱わない。

そのため以下を実装する。

- ページング・チェックポイント
- 検査対象Versionの保存
- 修復直前のVersion再確認
- 検査中に変更されたデータの再検査
- 中断後のCheckpointからの再開

---

# 5. 今後の設計で継続確認する事項

以下は今回の決定を変更するものではなく、具体的なデータ構造・実装設計で確定する事項。

1. R-20のエラーコードレジストリの具体的なデータ構造とバージョン管理方式。
2. R-20の4段階Severityと、R-10・R-11・R-13の3段階Severityとのマッピング。
3. State History、Audit Event、Outboxの具体的なキー設計。
4. Outboxのイベント順序とUser単位Sequenceの欠番許容ルール。
5. RelationチャンクのTransaction内アイテム数計算。
6. Recovery Verification Evidenceの保存内容・Digest・Validator Version・対象範囲。
7. KW_V1 Indexの大規模更新時の分割方式。
8. 全体Scan中の並行更新・再検査の具体的な実装。
9. R-17 Backupの一貫したスナップショット取得方式。
10. 未解決データの保持とR-12 Cleanupの具体的な優先順位。
11. Workerが直接データ更新できる範囲とBackend経由の更新責務。
12. 外部Notificationの送信成功・応答消失時の状態管理。

これらは実装設計または次の横断設計で具体化する。

---

# 6. 確定状況

| 対象 | 状態 |
|---|---|
| R-01〜R-19 | 決定済み（詳細設計上の継続確認事項は本文に列挙） |
| R-20 API Error Contract | 決定済み（詳細事項は継続確認） |
| 横断設計① State Management | 決定済み |
| 横断設計② DynamoDB Consistency Model | 決定済み |
| 横断設計③ Audit / Outbox Model | 部分決定（Hash V1具体候補は未承認） |
| 横断設計④ Audit Event Association Model | 決定済み |
| 横断設計⑤ Backup / Restore Model | 決定済み（Phase 2適用範囲は手動暗号化Backup / Restore） |
| 横断設計⑥ Data Lifecycle / Retention Model | 決定済み |
| 横断設計⑦ Security / Identity / Authorization | 決定済み（Phase 2最小契約を統合。実装Gateは別管理） |
| 横断設計⑧ Privacy / Data Governance | 決定済み（Permission語彙・保存先・Default Denyを統合。未分類Payloadは送信不可。実装Gateは別管理） |

**注意：この資料は上記の決定事項を保存するためのものであり、Project Alice全体のPhase 2設計完了を意味するものではない。**

以降の設計・実装では、本資料の決定事項を前提とし、変更が必要な場合は明示的に変更理由と影響範囲を記録する。

# Project Alice — 横断設計③ Audit / Outbox Model

- 対象：Phase 2
- 設計領域：Cross-cutting Design ③
- 対象範囲：Audit / Outbox Model
- 決定範囲：Q1〜Q40
- ステータス：設計方針決定済み
- 更新日：2026-11-13

---

# 1. 基本方針

## 1.1 Audit EventとOperational Logの分離

Audit EventとOperational Logは完全に分離する。

### Audit Event

監査証跡として後から確認する必要があるイベントを記録する。

対象例：

- Operationの状態変更
- Memoryの作成・更新・削除
- Relationの変更
- Preferenceの変更
- Recoveryの開始・終了・修復
- Feature Stateの変更
- 権限変更
- 管理者操作
- 重要なシステム状態変更

### Operational Log

運用・障害調査・デバッグを目的としたログを記録する。

対象例：

- APIエラー
- 処理時間
- Workerの実行ログ
- デバッグ情報
- Retry履歴
- 内部処理状況

### 共通原則

- 保存経路を分離する。
- 保持方針を分離する。
- 検索用途を分離する。
- 通常ログの大量発生によって重要なAudit Eventの保存が妨げられない構造にする。
- 重要なAudit EventのみTransactional Outboxを経由する。

---

# 2. Audit Table

## 2.1 保存先

Audit Event専用のDynamoDBテーブルを設ける。

Outboxテーブルとは分離する。

役割：

- Outbox：イベント配送・処理状態管理
- Audit Table：監査証跡の永続保存

Audit EventはOutboxからAudit Tableへ非同期転送する。

## 2.2 PK / SK

R-09で決定した形式を維持する。

```text
PK:
USER#<userId>#AUDIT#<yyyyMM>

SK:
<timestamp>#<auditId>
```

## 2.3 Audit Eventの不変性

Audit EventはAppend-Onlyとする。

- 保存済みAudit Eventの更新は禁止。
- 通常処理による削除は禁止。
- 訂正が必要な場合は新しいAudit Eventを追加する。
- アプリケーション権限でも既存レコードの変更を禁止する。
- 物理削除は保持期間経過後の専用Cleanup処理に限定する。
- Cleanupによる削除も監査対象とする。

---

# 3. Transactional Outbox

## 3.1 記録タイミング

重要な業務データの更新とOutboxへのイベント登録を同一DynamoDB Transactionで確定する。

処理フロー：

1. Backendが業務処理を実行する。
2. 重要なAudit Eventが必要な場合、Event IDを生成する。
3. 業務データ更新とOutbox登録を同一Transactionに含める。
4. Transaction成功後、業務処理をCommit済みとする。
5. OutboxからAudit Tableへ非同期転送する。

Outbox登録に失敗した場合、関連する業務処理もCommitしない。

## 3.2 Event ID

業務処理時に一意なEvent IDを生成する。

- Outbox登録時にEvent IDを確定する。
- OutboxからAudit Tableへの転送でも同じIDを使用する。
- Retry・再配信でもEvent IDを変更しない。
- Audit TableでもEvent IDによる一意性を保証する。

同一イベントの再配信は、同一イベントとして扱う。

## 3.3 重複排除

Audit Tableへの登録時にEvent IDを使用したConditional Putを行う。

- Event IDが存在しない場合のみ登録する。
- 既に存在する場合は登録済みとして扱う。
- Audit保存後にOutboxを処理済みに更新する。
- Outbox更新前にWorkerが停止しても重複登録しない。

Audit保存処理は何度実行されても、同一Event IDの記録は1件だけとする。

## 3.4 Outboxの状態管理

Outboxは以下の5状態で管理する。

| 状態 | 意味 |
|---|---|
| PENDING | 未処理 |
| PROCESSING | Workerが処理中 |
| COMPLETED | 正常処理完了 |
| RETRY_WAIT | Retry待ち |
| FAILED | Retry上限到達または恒久的失敗 |

保持する管理情報：

- Retry Count
- Next Retry At
- Lease Expiration
- Worker ID
- Fencing Token
- Last Error Code
- Updated At

## 3.5 Retry

R-09の方針を維持する。

- 最大5回Retry。
- Retry上限到達後はFAILEDとして保持する。
- FAILEDは未解決のまま削除しない。
- 管理者へ通知する。
- 管理者による手動再処理に対応する。

## 3.6 Worker Claim

Conditional Claim＋Lease＋Fencing Tokenを使用する。

1. WorkerはConditional WriteでOutboxイベントをClaimする。
2. Claim時にWorker IDとFencing Tokenを記録する。
3. Lease期間中はClaimしたWorkerが処理権を持つ。
4. Lease切れの場合は別Workerが再取得できる。
5. 古いWorkerからの更新はFencing Tokenで拒否する。

## 3.7 Lease更新

Workerは定期的にHeartbeatを送信する。

- BackendはWorker IDとFencing Tokenを検証する。
- 正当なWorkerの場合のみLeaseを延長する。
- Heartbeatが途絶えた場合はLease満了後に再取得可能とする。
- 古いFencing TokenによるLease更新は拒否する。

---

# 4. Audit Eventの順序管理

## 4.1 順序保証

User単位でイベント処理順序を保証する。

- 同一UserのAudit Eventは発生順に処理する。
- User単位のSequenceを使用する。
- 前のイベントが未処理の場合、後続イベントの確定処理を待機する。
- User間では並列処理を許可する。

## 4.2 Sequenceの欠番

Sequenceの欠番を検出した場合、後続イベントの確定処理を停止する。

1. User単位でSequenceの連続性を検証する。
2. 欠番を検出する。
3. 後続イベントの確定処理を停止する。
4. 欠番の原因となったイベントを特定する。
5. Outboxの状態を確認する。
6. 再処理またはRecoveryを実施する。
7. 欠番解消後に後続イベントの処理を再開する。

## 4.3 Sequence採番

業務データ更新と同一Transaction内で採番する。

同一Transactionに含めるもの：

- 業務データ更新
- User単位のSequence Counter更新
- Outbox登録

Transaction失敗時はすべてロールバックする。

## 4.4 Sequence Counterの競合対策

Optimistic Lockingを使用する。

- CounterにVersionを持たせる。
- Transaction時にVersionを条件確認する。
- 競合時は最新Counterを取得して再試行する。
- Retry上限を超えた場合は処理を失敗させる。

## 4.5 Counterの負荷対策

User単位の厳密な連番を維持する。

- 競合時はRetryする。
- 高頻度操作では待機・Retryの発生を許容する。
- 必要に応じてUser単位の処理頻度を制御する。
- Sequenceを分散させて厳密な順序保証を崩す方式は採用しない。

---

# 5. Outbox配信方式

## 5.1 StreamsとPolling

DynamoDB Streamsを通常のイベント配信経路とする。

Pollingは未処理イベントの検出・補完・復旧に使用する。

### Streams

- 通常のイベント配信を担当する。
- 即時性を重視する。

### Polling

- Streamsの遅延・停止・保持期間超過に備える。
- 未処理イベントを再発見する。
- 配信漏れを補完する。

R-09の設定を維持する。

- Polling間隔：5分
- 1回あたり最大100件
- 最大4Shard並列
- Shard単位の分散ロック

## 5.2 重複配信対策

StreamsとPollingの両方で共通のClaim機構を使用する。

- Conditional Claim
- Lease
- Fencing Token
- Event ID
- 冪等性

取得経路に依存せず、共通の処理権管理を行う。

Claimを取得できなかったWorkerは処理しない。

処理済みイベントは再処理しない。

---

# 6. Audit保存障害時の業務処理

## 6.1 Audit保存失敗

業務データとOutboxのTransactionが成功した時点で業務処理は成立する。

Audit保存失敗だけを理由に業務データをロールバックしない。

対応：

1. OutboxからAudit保存を再試行する。
2. 最大5回Retryする。
3. Retry上限到達後はFAILEDとして保持する。
4. 管理者へ通知する。
5. Audit欠落の可能性がある場合はR-10の整合性検査・修復へ連携する。

## 6.2 Memory機能への影響

Audit保存障害のSeverityと整合性リスクに応じて段階的に制御する。

| Severity | Memory機能への影響 |
|---|---|
| INFO | 通常動作を継続 |
| WARNING | 通常動作を継続し、管理者へ通知 |
| CRITICAL | 監査完全性を保証できない範囲のMemory更新を停止 |

追加方針：

- Conversation Historyなど、影響を受けない機能は継続可能とする。
- Audit復旧後に整合性検証を実施する。
- 必要に応じて管理者がMemory機能を再開する。
- Feature Stateの変更は横断設計①の状態管理ルールに従う。

---

# 7. Audit Eventのデータ構造

## 7.1 基本方式

共通フィールド＋イベント固有Payload方式を採用する。

共通フィールド：

| フィールド | 用途 |
|---|---|
| Event ID | イベント一意識別子 |
| User ID | 対象ユーザー |
| Sequence | User単位のイベント順序 |
| Event Type | イベント種別 |
| Severity | 重要度 |
| Actor | 操作者 |
| Target Type | 対象データ種別 |
| Target ID | 対象データID |
| Operation ID | 関連Operation |
| Recovery ID | 関連Recovery |
| Correlation ID | 処理全体の追跡 |
| Timestamp | 発生日時 |
| Schema Version | Payload構造のバージョン |
| Payload | イベント固有情報 |

## 7.2 Payload

必要最小限の情報と変更差分を保存する。

- 操作の事実
- 対象ID
- 変更項目
- 変更前後の差分
- 必要に応じた安全な参照ID

Memory本文など機密性の高い情報は原則として直接保存しない。

監査に必要な証跡を維持しながら、機密情報の複製を抑制する。

## 7.3 サイズ制限

R-09の最大サイズ64KBを維持する。

- Audit Eventの最大サイズ：64KB
- 上限超過時に内容を切り捨てない。
- 上限超過時は関連する業務処理を失敗させる。

---

# 8. Audit EventのHash検証

## 8.1 Hash方式

Event単位のSHA-256を採用する。

- Audit Eventの正規化済みデータからSHA-256を計算する。
- Hash値をAudit Eventとともに保存する。
- Hash方式とバージョンを管理する。
- 検証時に同じ方式で再計算する。
- Hash不一致は改ざん・破損の可能性としてCRITICAL扱いにする。

## 8.2 Hash検証タイミング

以下の3タイミングで検証する。

1. Audit保存直後
2. 24時間ごとの定期検証
3. 管理者による調査・Recovery時

## 8.3 Hash不一致時の対応

自動修復せず、対象を隔離して管理者対応にする。

1. 不一致イベントを通常の監査参照から隔離する。
2. 元データとHashを保持する。
3. 関連するAudit範囲の整合性を検査する。
4. CRITICAL通知を管理者へ送る。
5. 管理者が原因を調査する。
6. 管理者が修復・復旧を判断する。
7. 修復履歴は新しいAudit Eventとして記録する。

## 8.4 Hash対象範囲

以下の全業務フィールドをHash対象とする。

- Event ID
- User ID
- Sequence
- Event Type
- Severity
- Actor
- Target Type
- Target ID
- Operation ID
- Recovery ID
- Correlation ID
- Timestamp
- Schema Version
- Payload

以下はHash対象外とする。

- Hash値自身
- 後から変化する処理状態などの管理フィールド

## 8.5 正規化方式

Canonical JSON方式を採用する。

- Hash対象フィールドのシリアライズ順序を固定する。
- JSONオブジェクトのキー順序を固定する。
- 文字列・数値・日時の表現を統一する。
- PayloadはSchema Versionに応じて正規化する。
- 正規化方式のバージョンを保存する。
- 過去のイベントも当時の方式で検証可能にする。

---

# 9. 外部監査保全サービス

**Phase 2適用範囲：** Auditの永続化、Transactional Outbox、承認済みIntegrity検証、配送状態管理、Retry / Hold、重大な異常の検知・記録はPhase 2に残す。外部監査保全サービスとの自動連携、別マシンへの自動複製、高度な外部保全運用は後続Phaseへ移す。本節の既存要件は後続Phase向け設計資産として保持する。Audit Hash V1は実装状況と設計承認状態を分離し、未承認なら承認済み扱いしない。

## 9.1 基本方針

Audit EventのHashを、DynamoDBとは独立した監査保全サービスにも保存する。

目的：

- DynamoDB側のHashと独立した保全データを比較する。
- Audit EventとHashが同時に書き換えられるリスクを低減する。
- Auditの完全性を継続的に検証する。

## 9.2 稼働方式

外部監査保全サービスはAliceとは独立したローカルサービスとして稼働させる。

- Dockerなどで独立したコンテナとして起動する。
- Alice Backend・Audit Workerとは別プロセスで動作する。
- Alice本体から過去の保全記録を変更・削除できない設計にする。
- 将来的に別マシンへ移行できる構成にする。

注意：

同一ホスト上のコンテナ分離だけでは、ホスト管理者による改ざんまで防げない。将来的な別マシンへの移行も考慮する。

## 9.3 通信方式

独立したHTTP APIで連携する。

- 外部保全サービスが専用HTTP APIを提供する。
- Audit WorkerがHashと必要なメタデータを送信する。
- API経由で保存結果・検証結果を取得する。
- Alice側は保全サービスの内部実装に依存しない。
- 将来別マシンへ移行してもAPIインターフェースを維持する。

## 9.4 認証・接続制御

初期段階ではローカルネットワーク内からの接続だけを許可する。

- ネットワーク外からの接続を拒否する。
- 初期段階ではサービス間認証を導入しない。
- 外部公開しない。
- 接続元制限とファイアウォール設定を実装条件に含める。
- 将来別マシンへ移行する際には認証方式を再評価する。

注意：

ネットワーク制限だけでは、同一ネットワーク内の不正アクセスやホスト侵害には対応できない。

## 9.5 外部保全のタイミング

Audit Event保存後、非同期で外部保全する。

処理フロー：

1. Audit EventをDynamoDBへ保存する。
2. 保存成功後、Hashを外部監査保全サービスへ送信する。
3. 外部保全の完了状態を管理する。
4. 送信失敗時は再試行する。
5. 外部保全が完了するまで保全未完了として扱う。

## 9.6 外部保全障害時のMemory制御

Severityに応じて段階的に制御する。

| Severity | 対応 |
|---|---|
| INFO | 通常動作を継続 |
| WARNING | 管理者へ通知し、再試行を継続 |
| CRITICAL | 重要なMemory更新を停止 |

追加方針：

- Conversation Historyなど影響を受けない機能は継続可能とする。
- 外部保全サービス復旧後、未保全イベントを補完する。
- 補完後に整合性検証を実施する。
- 必要に応じて管理者がMemory機能を再開する。

## 9.7 外部保全サービスの再起動

再起動後に未完了イベントを再照合・再処理する。

1. 外部保全サービス自身が保存状態を永続化する。
2. 再起動後に未完了・不整合イベントを検出する。
3. Alice側のOutboxと保全状態を照合する。
4. Event IDで重複登録を防止する。
5. 不足分を再送し、整合性を確認する。

## 9.8 外部保全データの保存先

独立したローカル永続ストレージを使用する。

- 外部保全サービス専用の永続ストレージを持つ。
- Docker Volumeなどを使用する。
- コンテナ再起動後もデータを保持する。
- AliceのDynamoDBとは別の保存領域にする。
- Event IDによる一意性を保証する。
- 将来別マシンへ移行できる構成にする。

## 9.9 外部保全データの保存範囲

Hashと検証に必要な最小限のメタデータだけ保存する。

| フィールド | 用途 |
|---|---|
| Event ID | イベント識別 |
| User ID | ユーザー識別 |
| Sequence | イベント順序 |
| Hash | SHA-256値 |
| Hash Algorithm | Hash方式 |
| Canonicalization Version | 正規化方式のバージョン |
| Timestamp | 発生日時 |
| Schema Version | イベント構造のバージョン |

Audit Event本体やMemory本文は保存しない。

## 9.10 外部保全データの不変性

外部保全データもAppend-Onlyとする。

- 保存済みレコードの更新・削除は禁止。
- 訂正が必要な場合は新しい保全イベントを追加する。
- Event IDの重複登録は禁止する。
- 物理削除は保持期間経過後の専用Cleanup処理に限定する。
- Cleanupの実行履歴も別途記録する。

## 9.11 保持期間

外部保全データはAudit Eventと同じ保持期間・削除条件にする。

| 対象 | 保持期間 |
|---|---|
| 通常イベント | 90日 |
| 重大イベント | 長期保持 |
| 未解決イベント | 解決まで保持 |

追加方針：

- Audit Eventと外部Hashの保持期間を連動させる。
- Audit Eventを削除する際は外部Hashも削除対象とする。
- 未解決・調査中イベントは両方とも削除しない。
- 削除処理は専用Cleanupで実施する。
- Cleanupの実行履歴を記録する。

## 9.12 外部保全の整合性検査

24時間ごとにDynamoDBと外部保全先を照合する。

検査項目：

- Event IDの存在
- Event IDの欠落
- Event IDの重複
- Hash値の一致
- Sequenceの一致

検査中の更新に備えてVersionとCheckpointを管理する。

## 9.13 外部保全データの不一致

不一致を検出した場合、自動修復せず、対象を隔離して管理者対応にする。

1. 不一致データを通常の監査参照から隔離する。
2. DynamoDBと外部保全先の両方のデータを保持する。
3. 関連するイベント範囲を調査する。
4. CRITICAL通知を管理者へ送る。
5. 管理者が信頼できる復元元を確認する。
6. 管理者が修復する。
7. 修復内容と判断根拠を新しいAudit Eventとして記録する。

---

# 10. 既存設計との連携

## 10.1 R-09との連携

以下の既存決定を維持する。

- DynamoDB On-Demand
- Audit PK / SK
- Transactional Outbox
- Event IDによる重複排除
- Outbox Retry最大5回
- 成功Outbox保持7日
- FAILED Outboxは解決まで保持
- Streamsをメイン経路とする
- Pollingをフォールバックとする
- Polling間隔5分
- 最大100件/回
- 最大4Shard並列
- Shard単位の分散ロック
- Eventサイズ上限64KB
- 超過時に切り捨てない

## 10.2 R-10との連携

- Audit欠落の検出
- Outbox状態との照合
- Sequenceの連続性確認
- 自動修復可能な場合のみ修復
- 修復前後の証跡保存
- Checkpointと再検証
- 未解決記録の保持

## 10.3 R-11との連携

- Audit保存障害の監視
- 外部保全サービスの稼働監視
- 24時間検証の監視
- Severityに応じた通知
- Feature Stateへの影響判定
- 監視障害の独立管理

## 10.4 R-13との連携

- Audit障害の通知
- CRITICAL優先
- 通知の重複排除
- Notification Workerによる非同期処理
- 未送信通知の保持と再試行

## 10.5 R-20との連携

- APIエラーとAudit Eventの責務分離
- Correlation IDによる関連付け
- Error Severityとの対応
- Retry制御との整合性
- 重大エラーの長期保持
- 未解決エラーの保持

## 10.6 横断設計①との連携

- Operation State
- Feature State
- Recovery State
- Worker State

これらの状態変更はBackendが管理する。

重要な状態変更は、業務データ・State History・必要なAudit Outboxを同一Transactionで確定する。

## 10.7 横断設計②との連携

- Transaction単位の原子性
- VersionによるOptimistic Locking
- Conditional Write
- Fencing Token
- Checkpoint
- Recovery Verification
- TTLとCleanupの役割分離
- 未解決データの保護

---

# 11. 実装時の重要な注意事項

## 11.1 User単位Sequenceの競合

User単位の厳密な順序保証を採用したため、同一Userのイベント発生頻度が高い場合、Sequence Counterへの競合が集中する可能性がある。

Optimistic LockingとRetryで対応するが、実装時には負荷評価が必要。

## 11.2 SequenceとOutboxの処理順序

Sequenceの採番とOutbox登録は同一Transactionで確定する。

そのため、Transaction失敗によるSequence欠番を発生させない。

ただし、Outbox処理失敗や配信遅延による後続イベントの待機は発生する。

## 11.3 StreamsとPolling

DynamoDB Streamsは保持期間に制約があるため、長期間の停止に備えてPollingによる補完を必須とする。

StreamsとPollingの双方で共通Claim機構を使用する。

## 11.4 Hash検証の限界

SHA-256単体では、攻撃者がAudit EventとHashの両方を書き換えた場合、その変更を検出できない。

外部保全サービスへのHash保存は、このリスクを低減するための仕組みである。

ただし、同一ホスト上に配置されたサービスは、ホスト自体が侵害された場合に同時に影響を受ける可能性がある。

## 11.5 外部保全サービスの独立性

ローカルコンテナとして独立させるが、同一ホスト内の分離だけで完全な独立性を保証するものではない。

将来的に別マシンへ移行できる構成とする。

## 11.6 Append-OnlyとCleanup

Audit Eventおよび外部保全データはAppend-Onlyとする。

ただし保持期間経過後の専用Cleanupは例外として許可する。

未解決・調査中の記録は削除対象から除外する。

## 11.7 外部保全未完了状態

DynamoDBへのAudit保存と外部保全の完了は別の状態として管理する。

Audit保存済みであっても外部保全が完了していないイベントは、保全未完了として追跡する。

---

# 12. 今後の設計で継続確認する事項

以下は決定済み方針を変更するものではなく、具体的な実装・詳細設計で確定する事項。

1. Audit EventとOutboxの具体的なDynamoDBキー設計。
2. Event IDの具体的な生成方式。
3. User単位Sequence Counterのキー設計。
4. Sequenceの確定処理とOutbox Workerの順序制御。
5. User単位の処理待機による性能影響。
6. OutboxのLease期間・Heartbeat間隔。
7. Outbox WorkerのClaim・Fencing Token更新仕様。
8. Audit EventのSchema Version移行方式。
9. Canonical JSONの具体的な正規化仕様。
10. SHA-256計算対象の厳密なバイト表現。
11. 外部保全サービスの具体的な実装技術・永続ストレージ。
12. 外部保全APIのエンドポイント・リクエスト・レスポンス仕様。
13. 外部保全サービスのローカルネットワーク接続制御。
14. 外部保全サービスのRetry・状態管理。
15. 外部保全サービスとOutboxの照合方式。
16. Audit Eventと外部HashのCleanup連携。
17. Audit保存障害・外部保全障害時のSeverity判定基準。
18. Audit EventとOperation / Recovery / Notificationの多対多の関連付け。
19. Hash不一致時の隔離データの参照・修復権限。
20. 外部保全サービスを別マシンへ移行する場合の認証方式。

---

# 13. 決定状況

| 対象 | 状態 |
|---|---|
| Q1〜Q10：Audit / Outbox基本設計 | 決定完了 |
| Q11〜Q14：Sequence管理 | 決定完了 |
| Q15〜Q16：配信方式 | 決定完了 |
| Q17〜Q18：Audit障害時の業務制御 | 決定完了 |
| Q19〜Q20：Auditデータ構造 | 決定完了 |
| Q21〜Q27：Hash・改ざん検知 | 部分決定（一般方針は決定済み。JCS_SHA256_V1等の具体候補は未承認） |
| Q28〜Q40：外部監査保全サービス | 決定完了 |

**横断設計③ Audit / Outbox Model：Q1〜Q40の基本方針は決定済み。Hash Version 1具体候補（JCS_SHA256_V1、JCS細則、Payload Schema V1）は関連設計資料上で未承認。**

本資料は横断設計③の決定事項を保存するためのものであり、Phase 2全体の設計完了を意味するものではない。

以降の設計・実装では、本資料の決定事項を前提とする。変更が必要な場合は、変更理由・影響範囲・関連するR項目を明示して記録する。



--------------


# Project Alice — Phase 2 設計決定事項統合版

- 対象：Phase 2 — Personal Memory
- 範囲：R-01〜R-20、横断設計①〜⑥（横断設計⑦・⑧は別資料を参照）
- 状態：決定事項と未決事項を併記。個別状態は各節および本書末尾の一覧を参照。Hash V1具体候補は未承認。
- 用途：実装・レビュー・後続設計への引き継ぎ

---

# 0. 基本アーキテクチャ

## 技術構成

| 項目 | 採用技術・方針 |
|---|---|
| Frontend | Flutter |
| Backend | Java / JDK 25 / Spring Boot 4.1.0 |
| Build | Maven 3.9.16 |
| Database | DynamoDB |
| Local Database | DynamoDB Local 3.3.0 / Docker Compose |
| AI Provider | 初期はOpenAI API |
| AI依存方針 | Alice CoreはOpenAIに直接依存しない |
| PC Agent | Python |
| Browser Automation | Playwright |
| Repository | Monorepo |
| Memory Search | KW_V1（Keyword Inverted Index） |
| Vector Store | 使用しない |

## 共通設計原則

1. ローカル環境での動作を基本とする。
2. データ整合性を優先し、不明な状態での削除・修復を禁止する。
3. 長時間処理・大量処理はOperationとCheckpointで管理する。
4. 状態変更はBackendが一元的に検証・確定する。
5. WorkerはBackendの状態管理ルールを迂回できない。
6. 重要な変更はTransactional Outboxを利用してAuditと連携する。
7. 再試行・Recovery・停止・再開を前提に設計する。
8. 不整合を推測で修復しない。信頼できる情報から再構築できる場合のみ自動修復する。

---

# 1. R-01〜R-20 要求・設計決定

## R-01 Operation Lifecycle

- Operationの状態遷移を管理し、全状態変更を記録する。
- Recoveryで確認した結果を正しい状態として反映する。
- UNKNOWNはRecoveryで確認する。
- PARTIAL_SUCCESSは未完了部分を再処理する。
- SUCCESSと恒久的FAILEDは終端状態とする。
- CANCELLEDも独立した終端状態とする。
- 終端状態への遷移から90日間保持する。
- Retryは最大5回。上限到達後は管理者対応とする。
- Operationの状態履歴を90日間保持する。

## R-02 Idempotency

- Idempotency Keyの有効期間は90日。
- 同一Key・異なるRequestは拒否する。
- 重要フィールドを比較して同一Requestか判定する。
- 初回登録はConditional Writeを利用する。
- OperationとIdempotency KeyをTransactionで登録する。
- 重複Requestには既存Operationを返す。
- Response失敗時は既存Operationを取得して結果を確認する。
- DynamoDB TTLとアプリケーション側の期限判定を併用する。
- スコープはユーザー単位とする。

## R-03 Distributed Lock

- DynamoDBによるユーザー単位の分散ロックを使用する。
- Lease：60秒。
- Renew：20秒間隔。
- Owner IDとFencing Tokenを利用する。
- 書き込み時に所有権を検証する。
- Lock取得待ち時間は最大30秒。
- Recoveryを通常処理より優先する。
- LockはVersion検証の代替にしない。

## R-04 Feature State

- ユーザー単位でACTIVE / RECOVERING / DISABLEDを管理する。
- 重大な不整合がある場合はMemory機能を停止する。
- RECOVERING時の通常Memory APIはHTTP 503。
- DISABLED時の通常Memory APIはHTTP 423。
- 自動Recoveryは最大5回。以降は管理者対応。
- 管理者による手動再開時はRecovery回数をリセットする。
- Memory停止中もConversation Historyの保存と通常会話は継続可能。
- Memoryの書き込み・再処理・Automatic Captureは禁止。
- 過去ConversationのMemory再処理は禁止。
- 停止中の明示的な「覚えて」要求は、Recovery完了後に再依頼してもらう。
- RECOVERING中は明示的なMemory登録を受け付けず、再依頼を案内する。

## R-05 Recovery

- Exponential Backoff + Equal Jitter。
- 初回待機5秒、最大60秒。
- 恒久エラーは自動Retryを停止する。
- Retry回数はRecovery全体で管理する。
- 全体Timeoutは15分。
- Timeout時はUNKNOWNとして検証する。
- Backend再起動後は保存状態を確認し、未完了処理のみ再開する。
- Operation終端状態と整合性の両方を確認する。
- Recovery失敗時はFeature StateをDISABLEDにする。

## R-06 Cancellation

- 実行開始前、および安全に停止できる実行中処理をキャンセル可能とする。
- キャンセル要求を記録し、安全な境界で停止する。
- CANCELLEDを終端状態として扱う。
- 部分実行済みの場合はPARTIAL_SUCCESSとしてRecoveryで検証する。
- CANCELLEDのOperationは再実行せず、新規Operationを作成する。
- 作成者または管理者がキャンセル可能。
- 通常完了との競合はDynamoDB Conditional Writeの先着で確定する。
- キャンセル要求に有効期限を設けない。
- 60秒で停止確認できない場合はUNKNOWNとし、強制終了せずRecoveryで検証する。
- Recovery中のキャンセル要求は拒否する。
- 要求・拒否・理由・Timeout・状態遷移を記録する。

## R-07 Relation Consistency

- 原則Transactionで更新し、上限を超える場合はOperationとRecoveryで管理する。
- Relationはチャンク分割して処理する。
- 一意性とOperation単位の更新済みマーカーを管理する。
- 欠損した片側Relationは正当性を確認できる場合のみ修復する。
- Optimistic LockingとVersion検証を使用する。
- 論理削除後、物理削除する。
- 論理削除済みRelationは通常参照から除外する。
- MemoryのACTIVE状態を確認してRelationを作成する。
- 削除との競合はTransactionで制御する。
- 24時間ごとに整合性検査する。
- 孤立Relationは検出し、根拠がある場合のみ修復・削除する。
- 大量処理はCheckpointを保存し、再起動後に再検証する。
- 通常検索はEventually Consistent Read、最終確認はStrongly Consistent Read。
- 一時エラーはRetry、恒久エラーは管理者通知。

## R-08 Recovery Verification

- 対象データと直接関連するデータを検証する。
- DynamoDBから再取得し、業務ルールに基づいて検証する。
- 最大5回の修復・検証。上限到達後はDISABLED。
- Strongly Consistent Readを利用する。
- 修復前後の差分・検証結果・Retry・実行者を保存する。
- 不整合の種類に応じて自動Recoveryまたは手動対応へ振り分ける。
- Recovery OperationとFeature StateをTransactionで管理する。
- 競合時は再取得・再検証する。
- 証跡保存が完了するまでACTIVEに戻さない。
- 検証証跡は90日間保持する。

## R-09 Audit Capacity

- DynamoDB On-Demandを採用する。
- Audit PK：`USER#<userId>#AUDIT#<yyyyMM>`
- Audit SK：`<timestamp>#<auditId>`
- 重要AuditはTransactional Outboxで業務データと同一Transactionに保存する。
- 重要AuditにはOperation、Memory、Relation、Recovery、Feature State、認証・権限などの変更を含む。
- OutboxはEvent IDで重複排除する。
- Streamsを主経路、PollingをFallbackとする。
- Outbox Retryは最大5回。失敗はFAILEDとして保持し管理者通知する。
- 成功Outboxは7日保持、FAILEDは解決まで保持する。
- Shard数は初期8。
- `hash(eventId) % 8`でShardを決める。
- Pollingは5分間隔、1Shard最大100件、最大4Shard並列。
- Shard単位の分散ロックを利用する。
- Audit Event・Outboxともに最大64KB。
- 64KB超過時は切り詰めず、関連業務処理を失敗させる。
- Throttlingなどの一時エラーはBackoff + Jitterで最大5回Retryする。

## R-10 Audit Gap

- Outbox状態とユーザー単位Sequenceで欠損を検出する。
- Sequence CounterとOutbox登録をTransactionで行う。
- 登録時の即時検査と24時間ごとの全体検査を行う。
- Outboxまたは信頼できる記録から再構築できる場合のみ自動修復する。
- 欠損検出・調査・修復・検証履歴を保存する。
- 修復前にOutbox状態を確認する。
- Checkpointを保存し、中断後に再開する。
- 重要な欠損や完全性を保証できない場合はCRITICAL。
- 大量欠損・長時間未解決・管理者対応が必要な場合はWARNING。
- 一時遅延・自動修復成功・誤検知はINFO。
- CRITICAL時は影響範囲に応じてMemoryを停止する。
- 管理者がAudit復旧と整合性検証を確認してからACTIVEに戻す。

## R-11 Audit Monitoring

**Phase 2適用範囲：** 高度なMetric収集、統計的異常検知、Dashboard、詳細な監視設定管理は後続Phaseへ移す。基本のAudit完全性、重大な異常の安全停止、未解決状態の保持およびR-13の必須通知はPhase 2で維持する。

- Outbox/Audit整合性、DynamoDBエラー率・Throttling・Latency・リソースを監視する。
- 1分ごとにメトリクスを収集し、重要イベントは即時検知する。
- メトリクス履歴はDynamoDBに90日保持する。
- 1分単位で平均・最大・最小・件数・エラー率・Latencyを記録する。
- 固定閾値を先に導入し、統計的変化検知は補完とする。
- 初期値は設定ファイル、管理者変更値はDynamoDBで管理する。
- 閾値変更は権限確認・範囲検証・履歴記録を必須とする。
- CRITICALは単発超過、WARNINGは3回連続、INFOは記録のみ。
- CRITICALは即時通知、WARNINGは通常通知、INFOはログのみ。
- 通知は状態変化時のみ。
- Recovery判定は3回連続正常を基本とする。
- 3回連続メトリクス欠損はMonitor Fault。
- 監視異常の範囲・重要度に応じてMemoryを停止する。
- 監視復旧は3回連続正常＋整合性確認。Memory停止中は管理者が復帰させる。
- 分散ロックと実行時刻の重複排除を利用する。
- 失敗したメトリクス保存は最大5回Retryし、未保存データを保持する。

## R-12 Operation Cleanup

**Phase 2適用範囲：** Cleanup対象はPhase 2で実装するOperation、History、Binding、Memory、Relation、Preference、KW_V1関連データに限定する。未解決Operation / Recovery / Hold / Restore依存を削除しない条件、Fencing、再開、削除後検証は維持する。Phase 2に存在しない将来Data TypeのCleanupは後続Phaseで追加する。

- DynamoDB TTLと定期Cleanupを併用する。
- 終端状態・完了日時・整合性を確認して削除する。
- 24時間ごと、1回最大500件。
- 論理削除とConditional Writeを利用する。
- 削除対象の再検証とCheckpointで再開可能にする。
- Retry最大5回。上限到達後は管理者通知。
- Auditに開始・終了・ID・件数・失敗・Retry・Skipを記録する。
- ユーザー単位ロックと範囲Checkpointを利用する。
- 古いデータを優先し、蓄積量に応じて処理速度を調整する。
- 物理削除直前にStrongly Consistent ReadでTTL・終端状態・Version・関連削除を確認する。
- 削除後にOperation消失・孤立データ・件数を検証する。
- 通常処理を優先し、負荷に応じてCleanupを抑制・停止する。
- 管理者による停止・再開を可能にする。
- リスク時は自動停止する。
- 1回最大15分。安全な境界で停止し、次回に再開する。
- 保護対象を削除しない。
- 保持期間は90日。

## R-13 Recovery Notification

**Phase 2適用範囲：必須。** Notification Outbox / WorkerはBackend内で実行する。通知対象、Severity、Recipient別送信状態、Recovery ID + Event IDによる重複排除、最大5回Retry、未送信・未解決状態の保持、Pending / Stale検査、Transactional Outbox、Claim / Lease / Fencing、Streams / Polling等の既存要件を維持する。通知チャネルの具体方式は別途設計する。R-14の独立Workerプロセス・Runtime化・高度Resource Isolationは後続Phase。

- 通知対象を内容・Severityで決める。
- 通常の自動Recoveryは管理者向け、ユーザー操作・DISABLEDはユーザーにも通知する。
- 軽微な内部修復はログのみ。
- Recovery開始・重大変更・終了時に通知し、毎回のRetryは通知しない。
- ユーザー向けと管理者向けで内容を分ける。
- Recovery ID＋状態変更Event IDで重複排除する。
- 受信者ごとに送信状態を管理する。
- Retry最大5回。未送信は保持し、管理者による再送を可能にする。
- イベント順序を保ちつつ高Severityを優先する。
- 24時間以内の送信を目標とする。
- 24時間超過後はCRITICALのみ自動送信継続、WARNING/INFOは保留して管理者対応。
- 履歴90日、未解決未送信は解決まで保持する。
- 専用DynamoDBテーブル、Transactional Outbox、Streams、Polling、独立Workerを利用する。
- Claim・Lease・Fencing・宛先Idempotency Keyを利用する。
- Severity別Backoff、最大5回。未知エラーは一時エラーとして扱う。
- Pending・Stale状態を定期検査し、宛先との不整合を検出する。

## R-14 Runtime Isolation

**Phase 2適用範囲：** Backendとは別プロセスの独立Runtime、個別Resource上限、独立Lifecycle等は後続Phaseへ移す。Phase 2でもBackend内Workerの永続状態、Lease/Fencing、Checkpoint、Backend再起動後の照合・安全な再開はR-01/R-05に従って必須とする。

- WorkerはBackendと別プロセスにする。
- Worker種別ごとに独立停止・再起動できる。
- CPU・Memory・Concurrency・Queueに上限を設ける。
- 再起動時はCheckpoint・状態・所有権・整合性を検証する。
- Worker種別ごとに優先順位・Timeoutを設定する。
- Timeout時は警告・安全停止・Checkpoint保存を行う。
- Lifecycle・状態・Retry・Checkpointを記録する。
- HeartbeatとDynamoDB接続・Queue状態を監視する。
- Schema VersionでBackend/Worker互換性を管理する。
- 更新時は新規受付停止、安全停止、旧Worker停止確認後に新Workerを起動する。
- Least Privilegeを適用し、Worker単位の権限・ユーザースコープを検証する。
- Circuit Breakerを利用する。
- 再起動上限到達後は管理者承認を要求する。

## R-15 Management UI

- Memory停止中でもRecovery・再起動・Auditなどの管理機能は利用可能。
- 通常Memory変更は停止中に許可しない。
- 操作単位の権限・再認証・理由入力・Auditを適用する。
- Operation対象、Recovery開始・停止・Retry・Checkpoint・結果を表示する。
- 一括操作は対象範囲を確認する。
- 安全条件を迂回する機能は提供しない。
- 閲覧権限は最小限とし、全データ閲覧は追加権限・再認証・理由・Auditを要求する。
- 既存のOperation/Recovery/Auditを横断検索し、重複保存しない。
- UIはローカルAlice環境内で利用する。
- CLIも同一の権限・状態・Auditルールを利用する。
- データは初期状態でマスクする。解除には再認証・理由・Auditが必要。
- セッション期限・自動Logout・再認証・強制Revocationを管理する。
- 操作時に最新Versionを確認し、競合時は表示・再確認する。
- Undo可能ならUndo、不可ならCompensating Actionを利用する。
- 検索・ページングはBackend Cursor方式。
- JSON/CSV Exportは権限・マスキング・理由・Auditを必須とする。
- 操作・アクセス履歴は90日保持する。

## R-16 Memory Preferences

- Preferenceは個別項目として管理する。
- 変更前後・時刻・理由・Sourceを記録する。
- User/Alice/Adminの権限と編集可能範囲を分離する。
- 明示的なユーザー発言は自動更新可能。推論はユーザー承認を要求する。
- 自動解決可能な矛盾は解決し、曖昧な矛盾だけ確認する。
- 古いPreferenceは再確認し、自動削除・無効化しない。
- Preference利用時は確認結果を反映する。
- 論理削除後、Relation・Index・Cacheを含めて物理削除する。
- 再登録可否は削除理由・Source・ユーザー承認で判断する。
- Backupは独立して管理する。
- 検索時はIntent・関連性・有効性・矛盾・再確認状態を評価する。
- 明示的Preferenceは推論より優先する。
- Preference専用Context BlockにConfidence・Source・Validityを含める。
- Token Budgetでは関連性・Confidence・重要度で優先する。
- 除外項目も記録し、必要時に再取得できるようにする。
- 更新時はCache/Versionを無効化し、生成中の競合は再取得・再生成する。
- 送信済み外部Requestは置き換えない。
- Optimistic Versionを利用し、未解決の矛盾は確認する。
- 再確認周期は種類ごとに設定可能。
- 無回答時は一定期間再質問を抑制し、Preferenceは保持する。
- Restore時は項目単位でVersionと更新日時を比較する。

## R-17 Backup / Restore

**Phase 2適用範囲：** 手動による暗号化Memory Backupと手動によるMemory Restoreのみ。Archiveはローカル保存し、ユーザーが外部保管する。自動Backup、Cloud Backup、NASへの自動二重保存、Cloud Sync、マルチデバイス同期、Conversation History BackupはPhase 2対象外として後続Phaseへ移す。日次・月次の自動実行、Retention世代運用、定期検証は後続Phaseの自動Backup運用要件とする。手動操作に必要な暗号化、Archive検証、Restore前後の整合性・権限制御・失敗時保護はPhase 2で維持する。

- 対象：Memory・Relation・Preference・KW_V1 Index・Index Spec Version。
- 日次30世代、月次12世代。
- ローカル＋外部の二重保存。
- AES-256暗号化。
- 日次Full Snapshot＋Differential。
- Snapshot中の変更はChange Logで補完する。
- Restoreはユーザー単位、データ種別単位に対応する。
- Restore前の状態をBackupし、Rollback可能にする。
- Restore対象ユーザーのMemoryを停止する。Conversation Historyは継続可能。
- 他ユーザーの処理は継続する。
- Restore後はRecovery Verificationを実施してからMemoryを再開する。
- Backup生成時・保存後・定期的に検証する。Restore Testは行わない。
- Retry最大5回。
- 最終成功したローカル＋外部保存・検証から設定期間経過後にMemory書き込みを停止する。
- 初期猶予期間は7日。管理者が範囲内で変更可能。
- Restore中は対象ユーザーのMemory読み書き・検索を停止する。
- Generation Pointerを切り替え、通常検索はActive Generationのみを参照する。
- 旧Generationは成功Restore後90日間保持する。
- BackupとRestoreは独立したOperation Lifecycleを持つ。

### Backup / Change Log

- Change Logを専用管理する。
- Memoryの追加・更新・削除と同一Transactionで記録する。
- Change IDで重複排除する。
- 対応するBackup Generationが復元可能と検証されるまで保持する。
- Snapshot・Differential・Manifestを分離する。
- DifferentialはINSERT / UPDATE / DELETEと対象ID・Version・Sequence・変更内容を保持する。
- RestoreはChange ID重複排除とVersion/Sequence検証を行い、Checkpointで再開する。
- 月次Backupも独立Full Snapshotとする。
- Backupはローカル保存後、非同期で外部保存する。
- 両方のChecksum検証が完了するまで二重保存成功としない。
- 外部保存はStorage Interfaceで抽象化する。
- 初期外部保存先は別LAN機器/NASのFilesystem Mount。
- 一時ファイルに保存し、サイズ・Checksum検証後Atomic Renameする。
- Key Storeは独立コンポーネントとする。
- Master Key（KEK）＋GenerationごとのDEKを使用する。
- AES-256-GCMを採用する。
- Offline Key Backupを別媒体・別場所に保存する。
- Recovery Passphraseは管理者が設定し、システムには保存しない。
- KDFはArgon2id。
- Master Keyは90日ごと、および緊急時にRotationする。
- RotationはDEKのRewrapで行い、旧Keyは移行・検証完了まで保持する。
- Backup全体を24時間ごとに検証する。
- Backup失敗は最大5回Retryし、FAILEDは管理者対応まで保持する。
- CleanupはRestorable Generationと依存関係を確認してから実施する。

## R-18 Explicit Re-registration UX

- 再登録時に元内容・削除理由・履歴を表示する。
- 承認は1項目単位。
- Memory Versionが変わるまで承認を有効とする。
- 未完了Requestがあれば同じRequestを返し、承認を共有する。
- 完了済みなら結果を返す。
- 理由・代替手段・条件を説明する。
- 新しいMemory IDを発行し、旧IDと履歴リンクを保持する。
- 有効な旧Relationのみ再作成し、検証する。
- Memory・Relation・Indexの整合性確認後に検索可能にする。
- Request・Approval・ID・Relation・Index・検証・失敗・RecoveryをAuditする。
- Checkpointで再開し、再開時に再検証する。
- 競合時はR-16に従う。
- Retry最大5回。承認とCheckpointを保持して通知する。
- 90日以内は再登録可能。
- 90日経過後は旧データを復元せず、削除履歴を参考に新規作成する。

## R-19 Recovery Conversation

**Phase 2適用範囲：** Recovery専用の一時会話領域、Conversation Merge、専用UI等は後続Phaseへ移す。通常Conversation継続とRecovery中のMemory安全停止・再要求案内など、R-04/R-05で定める基礎動作はPhase 2で維持する。Conversation History BackupはPhase 2対象外。

- Recovery中も会話は継続する。
- Recovery状態をUIに表示する。
- Memory関連要求は記録し、Recovery完了後に再依頼を案内する。
- Recovery前のMemory Contextは整合性確認できた場合のみ利用する。
- Recovery中の会話履歴はMemory候補として再評価し、ユーザー承認後に登録する。
- 生成中にMemory Contextを再検証し、確認できない場合は安全なContextで再生成する。
- Recovery開始・Memory機能利用時に通知する。
- Recovery中の会話は一時領域に保存し、Recovery状態・Operation IDと関連付ける。
- 通常Conversation HistoryへのMerge成功後に一時データを削除する。
- Merge失敗時は保持しRetry/Recoveryする。
- Retry最大5回。
- メッセージID・Conversation ID・Sequence・Content Hashで重複排除する。
- Mergeは発生時刻＋Sequence順。
- 通常会話との競合を検出し、Commit前に順序を再検証する。
- 削除・訂正要求は直ちにQuarantineし、Recovery完了後に適用・検証する。
- Conversationデータは暗号化し、Key管理を分離する。
- 通常アクセスはユーザーとAliceに限定する。
- Admin閲覧は明示的権限・再認証・理由・範囲・内容Auditを要求する。
- Recovery会話は通常Conversation History Backupに含める。
- 容量上限到達時は警告・新規保存制限を行い、既存データを削除しない。
- 完了条件はMerge・削除・訂正・重複・欠損・順序・件数・Checkpoint・Backup・Auditの全検証。

## R-20 API Error Contract

- 共通Error Response：`code`, `message`, `requestId`, `timestamp`, `details`, `retryable`。
- Backend全体でError Code Registryを一元管理する。
- Error Code形式：`DOMAIN_CATEGORY_NUMBER`（例：`MEMORY_VALIDATION_4001`）。
- HTTP Statusとの対応を中央管理する。
- Admin向け詳細情報は通常Responseから分離し、権限で制御する。
- `retryable`は一時/恒久エラー、Operation状態、Idempotency、Retry上限を考慮する。
- ValidationはField単位のErrorを返す。Nested Inputも対応する。
- Error LogにはUser ID・Correlation ID・Retry履歴を含め、機密情報をマスクする。
- Severity：INFO / WARNING / ERROR / CRITICAL。
- Client表示はError・操作Context・権限・Recovery状態に応じて変える。
- Error Codeとパラメータを返し、Client側でローカライズする。
- Correlation IDはAPI・Operation・Worker・Recovery・Notificationを親子関連付けする。
- Retry推奨時間とHTTP Retry-Afterを返す。
- API Errorを記録し、関連Operation・Recovery・権限変更・状態遷移と関連付ける。
- 重要Auditと通常Operational Logを区別する。
- Backward Compatibility・Deprecation・Migration Noticeを管理する。
- Unknown Error Codeは安全に処理し、Backendへ記録・報告する。
- Error Stormは集約・重複抑制し、重要記録を保護する。
- Error傾向分析・閾値検知はR-11 Monitoringと連携する。
- 通常Errorは90日、重大Errorは長期保持。未解決・調査中は解決まで保持する。

Phase 2 Human Identity / Privacy Errorは既存RFC 9457 Responseと中央Registryを使い、Device Credential Errorと区別する。

| Error Code | HTTP | 条件 | Severity | Retryable | Client Action |
|---|---:|---|---|---:|---|
| `SECURITY_AUTHENTICATION_4010` | 401 | Human Session欠落・不正・失効・期限切れ | WARNING | false | `REAUTHENTICATE` |
| `SECURITY_AUTHORIZATION_4030` | 403 | OWNER ActionまたはUSER Scope不許可 | WARNING | false | `NONE` |
| `PRIVACY_PERMISSION_4030` | 403 | Permission absent / DENIED / REVOKED | WARNING | false | `REVIEW_PRIVACY_PERMISSION` |
| `SECURITY_AUTHORITY_5030` | 503 | Session / Permission authorityを検証不能 | ERROR | true | `RETRY_LATER` |

Responseは内部理由・他User Resourceの存在を開示しない。`SECURITY_AUTHORITY_5030`では外部送信を実行しない。これらのError Codeは`docs/integrated/api-design.md` §38.16のStatus / Retryabilityと一致させる。

---

# 2. 横断設計① State Management

## Q1〜Q10 決定

1. **状態ドメイン分離**：Operation State / Feature State / Recovery State / Worker Stateを独立管理する。
2. **Backend中央管理**：Backendが状態遷移を検証・確定する。Workerは状態変更を要求・報告する。
3. **Transaction優先**：関連状態は可能な限り単一DynamoDB Transactionで更新する。上限超過時は段階処理＋Checkpoint。
4. **競合防止**：Version＋Conditional Write＋Fencing Tokenを利用する。
5. **Current StateとHistory分離**：現在状態とState Historyを別管理し、相互リンクする。
6. **状態履歴原子性**：State変更とState Historyを同一Transactionで保存する。重要イベントのみAudit Outboxへ。
7. **不正遷移拒否**：Backendが不正遷移を拒否し、Actor・Reason・Target・Current Stateを記録する。
8. **遷移ルール固定**：遷移グラフはBackendコードで管理し、自動テストする。
9. **状態Commit優先**：状態変更を先に原子的にCommitし、外部処理はOutbox経由で非同期実行する。
10. **Outboxが起動要求の正**：Worker起動要求はOutboxを正とし、未処理要求を再配信する。要求状態と実行状態（REQUESTED / RUNNING）を分離する。

## アーキテクチャ

1. Backendが状態遷移を検証する。
2. Current State・State History・必要なAudit Outbox・Execution OutboxをTransactionで保存する。
3. Commit後、Streams/PollingでWorkerへ配信する。
4. Worker結果をBackendがVersion・Owner・Fencing Token・遷移合法性で検証する。
5. OutboxはAt-least-once配送。Claim・Lease・Fencing・Idempotencyで重複実行を防ぐ。

---

# 3. 横断設計② DynamoDB Consistency Model

## Q1〜Q20 決定

1. **Transaction最小化**：原子性が必要な最小単位だけTransactionにする。大規模処理はOperation/Recoveryで分割。
2. **固定チャンク**：固定件数を基本にする。ただしDynamoDB上限を超える場合は安全のため分割する。
3. **Relation Chunk**：標準50件。Transaction全体は100 Items・4MB以内。
4. **公開制御**：全チャンク完了まで通常読み取りから除外する。Recovery/Admin専用経路は利用可能。
5. **Checkpoint**：成功した各Transaction直後に保存し、可能ならデータ更新と同一Transactionに含める。
6. **Idempotency**：Chunk ID＋Operation ID＋Target Versionで重複適用を防ぐ。データ・完了マーカー・Checkpointを原子的に保存。
7. **競合処理**：最新状態を再取得し、Operationの有効性を再評価する。
8. **Error分類**：Version不一致・Conditional Failure・競合・Throttling・恒久エラー・未知エラーを分類し、適切に再評価・Retry・停止する。
9. **Operation完了**：全チャンク完了＋件数・重複・欠損・Relation検証後に完了する。
10. **最終Commit**：Version・検証証跡・Worker所有権・Fencing Token・更新中フラグを最終Transactionで確認し、SUCCESS・History・公開状態を確定する。
11. **Read Consistency**：通常Memory Search候補・通常RelationはEventually Consistent。状態・Recovery Verification・最終権限・更新後検証はStrongly Consistent。GSIはStrongly Consistent Read不可。
12. **Concurrency**：Optimistic Lockingを標準とし、長時間・複数レコード排他が必要な処理だけ分散Lockを使う。
13. **削除Lifecycle**：Memory/Relation/Preferenceは論理→物理。Operationは終端・保持期限確認。State History/AuditはRetentionと未解決状態。Outboxは処理・解決状態。BackupはGeneration/復元可能性。
14. **論理削除参照**：通常検索・会話から除外。Recovery/Audit/再登録/Adminは専用条件と権限で参照。
15. **Memory/Index**：可能な限りMemoryとKW_V1 Indexを同一Transactionで更新。大規模更新はOperation/Checkpoint。
16. **Index公開状態**：INDEX_UPDATING / VERIFICATION / ACTIVEで管理し、ACTIVE以外は通常検索から除外。
17. **Index再構築**：Memoryを正としてKW_V1 Indexを再計算し、差分だけ修復する。Memory Version・Index Spec Version・Operation ID・Fencing Tokenを検証。
18. **検証頻度**：更新時＋24時間ごとの全体検査。
19. **Stale検証防止**：検査開始時Versionを記録し、修復直前に再検証する。変更されていれば最新状態を再検査。
20. **完了条件**：不整合解消・再検証成功・Checkpoint・Audit保存。

---

# 4. 横断設計③ Audit / Outbox Model

## Audit EventとOperational Log

- Audit EventとOperational Logを完全に分離する。
- Audit Eventは専用DynamoDBテーブルで管理する。
- Audit EventはAppend-only。通常更新・削除は禁止し、専用Retention Cleanupのみ許可する。
- PK：`USER#<userId>#AUDIT#<yyyyMM>`
- SK：`<timestamp>#<auditId>`

## Transactional Outbox

- 重要業務データとOutboxを同一Transactionで保存する。
- Event IDで重複排除する。
- Outbox状態：PENDING / PROCESSING / COMPLETED / RETRY_WAIT / FAILED。
- Claim＋Lease＋Fencing＋Heartbeatを利用する。
- OutboxとAuditの配送はAt-least-onceを前提にする。
- Outbox処理は最大5回Retry。
- Audit保存失敗はOutbox・R-10 Gap Reconciliationで回復する。
- Audit保存後の外部Hash保存は非同期とする。

## Sequence

- ユーザー単位のStrict Sequenceを採用する。
- CounterとOutbox登録を業務Transactionに含める。
- 単一ユーザー内のCounter競合は許容する。

## 配送

- Streamsを通常配送、PollingをFallbackとする。
- Polling：5分間隔、1Shard最大100件、最大4Shard並列、初期8 Shards。
- Streams/Polling共通のClaim方式を利用する。

## サイズ制限

- Audit Event最大64KB。
- 64KBを超える場合は切り詰めず、関連業務処理を失敗させる。

## Hash Preservation

- Hash ChainではなくEvent単位SHA-256を採用する。
- Canonical JSONへ正規化してHashを計算する。
- 外部保存サービスはHash＋最小限のMetadataのみ保持し、Event本体は保存しない。
- 外部保存はAudit保存後に非同期実行する。
- 外部保存状態はAudit保存状態と分離する。
- 外部サービスは別プロセス/コンテナ＋永続Volume。
- 初期はローカルネットワーク限定、サービス認証なし。
- 同一ホスト管理者への耐性は独立環境より低いことを認識する。
- Hash不一致は隔離し、推測修復しない。管理者が信頼できる正本を選択し、理由を記録する。
- 24時間ごとに全体照合する。

---

# 5. 横断設計④ Audit Event Association Model

## Q41〜Q50 決定

41. **関連ID**：Primary ID＋Related ID List。主Operation/Recovery IDと、既知の関連Operation/Worker/Notification IDを記録する。
42. **後続関連**：Event作成時に既知のIDのみ記録する。後から判明した関連は新規Audit Eventで記録し、既存Eventを変更しない。
43. **逆引き**：Operation/Recovery/Correlation IDの逆引きIndexを持つ。
44. **Admin横断検索**：全ユーザー横断検索は専用権限・再認証・理由・検索条件・Actor・時刻・結果範囲を記録する。Event内容閲覧は別権限。
45. **順序**：ユーザー単位Sequenceを維持する。複数ユーザー検索ではユーザーごとに順序を保ち、異なるユーザー間のSequenceを比較しない。
46. **参照不整合**：欠損参照・逆引きIndex不整合を検出・記録し、Recoveryで処理する。推測修復は禁止。Retentionによる期限切れは不整合ではない。
47. **検証**：登録時と24時間ごとに全体検査。Checkpoint・Recovery Verification対応。
48. **Index配置**：Audit Eventテーブル内にGSIを配置。GSIはEventually Consistent、最終確認はBase TableのStrongly Consistent Read。
49. **GSI分割**：Operation ID / Recovery ID / Correlation IDごとにGSIを設け、User IDをキーに含める。
50. **Schema確定**：

- Event ID
- User ID / User Sequence
- Event Type / Severity / Actor
- Target Type / Target ID
- Operation ID / Recovery ID
- Correlation ID
- Related IDs
- Timestamp / Schema Version
- Payload / Hash

検索はOperation/Recovery/Correlation GSI。登録時と24時間ごとに検証し、不整合はRecoveryで処理する。AuditはAppend-only。

---

# 6. 横断設計⑤ Backup / Restore Model

**Phase 2適用範囲：** 手動暗号化Memory Backup / Restoreのみ。Archiveはローカル保存し、ユーザーが外部保管する。自動Backup、Cloud Backup、NASへの自動二重保存、複数端末同期、Conversation History Backupは後続Phaseへ移す。手動Archiveの暗号化・検証、Restore安全性および権限制御は維持する。ユーザーが利用する外部保管先の具体仕様は関連API契約に従い、独断で固定しない。

## Q1〜Q10：Snapshot / Differential

1. 短時間の書き込み境界＋Change Historyを採用する。Snapshot基準Version/Sequenceを記録し、その後の変更をChange Logで補完する。
2. Change LogはMemory変更と同一DynamoDB Transactionで保存する。Change ID・対象ID・Type・Version・Sequence・Data・Timeを記録する。
3. Change Logは対応Backup GenerationがRestorableと検証されるまで保持する。
4. DynamoDB PITR/ExportではなくApplication-managed Logical Snapshotを採用する。DynamoDB Local対応を優先する。
5. Backup対象はMemory・Relation・Preference・KW_V1 Index・Index Spec Version。Operation/Audit/Outbox/Conversation History/Worker Stateは対象外。
6. Snapshot / Differential / Manifestを分離する。
7. DifferentialはINSERT / UPDATE / DELETE、対象ID、Before/After Version、Sequence、変更Data、Timestampを保持する。
8. Restoreは全DifferentialをSequence順に適用し、Change ID重複排除・Version/Sequence検証・Checkpointを利用する。
9. 日次Full Snapshot固定。Differential量による追加Snapshotは行わない。
10. 月次Generationも日次参照ではなく独立Full Snapshotとする。

## Q11〜Q20：保存・暗号化・Key

11. Local保存後に外部へ非同期Copy。Local/External状態を個別管理し、両方のChecksum検証後にDual Save成功とする。
12. Storage Interfaceを抽象化。初期External Targetは別LAN機器/NAS。
13. 初期External StoreはFilesystem Mount。将来SFTP/HTTP/Cloudへ拡張可能。
14. Temp Fileへ書き込み、Size/Checksum検証後にAtomic Rename。Manifest確定。NASのAtomic Rename特性を検証する。
15. Key Storeは独立Component。OS非依存、将来KMS移行可能。
16. Master Key（KEK）＋GenerationごとのDEK。AES-256-GCM。ManifestにはWrapped DEK/Key Versionを保存。
17. Offline Recovery Key Backupを別媒体・別場所に保管。通常Backup Workerから分離し、管理者操作・Audit・定期検証を行う。
18. Recovery Passphraseは管理者設定。Passphrase自体は保存しない。忘れた場合の復旧保証なし。
19. KDFはArgon2id。Random Salt・Version・Parameterを管理する。
20. Master Key RotationはDEK Rewrapで実施し、旧Keyは移行・検証完了まで保持する。

## Q21〜Q30：運用・保持・Restore

21. Master Keyは定期＋緊急Rotation。
22. 定期Rotationは90日ごと。
23. Backup生成時・Local保存後・External保存後・定期的に、Decrypt/Read/Structure/Consistency/Manifestを検証する。Restore Testは行わない。
24. 全保存Backupを24時間ごとに検証。日次/月次ともChunk・Checkpoint対応。
25. Retry最大5回。恒久エラーは停止し、FAILEDを保持して管理者対応。
26. 最後の成功したDual Local+External SaveとVerificationから設定期間を経過したらMemory書き込みを停止する。Conversation Historyは継続。
27. 初期猶予期間7日。管理者が安全範囲内で変更でき、Auditを記録する。
28. RetentionとRestorability/Dependencyを検証してから削除。未解決Backup/Restore Generationは削除しない。
29. Restoreはユーザー単位が基本。Data Type単位の部分Restoreも可能だが、依存データが必要なら含めるか拒否する。
30. Restoreは一時領域に展開し、事前Backup・検証後に切り替える。失敗時は現行データを維持する。

## Q31〜Q40：Restore制御・完了

31. Restore中は対象ユーザーのMemory Read/Search/Updateを停止する。Conversation Historyと他ユーザーは継続。
32. Checkpointから再開するが、状態・Version・所有権・Fencing・Integrityを再検証する。無効ならRecovery。
33. Auto Rollbackを行う。切替前は旧データを保持し、切替中はPre-Restore Backupから復旧。Rollback後もRecovery Verification。Rollback失敗時はDISABLED/Admin。
34. Restore対象と関連データのMemory・Relation・Preference・KW_V1・件数・重複・欠損・Version・Sequence・Manifest・Checksum・Encryptionを検証する。最終確認はStrongly Consistent Read。
35. 完了条件：Snapshot/Diff適用・全検証・Recovery Verification・Audit/State History保存・Feature State ACTIVE。
36. Adminのみ実行可能。再認証・理由・対象User/Generation/Data Type・最終確認・Audit必須。
37. Restore前に現行状態をLocal/ExternalへBackupし、検証してからRestore開始。
38. Generation Version Pointer方式。Active Generationをユーザー単位でConditional Update。通常検索はActive Generationのみ参照し、旧GenerationはRollback用に保持。
39. Restore成功後、旧Generationを90日保持。未解決なら延長。Cleanupは参照・整合性・Backupを検証してから実行。
40. Backup/Restoreは独立Operation Lifecycle。状態・Checkpoint・失敗・Retryを個別管理し、相互に完了結果を無効化しない。Restoreに必要なGenerationはCleanupから保護する。

---

# 7. 横断設計⑥ Data Lifecycle / Retention Model

**Phase 2適用範囲：** Cleanup / Retentionの実装対象はPhase 2で扱うデータ種別に限定する。横断設計の保護条件、依存関係の検証、未解決状態の保持、Fencing、再開・検証要件は維持し、将来PhaseのData Typeは対象へ先行追加しない。

## Q1〜Q10：Deletion Dependency

1. **物理削除条件**：保持期間終了、未解決Operation/Recoveryなし、必要な参照なし、Backup/Restore依存なし、法的/Admin保護なし、削除後の整合性保証。この全条件を満たさなければ削除しない。
2. **保持期間**：R-01〜R-20のデータ種別ごとの既存Policyを維持。新しい共通保持期間は作らない。
3. **Dependency Registry**：データ種別間の依存関係を一元管理する。新規Data Type追加時はRegistryにも追加する。Version管理し、初期はBackendコード定義。
4. **Graph**：有向Graphで表現。削除順序を計算し、Cycle検出時は削除停止・Admin通知。新規Type追加時にGraph検証。
5. **依存定義単位**：データ種別単位。実際の対象RecordはIDで特定する。
6. **依存削除失敗**：依存先の削除がすべて完了するまで親を物理削除しない。成功済みChunkは保持し、Checkpointから再開。Retry最大5回後Admin。
7. **削除順序**：依存先を先に削除する。独立依存のみ並列化可能だが、初期実装は逐次。
8. **Registry配置**：Backend JSON/YAML定義ファイル。起動時にCycle・参照・Versionを検証。不正ならBackend起動失敗。Runtime変更不可。
9. **未登録Data Type**：物理削除禁止。Adminの直接削除例外も設けない。Registry追加・検証後に削除可能。
10. **Registry変更**：コード変更として扱い、変更前後Graph比較・Cycle・削除順序・参照テストを実施し、Review後にRelease。Backend再起動で新Versionを読み込む。

## Q11〜Q20：Retention Policyと削除判定

11. **Retention Policy Registry**：Backend内で一元管理。Data Typeごとの保持期間・論理/物理削除条件・保護条件を定義。Dependency Registryと連携し、Git管理・起動時検証。
12. **Policy変更適用**：新Policyは既存データにも適用する。未解決・保護対象は引き続き保護。削除対象増加時は影響評価。変更履歴と適用結果を記録する。
13. **起算点**：Data Typeごとに起算Eventを定義する。例：Operationは終端遷移、Auditはイベント発生、Notificationは通知イベント、BackupはGeneration作成、Memoryは論理削除。起算日時を保持し、Policy変更で書き換えない。
14. **期限到達後**：通常利用から除外し、物理削除待ちとして管理。Recovery/Audit/Adminは専用参照経路と権限でアクセス可能。削除直前に保護条件を再検証。
15. **物理削除方式**：Cleanup Workerによる非同期削除。BackendがCleanup Operationを登録し、Workerが依存関係に従って削除。Checkpoint・Retry最大5回・完了後整合性検証。
16. **論理削除参照制御**：ACTIVEのみ通常参照可能。DELETED/EXPIREDは通常参照から除外。Recovery/Audit/再登録等は専用経路。Backend共通ルール。
17. **Policy変更影響評価**：変更前後の削除対象件数を算出し、Data Type/User単位で確認。大量削除は段階的に実行。異常増加・整合性リスク時は保留・Admin通知。
18. **Policy延長/短縮**：物理削除前のデータだけ新Policyで再評価。期限延長時は削除待ちから解除可能。Cleanup中は安全境界で停止し再評価。物理削除済みは対象外。
19. **Legal/Admin Hold**：Retention Policyから独立したHold状態で管理。対象・理由・設定者・設定日時・解除条件を記録。Hold中は論理/物理削除禁止。解除は権限・再認証・理由・Audit必須。Hold情報自体も削除保護する。
20. **Cleanup対象抽出**：専用Cleanup IndexでData Type・削除予定時刻・状態を使って抽出。元データを正とし、抽出後はStrongly Consistent Readで再検証。Indexは再構築可能。

## Q21〜Q30：Cleanup管理と実行

21. **Cleanup管理テーブル**：専用DynamoDBテーブル。元データID・Retention Policy Version・Cleanup状態・関連Operation IDを管理。既存データテーブルは維持する。
22. **更新整合性**：元データとCleanup管理テーブルを可能な限り同一Transactionで更新。上限超過時はOperation/Checkpoint。24時間検査で更新漏れを検出し、元データから再構築可能にする。
23. **完了Record保持**：Cleanup管理テーブルに完了Recordを90日保持する。未処理・処理中・Retry待ち・未解決失敗は解決まで保持する。正式な処理履歴はAudit/Operationにも保存。
24. **削除完了判定**：元データ削除・依存データ削除・Relation/Index孤立なし・Cleanup管理テーブル/Operation状態一致を検証し、結果保存後に完了とする。
25. **管理テーブル検査**：24時間ごとに元データとCleanup管理テーブルを照合。登録漏れ・期限不一致・孤立・状態不一致を検出。確実なものだけ自動修復し、Checkpointで再開。
26. **実行優先順位**：保護対象を除外し、保持期限を大幅超過した対象を優先。依存順序を守り、同一優先度は削除予定時刻が古い順。負荷に応じて速度調整。
27. **同時実行制御**：分散Lock＋Fencing Token＋Conditional Claim。Owner ID・Leaseを管理し、Lease切れで引き継ぐ。削除直前にVersion・状態・保護条件を再検証。
28. **異常検知・停止**：削除件数異常増加・整合性不一致・DynamoDBエラー急増などで新規削除停止。実行中処理は安全境界で停止・Checkpoint。原因と影響範囲を記録・通知。再開には原因解消と整合性確認。
29. **実行時間**：1回最大15分、最大500件。安全境界で停止しCheckpointを保存。次回は続きから再開。
30. **Policy Version**：Semantic Versioning。Cleanup対象ごとに判定時Policy Versionを記録。変更差分を記録し、実行中Cleanupは新Versionで再評価する。

## Q31〜Q40：管理・監査・完了

31. **管理者操作**：Cleanup状態・進捗・件数・失敗理由を確認可能。停止・再開・Retry・対象範囲指定を提供。重要操作は再認証・理由・Audit。保護条件を無視する強制削除は禁止。
32. **Cleanup全体完了**：対象範囲の削除漏れなし、依存/Relation/Index孤立なし、Cleanup管理テーブル一致、未解決保留の管理、Checkpoint/Operation/Audit保存を確認する。
33. **ユーザー操作競合**：削除直前にVersion・状態・保持期限・Hold・依存関係を再検証。先にユーザー操作が確定していればCleanup中止。Cleanupが先なら競合操作を拒否/再評価。Conditional Write/Transactionで順序確定しAuditする。
34. **Policy適用タイミング**：全Backendが同じRegistry Versionを読み込んだことを確認してから新規Cleanup判定を開始。Version不一致中は新規Cleanup禁止。旧Version処理は安全境界で停止・再評価。
35. **Policy Rollback**：Git管理された旧内容を新しい変更として再適用する。Semantic Versionは巻き戻さず新Version発行。物理削除済みは復元しない。未削除データは再評価。理由・影響・結果をAudit。
36. **Registry自動テスト**：必須項目・型・値、起算Event、保持期間、削除条件、Dependency、Hold/Operation/Backup保護、旧Version差分、削除件数、Cleanup境界値を検証。不正RegistryではBackend起動失敗。
37. **Audit粒度**：Cleanup全体と対象データ単位の両方を記録。対象範囲・Policy Version・削除判定/結果・Skip理由・依存削除順序・Retry・競合・停止・Recovery・Actor/Worker/Operation/Correlation IDを記録。64KB超は複数Eventに分割。
38. **ユーザー別実行制御**：異なるユーザーは並行実行可能。同一ユーザー内は既存User Lockで競合防止。User単位でCheckpoint/Retry/状態管理。全体Concurrency/CPU/Memory制限。重大異常は該当ユーザーのみ停止。
39. **復元可能性**：Cleanup前にBackup依存関係を確認。必要Generationを保護。誤削除時はR-17 Restoreを利用。Backupにないデータの復元は保証しない。復元後Recovery Verification。
40. **最終完了条件**：Registry有効、Retention適用、保護条件遵守、Cleanup実行/Retry/停止/再開正常、物理削除後の依存/Index整合性、管理テーブル整合性、Audit/Operation/Checkpoint保存、管理者操作/異常検知/Recovery、Backend再起動後の安全な再開をすべて確認する。

---

# 8. 既知の実装上の注意点

1. DynamoDB Transactionは100 Items・4MB等の上限を考慮する。1 Item 400KB制限も考慮する。
2. 同一Transaction内で同一Itemを複数操作しない。
3. GSIはStrongly Consistent Readをサポートしない。最終検証はBase Tableを利用する。
4. DynamoDB TTLは削除時刻を保証しない。期限判定はアプリケーション側で行う。
5. Streamsには保持期間があるためPolling Fallbackが必要。
6. Event単位SHA-256はHash Chainではなく、単独では削除・順序変更を検出できない。
7. 同一ホスト上の別コンテナは、ホスト管理者侵害に対して完全独立ではない。
8. BackupのApplication-managed SnapshotはDynamoDB ScanだけではTable全体のSnapshot Isolationを保証しない。Version/SequenceとChange Logによる境界管理が必要。
9. AES-GCMのNonceは同一Keyで再利用しない。
10. Argon2idのParameterは実装環境で測定・調整する。
11. RestoreのGeneration Pointer切替は論理的な公開切替であり、複数Table全体の物理Atomicityではない。
12. Retry上限はOperation/Recovery/Verificationの入れ子で実質無制限にならないよう階層的に管理する。
13. Data Lifecycleの依存定義はData Type単位。Record単位の例外依存は設計変更として扱う。
14. 依存先の一部削除が成功して親削除が保留されても、成功済みChunkは戻さずCheckpointで管理する。
15. AuditのAppend-only方針と個人データ削除要求は別途整理が必要。Audit Payloadには必要最小限の情報のみ保持し、機密本文を過剰に複製しない。

---

# 9. 設計全体の状態

| 項目 | 状態 |
|---|---|
| R-01〜R-20 | 決定済み（詳細事項は各節の継続確認事項を参照） |
| 横断設計① State Management | 決定済み |
| 横断設計② DynamoDB Consistency Model | 決定済み |
| 横断設計③ Audit / Outbox Model | 部分決定（Hash V1具体候補は未承認） |
| 横断設計④ Audit Event Association Model | 決定済み |
| 横断設計⑤ Backup / Restore Model | 決定済み（Phase 2適用範囲は手動暗号化Backup / Restore） |
| 横断設計⑥ Data Lifecycle / Retention Model | 決定済み |
| 横断設計⑦ Security / Identity / Authorization | 決定済み（G-01-B Phase 2設計契約を統合。実装Gateは別管理） |
| 横断設計⑧ Privacy / Data Governance | 決定済み（Permission語彙・保存先・Default Denyを統合。未分類Payloadは送信不可。実装Gateは別管理） |

本一覧は決定状態の要約であり、部分決定・未決事項を確定扱いしない。横断設計⑦・⑧の正本および詳細は関連資料を参照する。
