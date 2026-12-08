# Audit Delivery Worker 実装契約

## 文書の状態

- 作成日: 2026-11-29
- 状態: **設計契約とHEAD実装状況を併記。実装状況の確認基準はHEAD `5841c3032c5a83e13456d7893d6dea23c80786a2`**
- 対象: Audit Outboxの配信、Claim、Lease、例外分類、Retry、照合、Polling。
- 承認済み設計、未承認候補、未決事項、HEADで確認できる実装・テスト状況を区別する。実装済みであっても設計承認済みとは限らない。
- [正式DB設計](integrated/database-design.md)と[Phase 2 Backend設計](Phase2_Backend_Implem.md)をSource of Truthとし、本契約はWorkerの実装契約と実装状況を示す。両資料で未承認候補とされたHash V1仕様は本契約でも未承認として扱う。

### G-01-B Scope Compatibility

The accepted System Scope Security Event design is normative in `docs/security-design.md` §31.19; physical keys and transaction conditions are in `docs/integrated/database-design.md` §49.9. It reuses R-09 Coordination storage and the existing Delivery Worker, adds no Audit Table / Worker / Runtime, preserves User keys and the unapproved `JCS_SHA256_V1` candidate, and never fabricates a `userId`. The current code still requires a non-empty `userId` and its Hash V1 verifier does not implement `SYSTEM_SHA256_V1` or the Security payload schemas. Therefore System Security Events must not be delivered until those code paths and tests are implemented. Do not bypass integrity verification or count unsupported events as delivered. G-01-B design gate is CLOSED; the implementation gate remains OPEN.

### 状態の読み方

- **設計確定:** Source of Truthに確定事項として記載された契約。
- **実装済み:** HEADに対応コードがあり、関連テストコードも確認できる状態。テストの存在は直近実行やAWS本番検証を意味しない。
- **実装済み・設計承認待ち:** コードはあるが、対応する設計が未承認候補の状態。
- **未実装 / 未決定:** 本契約の後半に具体的に記載する。
- **AWS未検証:** DynamoDB Localやモックでの確認範囲とAWS実環境での確認を区別する。

## 1. 確定済み仕様

- 8 Shards、GSIなし、Shard Lockなし。Pollは5分間隔、Leaseは60秒、Heartbeatは20秒。
- Owner IDはWorker Instance UUID。Claim成功のたびに`claimEpoch`を1増加し、Fencing Tokenとして用いる。
- Query Page Sizeは100。`LastEvaluatedKey`でページを継続する。永続Scan Cursorは追加しない。
- 状態は`PENDING`、`RETRY_WAIT`、`PROCESSING`、`FAILED`、`COMPLETED`のみ。
- 初回実行を除くRetryは最大5回。`FAILED`は管理者解決まで自動Claimしない。
- UserごとにSequence順を保証し、`FAILED`の後続を止める。別Userは独立して処理する。
- 配送完了は以下の3 Actionを同一Transactionで原子的に実行する。
  1. Audit Event Put。
  2. Outboxの`COMPLETED`更新。
  3. User Delivery Cursor更新。
- 既存Eventを確認せず上書きしない。同一内容であってもEvent Putを省略した2 Action修復は採用しない。
- 1 Worker・1 Polling・1 Shardの評価上限は100件。最大4 Shardsの並列制限はWorkerインスタンス単位であり、複数Worker全体の制限ではない。

## 2. UNKNOWN管理

**確定:** `UNKNOWN`は新しいOutbox状態ではない。次の事象を混同しない。

1. **分類不明:** 障害の原因が一時的か恒久的か判断できない。
2. **結果不明:** 送信したTransactionのコミット成否が判断できない。

**確定: 既存フィールドによる永続保留**

| 意味 | status | lastErrorCode | nextRetryAt | 通常Claim |
|---|---|---|---|---|
| 通常のRetry待ち | `RETRY_WAIT` | 承認済みの一時障害コード | Retry時刻 | 時刻到達後に可 |
| 分類不明の保留 | `RETRY_WAIT` | `AUDIT_CLASSIFICATION_UNKNOWN` | 未設定 | 不可 |
| Transaction結果不明の保留 | `RETRY_WAIT` | `AUDIT_TRANSACTION_RESULT_UNKNOWN` | 未設定 | 不可 |
| 整合性調査の保留 | `RETRY_WAIT` | `AUDIT_INTEGRITY_REVIEW_REQUIRED` | 未設定 | 不可 |

`lastErrorCode`は[現行Domain](../backend/src/main/java/com/projectalice/backend/audit/domain/AuditOutbox.java)と[Mapper](../backend/src/main/java/com/projectalice/backend/audit/infrastructure/persistence/dynamodb/DynamoDbAuditMapper.java)にある。上表の保留コード、未知・欠落コード、`nextRetryAt`欠落は通常Retry Claim対象から除外する。物理属性を追加せず、条件付き更新でコードと状態を保存する。過去Itemの意味が判定できない場合も通常Retry可能と推測しない。

- 現Ownerによる保留更新は、少なくとも`status = PROCESSING`、Owner、`claimEpoch`とLease条件を検証する。成功時に保留状態へ変更し、通常Claimから除外する。条件不成立または更新結果不明時は成功とみなさず再照合する。
- 保留の検出には、既存のShard Queryをページングする監視、または承認済みの別監視経路を使う。保留の件数・年齢・失敗理由を監視し、管理者へ通知する。GSIは追加しない。通知経路、閾値、SLO、停止中の通知手段は要決定。
- 結果不明は対象Event・Outbox・Cursorを照合する。分類不明は原因調査後に分類し、必要なら照合する。自動照合開始条件、実行頻度、失敗時の再照合上限、監視時の権限は要決定。
- 管理者再開は原因修正、Event・Outbox・Cursorの整合性確認、同一Event ID・Sequence・Payloadの維持を前提とする。操作の認可、監査記録、Retry残数、状態・フィールド更新の条件は要決定。`FAILED`を削除してSequenceを飛ばさない。
- DBに保留を書けない場合、永続保留は保証できない。Workerは配送・更新を継続可能と推測せず、安全に停止し、利用可能なDB外のログ・監視経路へ通知を試みる。通知が届く保証やDB復旧後の対応は要決定。

**通常Claim条件:** `PENDING`は通常の初回Claim候補とし、`RETRY_WAIT`は一時障害として確定した`TransactionConflict`、`ProvisionedThroughputExceeded`、`ThrottlingError`のいずれか、`nextRetryAt`設定済みかつ到達済み、`attemptCount < 5`の場合のみRetry Claim候補とする。コードの設定は原因と安全性を確認した後に限り、例外名だけで自動的に設定しない。上表の保留コード、未知・欠落コード、日時欠落は通常Claimしない。`PROCESSING`の期限切れ再Claimは、枠を消費しない照合目的に限る。`COMPLETED`と`FAILED`は通常Claimしない。

**保留と管理者解決:** 保留更新は観測済みの`PROCESSING`・Owner・Epoch・Leaseを条件とし、同じOutbox Itemに`RETRY_WAIT`、保留コードを記録し`nextRetryAt`を除去する。更新成功または状態を照合できるまでは保留成立とみなさない。管理者は所定の認可を受け、原因・同一性・EventとCursorを検証し、実施者・理由・前後状態・時刻を監査する。未解決の不整合を解消せず、Sequenceを飛ばしたり既存Eventを上書きしたりしない。管理者操作による5枠消費後の再開・回数変更の具体的な方式は未決定であり、自動Retryとは分離する。

**監視:** 保留種別・年齢・検出件数、Claim競合、Lease切れ、照合失敗、Retry枠、Shard走査進捗、DB障害、通知失敗を記録・集計する。ログと通知には内容や認証情報を入れず、識別子の取扱いも承認済みの監査・セキュリティ方針に従う。DB障害中は利用可能なDB外のログ・メトリクス・通知を試みるが、独立経路の可用性がなければ通知保証はない。配送先、通知重複、オンコール、アクセス制御、DB復旧後の自動照合は未決定。

**TransactGetItems照合手順の推奨案:**

1. 最初に保留更新または期限切れ再Claimの条件付き更新を確定させ、旧WorkerのOwner・Epoch・状態をFenceする。旧配送が先に成功した場合は更新が失敗するので状態を読み直す。更新が失敗・応答不明の場合はFence成立を前提としない。
2. Eventの完全PK/SK、当該Outbox、User Cursorを同一`TransactGetItems`で取得する。読取り競合・失敗は解消まで保留する。Cursor不在時は第14節のSequence別条件に従い、不在の読取りだけを配送時の保証にしない。
3. Eventの全必要属性とOutboxの同一性、CursorのSequence・Version、Outbox状態・Epochを照合し、照合後に行う更新も観測した状態・所有権・Epoch・Cursor条件を再検証する。
4. Event一致、Outbox `COMPLETED`、Cursorが当該Sequence以上なら配送済み候補。Cursorは後続配信で当該Sequenceより進み得る。同一性・履歴を検証できない場合は保留する。
5. Event不在、Outbox未完了、Cursorが直前SequenceならFence対象の配送はコミットしていない。ただし**未送信と失敗を区別できず**、新規Retryの安全条件・初回かRetryかを証明できなければ保留する。5枠消費後は未配送として管理者対応とし、通常Retryしない。
6. Eventあり・Outbox未完了、Event不一致、Cursor飛び越し、Outbox `COMPLETED`なのにEvent不在などは、他の書込み・Retention・復元・既存データも含めて調査し、原子Transactionの部分コミットと決めつけない。自動的にCursorを進めず、2 Action修復もしない。

**照合上の制約:** 個別のStrong Readを複数回行っても同一時点の3 Itemを保証しない。`TransactGetItems`は一貫したスナップショットの候補だが、読み取り時に未コミットでも、進行中の旧Transactionが後からコミットしない証明にはならない。旧配送TransactionをFenceする条件付きOutbox更新が確定した後に照合する、または旧Transaction完了を別途確定する必要がある。照合自体の失敗や不整合は保留のままとし、部分修復しない。[AWS Transaction isolation](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/transaction-apis.html)

## 3. 例外分類・Retry

**確定:** 配送TransactionのAction順をEvent Put、Outbox `COMPLETED` Update、Cursor Updateとする。SDKの`CancellationReasons`が完全に得られる場合、要求順に対応づける。複数条件を同じActionに置いた場合、Actionの位置だけでは不成立の個別条件を特定できない。Transaction全体がキャンセルされた場合、3 Actionはコミットされない。

| Code | 判断・対応 |
|---|---|
| `ConditionalCheckFailed` | Action 1は完全Eventキーの既存有無・内容、Action 2は状態・Owner・Epoch・Lease、Action 3はCursor・Version・Sequenceを照合する。コードだけで重複や所有権喪失を確定しない。 |
| `TransactionConflict` | 競合候補。状態・所有権を再確認し、承認されたRetry規則の下で扱う。 |
| `ProvisionedThroughputExceeded` / `ThrottlingError` | 一時的な容量不足候補。承認されたBackoff規則を適用する。 |
| `ValidationError` | 不正なTransaction、属性、サイズ等を調査する。無条件Retry・自動FAILEDにしない。 |
| `ItemCollectionSizeLimitExceeded` | 構成・容量問題として調査する。原因を推測しない。 |
| `None` | 当該Actionに報告されたエラーなし。他Actionを含むTransaction全体の成功を意味しない。 |
| 理由なし、空、Action数と不一致、未知コード | 分類不明。重複・一時・恒久と断定せず保留・通知する。 |

Cancellation Reasonsが欠落・空・Action数不一致・未知なら保留する。例外クラスだけで分類せず、DynamoDB応答と処理結果の確実性を使う。[AWS SDK Java v2](https://docs.aws.amazon.com/java/api/latest/software/amazon/awssdk/services/dynamodb/model/TransactionCanceledException.html)

### 分類・処理（確定）

表の`T`は`TEMPORARY`、`P`は`PERMANENT`、`U`は`UNKNOWN`。`所有権等`は再実行・状態更新前のOwner・Epoch・Lease・Sequence確認を示す。確定した5回目の配送Retry失敗を除き、例外名だけで`FAILED`にしない。

| 事象 | 分類と照合 | Retry / FAILED / 保留 | 所有権等 |
|---|---|---|---|
| `ConditionalCheckFailed` | `U`からAction別にStrong Readまたは原子的照合。Event重複、Owner喪失、Cursor競合・順序待ちを区別 | 順序待ちやOwner喪失は配送Retryせず待機・停止。内容不一致・原因不明は保留。5回目の確定失敗かどうかは原因と枠により判断 | 必須 |
| `TransactionConflict` | キャンセル確定・理由と対象Actionが確認でき、他の失敗理由がなければ`T`候補。Strong Readで最新状態を再評価 | 安全ならBackoff後にRetry候補。5回目のRetry失敗確定なら`FAILED`候補。複数理由・不明なら保留 | 必須 |
| `ProvisionedThroughputExceeded` / `ThrottlingError` | 確定した容量不足のみ`T`候補。結果不明や他の理由があれば`U`として原子的照合 | 安全ならBackoff後にRetry候補。5回目のRetry失敗確定なら`FAILED`候補。照合不能は保留 | 必須 |
| `ValidationError` | 不正要求・データが原因と確定した場合のみ`P`候補。それ以外は`U`。Action位置・原因と対象状態を確認 | 自動Retryしない。即時`FAILED`は未承認で保留・通知。5回目の確定失敗時の分類と遷移は承認済み条件に従う | 状態更新前に必須 |
| `ItemCollectionSizeLimitExceeded` | 原因確認後、解消に管理者操作が必要なら`P`候補。未確認なら`U` | 自動Retry・即時`FAILED`を推測せず保留・通知 | 状態更新前に必須 |
| SDK内部Retry | 分類ではなく同一SDK操作の技術的再送。最終結果が不明なら`U`としてFence後に照合 | Workerの枠を内部再送ごとに加算しない。同一枠で何を再送できるかは未承認。安全性を証明できなければ保留 | 必須 |
| ネットワークタイムアウト | 読取り失敗と書込み結果不明を区別。配送Transactionの結果が不明なら`U` | 通常RetryよりFence・照合を優先。照合不能なら保留。タイムアウトだけで`FAILED`にしない | 必須 |
| 結果不明 | `U`。Fence成立後にEvent・Outbox・Cursorを原子的照合 | 未照合のRetry・`FAILED`は禁止。5枠消費後の未配送・不明は管理者対応 | 必須 |
| 未知の例外 | `U`。送信済みの可能性があれば結果不明として照合 | 自動Retry・自動`FAILED`を推測せず保留・通知 | 状態更新前に必須 |

複数理由がある場合は理由欠落・未知を優先して保留する。確認済みの承認済み一時コードだけをRetry対象とし、確認された恒久障害はFAILEDとする。ConditionalCheckFailedはNOT_ELIGIBLEとして再評価する。確定分類は次のとおり。一時障害は最大5枠Retry、恒久的障害はFAILED、結果不明は保留・Fence後Reconciliation、整合性異常は保留・管理者調査とする。`None`はそのActionに理由がないことのみを示し、Transaction成功を示さない。

**HEAD実装状況:** `DynamoDbAuditRepository.deliver`はConditional Check Failureを`NOT_ELIGIBLE`として扱い、3 Actionの`TransactionCanceledException`はCancellation Reasonsの個数・内容を確認する。不明・欠落・未知の理由は保留へ分岐する。`saveEventIfAbsent`も単一Actionの条件不成立だけを既存Itemとして扱う。Repository Delivery / Save Event等のテストがある。AWS実サービスでのCancellation Reasonsの網羅的挙動は未検証。

### Event ID重複と同一性

**確定:** 現行のUUID生成を維持する。重複検索はEvent Tableの完全PK/SKを基準とし、既存Eventを確認せず上書きしない。既存Eventがある場合に2 Action修復しない。

- 現行キーはUser、UTC月、ミリ秒精度Timestamp、Event IDから構成される。同一Event IDでも異なるTimestampやUserなら別キーとなり得る。完全キーの条件付きPutだけではEvent ID単独の全体一意性を保証しない。[キー生成](../backend/src/main/java/com/projectalice/backend/audit/infrastructure/persistence/dynamodb/DynamoDbAuditKeys.java)
- 基本照合対象は`eventId`、`userId`、`sequence`、`eventType`、`severity`、`timestamp`、`schemaVersion`、`payload`。EventのActor、Target、Operation ID、Recovery ID、Correlation ID、Event HashとHash Version等も復元可能な範囲で照合する。
- Outboxに直接存在しないEvent属性の復元元・既定値・Canonical JSONとHashの検証方式、Timestampの完全値とキー精度の比較、Payloadの正規化は要決定。必要属性を再現できなければ同一と断定しない。
- Eventあり・Outbox未完了、Cursor未更新、内容不一致、別キーの同一IDは調査対象。読み取りの時点差、過去の単独Event保存、復元なども考慮し、Transactionの部分コミットと決めつけない。
- Event・Outbox・Cursorが完了済みの場合も、原子的スナップショット等により同一性と状態を確認してから配送済みと判断する。同一IDの異なるキーをどう検出・調査するかは要決定。新しいGSI・テーブルは追加しない。

### Retryカウント

**確定:** `claimEpoch`はClaim成功ごとに1増加するFencing Tokenであり、配送Retry回数ではない。`attemptCount`は初回配送を除くRetry実行枠の消費回数であり、DynamoDBへ実際に送信したTransactionの回数ではない。Retry枠は最大5回。

| 操作 | claimEpoch | attemptCount |
|---|---|---|
| 初回`PENDING` Claim成功 | 1増加 | 0のまま |
| 初回配送 | 変更なし | 0のまま |
| 通常の`RETRY_WAIT`からのRetry Claim成功 | 1増加 | 1増加 |
| Retry失敗 | 変更なし | 追加加算なし |
| `PROCESSING`のLease切れ再Claim成功 | 1増加 | 変更なし |
| 結果照合 | 変更なし | 変更なし |

通常のRetry Claimは、Owner・観測した`claimEpoch`・状態・`attemptCount`等を条件として確認し、Owner・Epoch・状態・Lease・Retry枠を**同一の条件付き更新**で原子的に更新する。Claim失敗では加算しない。Claim応答が不明な場合は再加算せず、所有権・状態・回数を照合する。SDK内部Retryは同一のSDK操作であり、WorkerのRetry実行枠とは別に扱う。SDKの設定・同一要求の識別は要決定。

**上限とクラッシュ:**

- `attemptCount = 5`では新しい配送Retryを開始しない。一方、Lease切れ後の再Claimは、枠を消費せず結果照合のために許可する。
- 5回目のRetry Claim成功により`attemptCount`が5になった場合、そのClaimで確保した5回目の枠による配送は、当該ClaimのOwner・Epochの下で行う。これは6回目のRetry枠の開始ではない。Claim後にクラッシュした場合は、この配送を新Ownerが未照合のまま引き継いで開始しない。
- Retry Claim成功直後、配送Transaction送信前にクラッシュしても、Retry枠は消費済みとする。実際の送信有無と枠の消費は一致するとは限らない。
- 配送Transaction送信後にクラッシュした場合は結果照合を優先する。Lease切れによる再Claim後も同様であり、照合と新規配送を分離する。
- 5回目のRetryが確定して失敗した場合は`FAILED`へ遷移する。結果不明を失敗と断定しない。
- 5枠消費後に未配送または結果不明となった場合は、新しい配送Retryを行わず、保留・照合を優先して管理者対応に移行する。配送済みと確認できた場合は成功結果を扱う。

照合から配送可能な状態へ進む条件、初回配送の送信前クラッシュと送信後クラッシュの判別に必要な記録、照合結果に応じた既存状態の更新は要決定。これらを判別できない場合は未配送と推測せず保留する。Transaction Conflictの再送が同一枠内の技術的再送か、次のRetry枠か、その上限も要決定。

繰り返すLease切れ再ClaimはRetry枠の上限では抑止されない。再Claim頻度・処理停滞を監視し、異常時に保留・通知する方法を要決定とする。`claimEpoch`をクラッシュ回数とみなさない。

**警告候補:** 同じOutboxの期限切れ再Claimが1時間に3回以上、または処理停滞が1時間以上なら警告し、既存Outboxの条件付き保留と管理者通知を検討する。再Claim回数は`claimEpoch`から推測せず、Claim成立イベントを外部監視で計測する。監視が停止・欠測・重複した場合、この閾値による抑止は保証できない。強制保留を実行する権限・条件は要決定。

## 4. Audit専用Backoff

**確定:** Audit専用の指数Backoff＋Jitterを設ける。Recovery用Policyをそのまま流用せず、Recoveryの15分制限を適用しない。

**確定:** [RecoveryBackoffPolicy](../backend/src/main/java/com/projectalice/backend/recovery/application/RecoveryBackoffPolicy.java)の待機計算を参考に、Audit専用Policyで初期上限5秒、最大上限60秒、Equal Jitterを使う。

Retry番号`n = 1..5`に対し、`ceiling(n) = min(60秒, 5秒 × 2^(n-1))`、待機は`[ceiling/2, ceiling)`から抽選する。上限は5、10、20、40、60秒。`nextRetryAt`は確定した失敗時刻に抽選待機を加算する。UTCの`Clock`と乱数源を注入し、テストを決定的にする。

初回配送の確定失敗後は`n = 1`、`attemptCount = k`のRetryが確定して失敗した後は`n = k + 1`とする候補。`k = 5`なら次回待機を計算せず`FAILED`条件を判定する。時計はWorkerへ注入し、同一の確定失敗について乱数を再抽選して期限を延長し続けない。SDK内部Retryや結果照合のBackoffは別予算であり、本式をそのまま適用しない。時刻に基づくLease判定にはClock skewや処理遅延があるため、許容差と安全余裕は未承認。

`TransactionConflict`は状態再確認後、一時的競合と確定した場合に適用する候補。分類不明・結果未照合は通常の配送RetryやBackoff対象にせず、照合・調査のスケジュールを別途定める。5分Pollingのみの場合、`nextRetryAt`は最短実行可能時刻であり、実際の実行は次回Polling等まで遅れる。

**要決定:** Conflictの消費回数、失敗時刻の確定基準、Clock skew許容、監視・照合の頻度。既存設計のStreams通常経路とPolling補完経路は共通Claimを使う。

## 5. Polling・公平性

**確定:** Query Page Size 100、8 Shards、1 PollingのShard別処理上限100件、最大4 Shards並列、LEK継続。永続Scan Cursor・GSI・Shard Lockは追加しない。

**確定:** 1 Worker・1 Shard・1 Pollingあたりの予算は**Workerが評価したOutbox Item数**とし、最大100。`COMPLETED`、`FAILED`、Lease有効、順序待ち、保留中も評価数に含む。取得数、評価数、Claim成功数、配送完了数は別メトリクスとし、いずれも混同しない。

**巡回:** Shardごとのプロセス内Opaque Cursorを次回Pollingへ保持し、Shard末尾で先頭へ戻る。残り評価予算をQuery Limitに反映し、DynamoDBの1 MiB上限等により100件未満でもLEKがあれば予算内で続ける。取得したページをすべて評価する前に中断した場合、未評価Itemを飛ばす位置へLEKを進めない。Cursorの更新・再入制御は同一プロセス内で行い、分散Shard Lockにはしない。

先頭に`COMPLETED`、順序待ち、`FAILED`が集中しても、プロセス内Cursorが進み続け、Shard内容が有限・走査が継続する条件下では後方へ到達できる。ただし再起動でCursorが失われるため、頻繁な再起動、複数Workerの偏り、継続的な挿入・削除、1周の時間には厳密な公平性・待機時間保証がない。早く到着した後続SequenceはCursorが進むまで待つ。

**障害分離の推奨案:** 各Workerは最大4 Shardsを並列に選び、8 Shardsすべてに順番に機会を与える。各ShardのQuery・変換・配送失敗はそのShardまたはItemの範囲に隔離し、他Shardの予算やCursorを巻き戻さない。共通DB障害、共通プロセス停止、同じUserのSequence依存は例外であり独立進行を保証できない。プロセス再起動時は各Cursorを先頭から再取得し、Claim条件・Epochで再評価を安全に行う。動作中も挿入位置がCursorより前なら次の周回まで待つ。

**確定する限界:** 最大4並列はWorkerインスタンス単位であり、全Worker合計の制限ではない。厳密な公平性、再起動をまたぐ公平性、最大待機時間を保証しない。Query失敗・未評価ページの再開、Pollの重複実行制御の具体方式は要決定。

## 6. 正常系シーケンス

1. ShardページからItemを評価し、User CursorをStrong Readで確認する。Cursor不在・Sequence 1では第3 Actionで条件付きPutし、Sequence 2以上のCursor不在では配送せず先行Sequenceの状態を調査する。
2. 対象の状態・Retry時刻・保留コード・回数・Leaseを条件付きで確認してClaimする。Owner UUIDを記録し、Epochを1増加する。通常の`RETRY_WAIT`からのRetry ClaimではRetry枠も同じ更新で1消費する。初回Claim・Lease切れ再Claimでは消費しない。
3. 配送中はHeartbeatでLeaseを更新する。更新は`PROCESSING`、Owner、Epoch、Lease等を条件とし、失敗・不明時は所有権を推測しない。
4. `event.sequence = lastDeliveredSequence + 1`を満たし、結果不明の先行配送がないと確認できたとき、Event Put、Outbox更新、Cursor更新を順に含む3 Actionを送信する。Outbox更新に現Owner・Epoch・状態等の条件を含め、Cursor更新に直前Sequenceの条件を含める。Lease切れ再Claimは結果照合のためであり、未照合のまま新しい配送Retryを開始しない。
5. Transaction成功時のみ配送完了とする。成功後のOutbox保持期間は既存設計に従う。Actionごとの別々の成功を扱わない。

Lease判定に使う`now`はリクエスト中の値であり、DBサーバーのコミット時刻を直接表すものではない。Clock skew・遅延・安全余裕の扱いは要決定。安全性の中核は、Outbox上で競合する条件付き状態・Owner・Epochの更新である。

## 7. 異常系・クラッシュ時シーケンス

1. 例外分類不明とTransaction結果不明を区別する。配送Transactionが結果不明なら成功・失敗を推測しない。
2. 現Ownerは同じOutbox Itemを条件付きで保留へ移す候補。正常な配送Transaction側もOutboxの`PROCESSING`・Owner・Epoch等を条件として更新する。
3. 旧Transactionが先にコミットした場合、3 Actionが完了し、保留の条件付き更新は失敗する。保留が先に確定した場合、状態条件により旧Transactionは完了できない。競合・不明応答時はどちらが勝ったか再照合する。
4. Lease切れ後、別Workerの再Claimが先に確定すればEpochが変わり、旧Ownerの保留・Heartbeat・配送更新は失敗する。この再Claimは`attemptCount`を増やさず、5枠消費後も結果照合のために許可する。旧Transactionが先にコミットすれば、再Claimの状態条件が失敗する。
5. Fence確定後、`TransactGetItems`等でEvent・Outbox・Cursorを照合する。未確定・不整合・同一性を証明できない場合は保留・通知し、Event上書きや2 Action修復をしない。
6. DB障害で保留やFenceが確定できなければ、永続保留できたと主張しない。復旧時の安全な再照合と通知を要決定事項として残す。

## 8. 複数Worker競合シーケンス

- **同時Claim:** 状態・観測Epoch・Lease・Retry数を含む条件付き更新を競合させ、成功したClaimだけがOwnerとなりEpochを更新する。Retry枠は通常の`RETRY_WAIT`からのRetry Claim成功時にのみ増加し、Lease切れ再Claimでは増加しない。
- **Heartbeatと再Claim:** 同じOutboxに対して条件付き更新する。Heartbeatが先に成功しLeaseが延長されれば再Claimの期限切れ条件は失敗する。再Claimが先に成功すれば旧OwnerのEpoch条件が失敗する。応答不明時は更新成功を推測しない。
- **配送と再Claim:** 旧配送が先に3 Actionをコミットすれば再Claimは失敗する。再Claimが先に成功すれば旧配送のOutbox更新条件が不成立となり、旧配送Transaction全体はコミットしない。
- **5回目のRetry Claim後に期限切れ:** 追加の配送Retryは禁止するが、結果照合のための再Claimは許可し、Epochを増加させる。結果を確定せず失敗扱いしない。未配送または結果不明なら保留・管理者対応に移行する。

## 9. テスト要件

- Event Put・Outbox更新・Cursor更新の各失敗による全体Rollback、取消理由の位置・欠落・未知値・複数理由。
- 分類不明と結果不明、保留・配送・再Claimの先後競合、更新応答不明、DB停止・復旧、原子的照合。Fence前の読取りだけでは旧Transactionの将来のコミットを否定できないこと。
- 同時Claim、Heartbeat、期限切れ、旧Epoch拒否、5回目のRetry Claim後のクラッシュ、枠を消費しない再Claim・照合と新しい配送Retryの禁止。
- Event一致・不一致、Cursorが当該Sequenceより進んだ正常ケース、異なるキーの同一ID、不完全状態、既存Eventの上書きと2 Action修復禁止。
- 初回0、Retry Claim時加算、送信前クラッシュでも枠消費、Lease切れ再Claim・照合で加算しないこと、Claim失敗・応答不明、5回目の確定失敗、SDK内部再試行。
- 注入Clock・乱数によるBackoff境界、Polling遅延、保留項目の通常Claim除外、DB外通知の失敗。
- 205件ページング、100件評価予算、1 MiB短縮ページ、未評価ページの再開、先頭集中・Shard/User公平性、再起動時の制限。
- 同一UserのSequence順とFAILED後続停止、異なるUserの独立処理。繰り返すLease切れの監視・保留。

## 10. 既存正式設計書との差分

| 対象 | 現在の記載 | 今回の基準・修正候補 |
|---|---|---|
| [database design §49.2](integrated/database-design.md#L4647) | Audit Shard LockのPK/SKと属性 | Audit専用Shard Lockを不採用に修正。他用途のLockは変更しない。 |
| [Phase 2 R-09](Phase2_Backend_Implem.md#L230) | Shard単位の分散Lock | Audit Shard Lockなしに修正。 |
| [database design §49.9](integrated/database-design.md#L4773) | 3 Action、連続Sequence、FAILED管理者解決 | 保留、Fence、Retry枠、照合、完全キー、部分修復禁止を追記。 |
| [Phase 2 R-09](Phase2_Backend_Implem.md#L230) | 100件、4並列、指数Backoff＋Jitter | 評価件数、Worker単位の並列数、Audit用BackoffとCursorの限界を反映。 |
| [Audit Repository](../backend/src/main/java/com/projectalice/backend/audit/infrastructure/persistence/dynamodb/DynamoDbAuditRepository.java) | 過去記載：Event単独Putの取消理由処理が不十分 | HEADではCancellation Reasonを確認し、条件不成立と不明理由を区別。Deliveryは3 Action Transactionを使用。 |

HEAD `5841c3032c5a83e13456d7893d6dea23c80786a2`にはAudit Worker実装が含まれる。本節の差分表は過去の設計整合作業時点の記録であり、現在の実装状況を示す表ではない。現在の実装状況は第17節を参照する。

## 11. 運用上の制約と未実装機能

1. **保留・管理者操作:** 旧データ・通知経路・操作権限・監査・5枠消費後の管理者再開方式。DB停止や条件付き更新応答不明時の復旧、初回未送信と結果不明を区別できない場合の取扱いも含む。既存フィールドだけで安全に表せなければSchema変更案を別途承認する。
2. **未実装機能:** Admin Recovery、管理者認可・操作記録、Audit Gap検出、Audit Monitoring、Recovery Notification、External Audit Preservation、定期Hash検証（保存直後・24時間ごと・管理者調査／Recovery時）および監視・通知を含む運用化。WorkerのRetry / Hold / Reconciliationはこれらを代替しない。
3. **未決定・AWS未検証:** Event同一性と不足属性の復元、別キーの同一Event ID調査、Sequence 1でCursorが既に存在する場合、複数取消理由・恒久障害の残る境界、ConflictやSDK内部再送の予算、Clock skew・安全余裕、照合・通知頻度。AWS実環境のStreams有効化、IAM、運用監視および競合動作は未検証。2 Action修復は採用しない。

### Schema・Repository制約

- 既存の`status`、`lastErrorCode`、`nextRetryAt`、`claimOwnerId`、`claimEpoch`、`leaseExpiresAt`、`attemptCount`を使って保留とFencingを表現する。GSI、Shard Lock、新状態、永続Scan Cursorは追加しない。ただしDB障害中の保留記録は保証できず、既存属性だけでは初回の未送信と送信後未完了を常に識別できない。区別できない場合は保留する。より詳細な試行追跡が必要なら試行ID・送信可能な状態を表す永続属性案と移行方式の別途承認が必要であり、今回はSchemaを変更しない。マーカーの記録とTransaction送信は別操作のため、その追加だけで送信の有無を完全には証明できない。
- Application PortはAWS SDK型を露出せず、条件付き初回Claim・Retry Claim・期限切れ照合再Claim、Heartbeat等のClaim結果を表現する。HEADではDelivery・状態遷移の一部がDynamoDB Repositoryの具体実装にあり、全操作がApplication Portに抽象化されているわけではない。
- DynamoDB実装は条件付き更新、`TransactGetItems`による照合、順序付き3 Action `TransactWriteItems`を使用する。Event Putは完全キー未使用、Outbox更新は`PROCESSING`・Owner・Epoch・Lease条件、Cursor更新は直前SequenceとVersion条件を含む。Cursor不在・Sequence 1では第3 Actionで不在条件付きPutする。HEADの`saveEventIfAbsent()`は単一Actionの取消理由を確認する。関連するClaim / Delivery / ReconciliationのDynamoDB Local ITがあるが、AWS実環境のTransaction競合・Cancellation Reasonsは未検証。
- 認可済み管理者による操作と操作記録を保証する責務・保存先、および5枠消費後の回数変更方式は未決定。既存の認可モデルを推測・変更しない。

## 12. Repository API・DynamoDB操作契約

この節は設計条件とHEAD実装の対応を示す。[Application Port](../backend/src/main/java/com/projectalice/backend/audit/application/port/AuditRepository.java)には検索・ページング・初回Claim・Retry Claim・Reconciliation Claim・Heartbeat等があり、[DynamoDB Repository](../backend/src/main/java/com/projectalice/backend/audit/infrastructure/persistence/dynamodb/DynamoDbAuditRepository.java)には状態更新、照合、Delivery Transaction接続が実装されている。以下の表は操作契約の要約であり、表中の概念名を全てPortの実メソッド名とみなさない。未決事項は実装済みと読み替えず、設計上の未決定として残す。

### 共通型・戻り値

- `OutboxRef(userId, sequence, eventId)`はOutbox完全キーを決定する。Event完全キーの特定にはOutboxの`timestamp`も必要。入力は検証済みUser ID、正のSequence、元のEvent IDとTimestampとする。
- `Claim(ownerId, epoch, leaseExpiresAt)`は現在のWorker Instance UUIDとClaim世代。`Observed`は状態・旧Owner・旧Epoch・Lease・`attemptCount`・必要なRetry時刻／コードの観測値。`now`は注入Clockから取得した要求時刻でありDBサーバー時刻ではない。
- HEADのPortはClaim系更新に`APPLIED` / `NOT_ELIGIBLE` / `OUTCOME_UNKNOWN`を使う。DynamoDB Repositoryの他の操作は戻り値・例外の個別契約を持つ。`OUTCOME_UNKNOWN`は送信後に成否を確認できない場合で、失敗・重複とは断定しない。全操作共通のOutcome型は実装されていない。
- 条件不成立後の単一Item再確認はStrong Read。Event・Outbox・Cursorを同一時点で判断する場合はFence確定後の`TransactGetItems`。読み取り直後にも他Workerが変更し得るので、次の更新で観測条件を再検証する。
- `CONFLICT`は盲目的な配送再送を意味せず、Owner・Epoch・状態とCursorの再評価が必要。通信断・Timeoutで書込み結果不明なら同じ条件付き操作の成功を推測せず照合する。全ての状態更新は対象Itemの存在を条件にし、DynamoDB Updateの暗黙新規作成を防止する。

### 操作一覧

| 操作・入力 | DynamoDB操作と条件／更新 | 結果・競合・再試行・読取り |
|---|---|---|
| 1. `pageOutboxShard(shard, limit, cursor)` | `Query`: `pk = :shardPk`、`limit <= 100`、`ExclusiveStartKey`は不透明Cursorから復元。更新なし | `OutboxPage(items, nextCursor)`。QueryはStrong Read。空ページでもLEKがあれば継続。Queryエラーは安全な読取り再試行候補、壊れたItemやCursorは`INVALID_DATA`で通知し、Itemを欠落させない。既存Portに実装あり |
| 2. `claimInitial(ref, observed, workerId, now)` | `UpdateItem`: 存在・`status=PENDING`・観測Epoch等が一致。`PROCESSING`、Owner、`claimEpoch=old+1`、Lease期限`now+60秒`、`updatedAt`を設定。`attemptCount`は0を確認し変更しない | 成功は新`Claim`。競合はStrong Read後に再評価。応答不明はClaim成立を照合し、重複加算しない |
| 3. `claimRetry(ref, observed, workerId, now)` | `UpdateItem`: 存在・`status=RETRY_WAIT`・承認された一時障害コード・`nextRetryAt <= now`・観測Epoch/回数一致・`attemptCount < 5`。Owner・`PROCESSING`・Epoch+1・Lease・`attemptCount+1`・`updatedAt`を一度に設定 | 成功時に枠消費。競合はStrong Readし再評価。応答不明はOwner・Epoch・回数の照合後に判断。同一要求のSDK再送設定と更新応答不明時の同一操作識別は要決定 |
| 4. `reclaimExpiredForReconciliation(ref, observed, workerId, now)` | `UpdateItem`: 存在・`PROCESSING`・旧Owner/Epoch/期限が観測値と一致・Lease期限切れ。Owner・Epoch+1・新Lease・`updatedAt`を設定し、`attemptCount`は変更しない | 新`Claim`は**照合のみ**に使用。5枠消費後も許可。条件失敗・不明時はStrong Readで再評価。新規配送権限の代替にしない |
| 5. `heartbeat(ref, claim, now)` | `UpdateItem`: 存在・`PROCESSING`・Owner/Epoch一致・有効Leaseを条件にLeaseと`updatedAt`を更新。Epoch・回数は変更しない | `APPLIED` / `CONFLICT` / `OUTCOME_UNKNOWN`。所有権不明なら配送を停止しStrong Read。20秒間隔・60秒Lease、時刻誤差の余裕は未決定 |
| 6. `findCursor(userId)` | `GetItem`、`ConsistentRead=true`。更新なし | `FOUND(cursor)` / `NOT_FOUND`等。読取り失敗は安全な再試行候補。Cursorが無ければSequenceに応じ第14節を適用。既存Portあり |
| 7. `findEvent(userId, timestamp, eventId)` / `verifyDuplicate(expected, actual)` | Event完全PK/SKで`GetItem` Strong Read。更新なし。比較は第15節 | `NOT_FOUND` / `MATCH` / `MISMATCH` / `UNVERIFIABLE`。後二者は保留。複数Itemの同時判定には操作12。既存Portは読取りのみ |
| 8. Delivery (`DynamoDbAuditRepository.deliver`) | `TransactWriteItems`でEvent Put・Outbox COMPLETED Update・Cursor Put/Updateの順。検証済みSnapshot、Claim、Cursor条件から3 Actionを構築 | Transaction成功応答後のみ配送成功。Hash / Snapshot不整合や条件不成立で送信を止め、応答不明は成功扱いしない。3 Action構築・Delivery結果のテストとDynamoDB Local ITがある。AWS実環境未検証 |
| 9. Retry / FAILED / Hold (`scheduleRetry`, `markFailed`, `hold`) | 条件付き`UpdateItem`で`PROCESSING`・Owner・Epoch・Lease・Delivery用途を確認する。Retryは許可コードと将来の`nextRetryAt`を保存。Holdは`RETRY_WAIT`と保留コードを保存しRetry時刻を除去。確定した5枠目の失敗は`FAILED` | Repositoryに実装済み。Workerから一時障害・結果不明・整合性異常へ接続。Unit TestでRetry、Hold、上限、結果不明を確認。AWS実環境での障害分類は未検証 |
| 10. Reconciliation Claim / Read / 判定 | Claim成功時にEpochを進め`attemptCount`を維持する。Fence後にEvent・Outbox・Cursorを整合確認し、配送済み・未配送候補・不整合等を判定する | Worker / Repository / Readerに実装済み。関連Unit TestとDynamoDB Local ITあり。照合不能・不一致では自動配送しない。管理者解決機能は未実装 |
| 11. `resolveAdministratively(...)` | 管理者認可、操作記録、条件付き再開 | **未実装。** FAILED解除、保留解消、Retry枠リセットを実行する経路はない。認可・記録の詳細も未決定 |
| 12. Cursor初期化・Sequence | Sequence 1でCursor不在の場合だけ、配送3 Action内の条件付きPut。後続は直前SequenceとVersionを条件に更新 | Delivery Transaction、Cursor関連Unit Test、DynamoDB Local ITあり。Sequence 2以上のCursor欠落は自動初期化しない。AWS実環境未検証 |

Retry待ち・保留への遷移とClaim属性の扱いは現行の条件付き更新に従う。HEADには保留`RETRY_WAIT`をReconciliation用途でFenceするClaimがあり、通常Retry Claimとは区別される。期限切れ`PROCESSING`のReconciliation ClaimもFenceを兼ねる。運用者による再開はAdmin Recovery未実装のため提供されない。

## 13. 配送Transactionの条件

全Actionは同一Account / Region、異なるItem、同一`TransactWriteItems`。以下はHEAD実装の3 Action条件を説明する。`s`は対象OutboxのSequence、`:owner`は現在Owner、`:epoch`は成功ClaimのEpoch、`:now`は注入Clockの要求時刻、`:expectedVersion`はStrong Read / 照合したCursor Version、`:previous = s - 1`、`:next = s`を表す。

1. **Event Put:** 完全PK/SKを生成し、`attribute_not_exists(pk) AND attribute_not_exists(sk)`。Eventは上書きしない。同じEvent IDでも別キーの全体一意性は保証しない。
2. **Outbox Update:** `attribute_exists(pk) AND attribute_exists(sk) AND #status = :processing AND claimOwnerId = :owner AND claimEpoch = :epoch AND leaseExpiresAtEpochMillis > :now AND claimPurpose = DELIVERY`。対象Outbox ID・User・Sequenceの整合性をKeyと入力で検証。`#status = :completed`、`updatedAt`、成功保持7日の`expiresAtEpochSeconds`を更新する。Claim / Retry属性の後処理の詳細は現行設計・実装に従う。
3. **Cursor:** Sequence 1かつCursor不在なら条件付き**Put**、それ以外は条件付き**Update**。詳細は第14節。どちらもAction 3であり4 Actionを追加しない。

`:now`はクライアントの要求時刻であり、コミット時刻にLeaseが実際に有効であることを単独では保証しない。Clock skew・時間余裕・停止条件は要決定。安全な所有権Fencingの核心は同一Outbox Itemの`PROCESSING`・Owner・Epoch条件と条件付き再Claimである。

HEAD実装はCancellation ReasonsをAction順に確認し、欠落・空・未知コードを成功や重複扱いせず保留する。Conditional Check Failureは`NOT_ELIGIBLE`として扱う。明示的に許可された一時障害だけRetryへ接続する。AccessDenied等のシステム異常は個別EventのFAILEDとして処理しない。AWS実環境での全Reason組合せ・認証応答は未検証。

旧配送と再Claim／保留が同一Outbox Itemで競合する場合、旧配送が先に3 Actionをコミットすれば、以後の再Claim／保留の`PROCESSING`条件は失敗する。再Claimが先に確定すればEpochが変わり、保留が先なら状態が変わるため、旧配送のAction 2条件は失敗しTransaction全体はコミットしない。競合エラーや応答不明なら勝者を決めつけず再読取りする。

## 14. Cursor初期化・順序

以下は承認済みのCursor初期化方針。独立した事前Cursor作成は行わず、配送の3 Actionを維持する。事前Strong Readは第3 ActionのPut / Update分岐に利用できるが、その読取りだけでTransaction時点の不在を保証しない。

- **Sequence 1・Cursor不在:** Action 3をCursor Putにし、Transaction内で`attribute_not_exists(pk) AND attribute_not_exists(sk)`を条件に`userId`・`itemType`・`lastDeliveredSequence=1`・`version=1`を設定する。Event・Outboxと同じTransactionでのみ生成する。条件不成立でTransactionが失敗した場合はCursorをStrong Readし、Event・Outboxの状態も必要に応じて照合して再評価する。条件失敗を配送済みと決めつけない。
- **Cursor存在:** Action 3をUpdateとし、`attribute_exists(pk) AND attribute_exists(sk) AND lastDeliveredSequence = :previous AND version = :expectedVersion`。`lastDeliveredSequence = :next`、`version = :expectedVersion + 1`。Sequence 2以上でも直前Sequence以外を許可しない。Cursor不在と読んだ後に別Workerが作った場合、Put条件失敗後に再読取りする。
- **Sequence 2以上・Cursor不在:** 自動初期化せず配送しない。欠落を即時破損と断定せず先行Sequenceの状態を調査し、順序待ちまたは整合性保留とする。順序待ちの具体的な監視・保留基準は未決定。

**Versionの責務:** Delivery Cursorの`version`は配送進捗Itemの楽観的競合制御に使う。初回配送で作成するCursorのVersionは今回の決定により1。既存の[AuditDeliveryCursor](../backend/src/main/java/com/projectalice/backend/audit/domain/AuditDeliveryCursor.java)は`version >= 1`を要求し、進行時に1増加する。一方、Sequence Counterの`version`は発行済みSequenceの業務Transaction用であり、現在の[生成処理](../backend/src/main/java/com/projectalice/backend/audit/infrastructure/persistence/dynamodb/DynamoDbAuditActionFactory.java)でも初期値は1だが、Cursor Versionとは別Item・別の更新系列であり、値を共有・比較しない。

**既存DB設計との整合:** [正式DB設計 §49.9](integrated/database-design.md#L4773)はユーザー単位の直前Sequence条件と配送3 Actionを要求する。Cursor不在・Sequence 1では、未配送の直前Sequenceを0として扱い、第3 Actionの不在条件付きPutが初回配送に対応する。既存DB設計には初期Putや初期Versionの具体値は明記されておらず、本節は今回の承認による具体化である。DB設計文書自体は今回変更しない。

Sequence 1でもCursorが既に存在し、直前SequenceとVersionが正しい場合の条件付きUpdateを許容するか、Cursor事前作成者との整合は未決定。Cursor Version overflow・壊れた属性を自動初期化しない。

## 15. Event復元・同一性

Outboxのトップレベル属性は`eventId`、`userId`、`sequence`、`eventType`、`severity`、`timestamp`、`schemaVersion`、`payload`等であり、Actor、Target、Operation ID、Recovery ID、Correlation ID、Event Hash / Hash Versionを別々のトップレベル属性としては持たない。HEADではVersion付き`eventSnapshot` Mapに元Eventの全属性（Hash / Versionを含む）を保存し、Mapperで復元する。Snapshot Mapper TestとDelivery Transaction Test / ITがSnapshotの復元・比較を扱う。Snapshotが欠落・不完全・未知Versionなら正常配送せず、推測補完しない。

配送はSnapshotからEventを再構築し、Outboxの既知属性との一致とHash検証を行う。Canonical Hash V1の細部は設計資料上未承認候補であり、実装の存在を承認とみなさない。Event KeyはTimestampをミリ秒精度で構成する一方、Snapshotの属性Timestampはナノ秒を保持する。別キーにまたがるEvent ID一意性や既存データ分布を含む移行判断は未確定。

**Hash Version 1仕様候補（未承認）:** 以下は具体化した候補であり、人間の承認前のため確定仕様ではない。

- Canonical JSONはRFC 8785 (JCS)、AlgorithmはSHA-256。JCS UTF-8バイト列のHashを小文字16進数で保存し、Version識別子候補を`JCS_SHA256_V1`とする。未知Versionは`UNSUPPORTED_VERSION`、過去Versionの検証器は維持する。
- 固定投影メンバーは`eventId`, `userId`, `sequence`, `eventType`, `severity`, `actorType`, `actorId`, `targetType`, `targetId`, `operationId`, `recoveryId`, `correlationId`, `timestamp`, `schemaVersion`, `payload`。`eventHash`, `hashVersion`と運用管理属性は除外。必須項目は`eventId`, `userId`, `eventType`, `timestamp`, `sequence`, `schemaVersion`。`severity`, Actor / Target, `recoveryId`等は任意で、欠落・NULLはJSON `null`。`operationId`・`correlationId`の必須性はEvent Type別Payload Schemaが定める。
- Payload Schema Version 1候補は`OPERATION_CREATED`と`OPERATION_PROCESSING_STARTED`だけを対象とする。Payloadは必須文字列`operationId`, `correlationId`を持つJSON Objectで、Event本体の同名値と一致必須。余分なプロパティ、NULL、重複キー、不正JSONは拒否し、不正JSONは`INVALID_EVENT`。未確認Event Type・構造は追加しない。Factoryの手組みJSONはエスケープ上の問題があるため、実装時はJSONライブラリで生成する。
- SequenceはCanonical投影上の10進文字列とし、Domain `long` / DynamoDB Number型は変更しない。TimestampはEvent属性の完全値をUTC・ISO 8601・小数秒9桁固定で表す。Instantのナノ秒を保持し、丸め・切り捨てなし、不足桁はゼロ埋め。既存Event Keyのミリ秒形式は維持し、Hashには属性Timestampを使う。Unicode正規化はしない。
- EventとSnapshotへ同一`eventHash`・`hashVersion`を永続化前に生成して保存する。2属性をペアで管理し、片方のみを不整合とする。Event / Snapshot不一致は配送不可、未知Versionは`UNSUPPORTED_VERSION`。
- 既存HashはVersion 1準拠とみなさず、一括再計算・書換えしない。人間の承認後に作成する新規Eventから適用する。Hash未設定Eventは`VALID`としない。既存Eventの再計算は独立した信頼できる証拠がある場合のみ検討する。

**残る判断事項:** 本候補の人間による承認、実DBのデータ分布と移行対象件数、再計算時に要求する独立証拠。実DBは未調査のため移行件数・対象は未確定。未確認の値を推測して補完せず、Hash検証不能は正常配送として扱わない。

## 16. シーケンス・Integration Test

**正常:** Strong ReadでOutbox・Cursorを確認 → InitialまたはRetry Claim → 20秒Heartbeat → Event復元・Sequence検証 → 3 Action条件付きTransaction → 成功を確認。初回Cursor不在ならSequence 1のみAction 3で不在条件付きCursor Putを使用する。

**競合:** 2 Workerが同じ観測値でClaim → 一方のみ成功 → 敗者は再読取り。旧EpochのHeartbeat・配送・保留は拒否。旧配送と再Claimのどちらが先に確定したかで結果を分け、取消理由または応答不明を照合する。

**UNKNOWN:** 旧Ownerの保留更新または期限切れの照合用再ClaimでFenceを確定 → 既に保留済みの場合は認可された照合方法を使用 → `TransactGetItems`でEvent・Outbox・Cursorを読む → 配送済み／Fence対象が未コミット／不整合／照合不能に区別 → 配送済みは整合性確認、未コミットはRetry枠・生成証拠を検証、5枠消費後の未配送・不明と不整合・照合不能は保留・管理者対応。Fence結果不明時はFenceが成功したものとして扱わない。

以下は設計上の検証項目とHEADにあるテスト範囲を区別して読む。HEADにはHash / Payload / Worker / Backoff / Claim / Delivery / ReconciliationのUnit Testがあり、`DynamoDbAuditRepositoryIT`、`DynamoDbAuditClaimRepositoryIT`、`DynamoDbAuditDeliveryTransactionIT`、`DynamoDbAuditReconciliationReaderIT`のDynamoDB Local ITがある。`AuditOutboxStreamsRuntimeTest`はMock ClientによるRuntime Testで、実AWS Streams接続テストではない。テストファイルの存在は実行成功を意味せず、本契約更新時にはテストを再実行していない。DynamoDB Localで再現しにくい応答・タイムアウトはAWS実環境確認の代替にならない。

- 205件ページング・100/100/5・型保持、100件評価予算、Shardの独立、1 MiB短縮・LEK継続。
- 初回・Retry・Lease再Claimの条件競合と`claimEpoch` / `attemptCount`、5枠後の照合、Claim応答不明。
- 旧EpochのHeartbeat・保留・配送拒否、Heartbeat対再Claim、旧配送対Fenceの双方の勝敗と3 Action全Rollback。
- Cursor不在・Sequence 1で第3 Actionの条件付きPutが成功し、Cursorの`lastDeliveredSequence=1`・`version=1`とEvent・Outbox COMPLETEDが同時に確定する。
- 事前Strong Readで不在を観測した後に別WorkerがCursorを作成した場合、Cursor Put条件が失敗しEvent・Outboxを含むTransaction全体がRollbackする。競合後のStrong Read・再評価を確認する。
- 同時初期化は一方だけが成功し、敗者はCursor・Event・Outboxを適切に再評価する。取消理由不明なら重複や配送済みと決めつけない。
- Sequence 2以上でCursor不在ならCursorを自動作成せず配送を行わず、先行Sequenceを調査する。存在時の直前Sequence不一致・Version競合も更新を拒否する。
- Delivery CursorのVersionとSequence CounterのVersionが独立して更新されること、Cursor不在時の初期化が追加の第4 Actionを伴わないこと。
- Event重複の一致・不一致・復元不能・別Timestamp、Eventのみ／Cursor不整合を自動修復しないこと。
- 各Actionの取消理由、欠落・空・未知・複数理由、Throttling、SDK内部再送、Timeout・結果不明、Fence後の原子的照合。
- FAILED・UNKNOWN保留の通常Claim除外、保留更新応答不明・DB停止、管理者未認可・操作記録不能・再開競合。

## 17. HEAD実装・検証状況

基準HEADは`5841c3032c5a83e13456d7893d6dea23c80786a2`。以下はコードと対応テストの存在を確認した状態であり、この文書更新時点でテストを再実行した結果ではない。

| 機能 | 実装状況 | テスト・環境で確認できる範囲 | 設計承認 |
|---|---|---|---|
| Hash V1生成・検証、Payload Schema V1 | 実装済み。固定15項目投影、JCS / SHA-256、Payload検証、未対応・不正Hash判定 | `AuditEventHashV1Test`、`AuditOutboxEventVerificationTest`等のUnit Test。Snapshot永続化・Delivery拒否はMapper / Repository系テストとLocal IT | **未承認候補。** `JCS_SHA256_V1`、JCS、Payload Schema V1は承認済み仕様ではない。本番配送可の根拠にできない |
| Snapshot生成・復元・照合 | 実装済み。元Event属性をSnapshotに保持し、配送前にHashとSnapshotを検証 | Snapshot Mapper、Action Factory、Delivery TransactionのUnit TestおよびDynamoDB Local IT | Snapshot / Outbox設計に従う。Hashの意味論は上記の承認待ち |
| Outbox Claim、Lease、Heartbeat、Epoch Fencing | 実装済み。初回／Retry／Reconciliation Claimを区別し、Retry Claim成功時のみattemptCountを増加 | Claim Repository Unit TestとDynamoDB Local IT。旧Epoch、重複Claim、Retry上限等のテストコードあり | 設計契約に従う |
| Retry、Hold、FAILED、例外分類 | 実装済み。許可一時障害、結果不明、Integrity異常を分岐。未知Cancellation Reasonを成功扱いしない | Backoff / Worker / Repository Delivery Unit Testと関連Local IT | 設計契約に従う。AWSサービス応答は未検証 |
| Reconciliation | 実装済み。Fence後にEvent・Outbox・Cursorを照合し、判断不能・不整合で自動配送しない | Worker / Reader Unit Testと`DynamoDbAuditReconciliationReaderIT`等 | 設計契約に従う。Admin Recoveryは未実装 |
| 3 Action Delivery、Cursor、Sequence | 実装済み。Event Put、Outbox COMPLETED、Cursorを単一Transactionにし、成功応答後のみ成功扱い | Delivery Transaction / Repository Unit Test、`DynamoDbAuditDeliveryTransactionIT`等 | 設計契約に従う。AWS実環境未検証 |
| Polling Scheduler | 実装済み。5分周期でWorkerを呼び、同一Runtimeの重複実行を抑止 | `AuditOutboxPollingSchedulerTest`、Worker並列テスト | 設計契約に従う |
| Streams Runtime | 実装済み。Spring Lifecycle、INSERT処理、Shard検出・親子制御、Iterator更新・再取得を実装し、共通Worker Claimへ接続 | `AuditOutboxStreamsRuntimeTest`のMock Clientテスト。AWS Streams実接続は未検証 | AWS側設定・IAMの実動作は未検証 |

### 未実装機能

- Admin Recovery、管理者認可・操作記録、FAILED解除・保留項目の人手再開。
- Audit Gap検出、Audit Monitoring、Recovery Notification、External Audit Preservation。
- 保存直後・24時間ごと・管理者調査／Recovery時の定期Hash検証ジョブ。
- AWS側のOutbox Streams有効化、IAM権限、配備・再起動・障害時の運用検証。

### 未決定事項

- Hash V1候補の人間承認、既存DBデータ分布・移行対象、信頼できる再計算証拠。
- 管理者操作の認可・監査責務、通知先・頻度、Clock skew / Lease余裕、SDK内部Retry上限等（第11節参照）。
- `SYSTEM_SHA256_V1`とPhase 2 Security Event契約は設計確定済み（`security-design.md` §31.19）。Audit Event / Snapshot / Mapper / Workerへの実装および関連テストは未完了。

### 本番利用・環境境界

Hash V1はコードに実装済みでも設計承認待ちのため、本番配送可能とは判定しない。管理者認可・Recoveryや監視等の未実装も本番運用上の制約である。Streams Runtimeのアプリ側コードは存在するが、`ALICE_AUDIT_STREAMS_ENABLED`、AWSテーブルStreams、IAM、監視・運用手順はAWS実環境で未検証。DynamoDB Local ITのテストコードがあることとAWS本番での動作確認は区別する。
