# Project Alice — R-02 Idempotency 正式仕様書

- **Document ID:** PA-PHASE2-R02
- **Version:** 2.0.0
- **Status:** Design Approved for Q1–Q94
- **対象Phase:** Phase 2 — Personal Memory
- **対象Operation:** MEMORY_EXPORT / MEMORY_RESTORE
- **最終設計判断:** Q1〜Q94

---

## 1. 目的

本仕様書は、Project AliceのGeneric OperationにおけるIdempotency（冪等性保証）の仕様を定義する。

同一のOperation Requestが複数回送信された場合でも、同一Idempotency Keyに対してOperationが重複作成・実行されることを防止する。

また、同一Idempotency Keyが異なるRequestに再利用された場合は、Conflictとして拒否する。

本仕様では以下を保証する。

1. 同一ユーザー・同一Idempotency KeyによるOperationの重複作成防止
2. Request内容の同一性検証
3. Secret Rotation後の既存Bindingの検証可能性
4. Request Schema・Digest仕様のバージョン整合性
5. DynamoDB Transactionによるデータ整合性
6. Binding有効期限経過後の安全な再利用

## 2. 適用範囲

### 2.1 対象Operation Type

Phase 2では以下の2種類のみを正式なGeneric Operation Typeとして定義する。

| Operation Type | 用途 |
|---|---|
| MEMORY_EXPORT | Memory Export |
| MEMORY_RESTORE | Restore Execute（Restore Plan作成は対象外） |

将来追加されるOperation Typeは、本仕様の対象外とする。

### 2.2 Request Schema

Request Schemaは既存のPhase 2設計で定義済みの項目のみを使用する。

以下のような未定義フィールドを先行導入してはならない。

- exportOptions
- scope
- formatVersion

ExportとRestoreは、それぞれ独立したRequest Schema Versionを持つ。

## 3. Idempotency Key

### 3.1 形式

Idempotency KeyはUUID v4とする。

- クライアント側で生成する。
- UUIDの構文、Version、Variantを厳密に検証する。
- UUID v4以外は受け付けない。
- 検証後、小文字に正規化する。
- 大文字・小文字の違いによって別Keyとして扱わない。

### 3.2 スコープ

一意性の範囲はユーザー単位とする。

- 同一ユーザー内ではExport / Restoreを横断して一意性を保証する。
- 異なるユーザー間では同じKeyを使用できる。
- Operation Typeが異なる場合も、同じKeyに異なるRequestを割り当てることはできない。

### 3.3 Key Hash

元のIdempotency KeyはDynamoDBに保存しない。

正規化済みUUIDのUTF-8バイト列をSHA-256でハッシュ化する。

| 項目 | 仕様 |
|---|---|
| アルゴリズム | SHA-256 |
| 入力 | 小文字に正規化したUUID文字列 |
| 文字コード | UTF-8 |
| 出力 | 32バイトBinary。PK埋め込み時は小文字16進表現 |

元のKeyは永続化しない。Binary Hash自体もBindingの独立属性として保存する。Binding KeyはQ93の確定形を使用し、Base64URL形式へ変更しない。

## 4. DynamoDB Binding設計

### 4.1 保存先

既存のMemory Tableを共有し、専用Binding Tableは追加しない。Operation、History、Bindingを既存PK/SK名前空間で区別する。

Operation本体とBindingは同一テーブルで管理し、PK/SKによってレコードを区別する。

### 4.2 キー構成

| 属性 | 値 | 型 |
|---|---|---|
| PK | MEMORY_OPERATION#IDEMPOTENCY#USER#<encodedUserId>#<hexKeyHash> | String |
| SK | KEY | String |
| keyHash | SHA-256出力 | Binary |

`encodedUserId`は既存Database DesignのユーザーID表現を使用する。`hexKeyHash`は小文字16進表現とする。既存Accepted PK/SK構造を変更しない。

### 4.3 Binding属性

| 属性 | 用途 |
|---|---|
| PK | ユーザー識別 |
| SK | Idempotency Binding識別 |
| keyHash | 32バイトBinaryのKey Hash |
| operationId | 対応するOperation ID |
| operationType | Operation Type |
| requestDigest | Request Digest |
| requestSchemaVersion | Request Schema Version |
| digestVersion | Digest仕様Version |
| secretVersion | HMAC Secret Version |
| createdAt | Binding作成日時 |
| expiresAt | Binding有効期限 |
| Cleanup関連属性 | `cleanupComplete`および既存TTL属性 |

各Versionは独立属性として保存する。

requestSchemaVersion、digestVersion、secretVersionを統合してはならない。

## 5. Binding有効期限

### 5.1 有効期間

全Generic Operation共通の基本保持期間を90日とする。Cleanup完了前にBindingを期限切れにしてはならない。Cleanup完了後の期限はOperation保持との整合を保ち、次の遅い時刻とする。

```text
expiresAt = max(createdAt + 90 days, cleanupCompletedAt + 90 days)
```

Cleanup完了時に期限を確定・更新する。再送で期限を延長しない。

### 5.2 期限切れ判定

Backendが取得した現在時刻を使用する。

判定条件：

`now >= expiresAt`

この条件を満たす場合に限り、Cleanup完了済みBindingを論理的に期限切れとする。Cleanup未完了なら`createdAt + 90 days`経過後も期限切れではない。

DynamoDB TTLによる物理削除完了を待ってはならない。

### 5.3 期限切れBindingの再利用

期限切れBindingがDynamoDBに残っている場合、既存Itemを条件付きUpdateで置換する。TTL物理削除を待たない。

更新対象：

- operationId
- operationType
- requestDigest
- requestSchemaVersion
- digestVersion
- secretVersion
- createdAt
- expiresAt

期限切れであることを条件に更新する。

Bindingの削除と再作成を別Transactionで実施してはならない。

## 6. Request Digest

### 6.1 目的

Request Digestは、同じIdempotency Keyで送信されたRequestの同一性を検証するために使用する。

単純なSHA-256ではなく、専用Secretを使用したHMAC-SHA-256を採用する。

### 6.2 Digest Version 1

| 項目 | 仕様 |
|---|---|
| Canonicalization | RFC 8785 JCS |
| HMAC | HMAC-SHA-256 |
| Domain Separation | ALICE_GENERIC_OPERATION_REQUEST_V1 |
| 文字コード | UTF-8 |
| 出力形式 | 小文字64文字の16進数 |
| Unicode正規化 | 実施しない |
| 日時 | RFC 3339入力、UTC正規化 |
| 配列 | 入力順を維持 |

Audit Eventで使用するJCS処理とは別の契約として管理する。

### 6.3 Canonical JSON構造

Canonical JSONは以下の構造とする。

```json
{
  "operationType": "MEMORY_EXPORT",
  "request": {
    "...": "..."
  }
}
```

operationTypeとrequestを分離する。

以下のVersion情報はCanonical JSONに含めない。

- requestSchemaVersion
- digestVersion
- secretVersion

これらはBindingの独立属性として管理する。

### 6.4 Schema Validation

Canonicalizationより前にStrict Schema Validationを実施する。

以下の場合はDigestを生成しない。

- 未定義フィールドが存在する
- 必須フィールドが不足している
- 型が不正
- Schemaで定義された制約に違反する

nullと省略は区別する。

明示的なnullはSchemaが許可する場合に限り受け付ける。

### 6.5 数値

数値型はRequest Schemaによって確定する。

独自の数値変換処理は実装せず、RFC 8785 JCSの数値正規化に従う。

### 6.6 日時

日時はRFC 3339形式とする。

- タイムゾーン必須
- タイムゾーンのない日時は拒否
- UTCに正規化してからJCSを実施

### 6.7 Unicode

UnicodeのNFC/NFKC正規化は実施しない。

入力されたUnicodeコードポイントを保持する。

### 6.8 Domain Separation

Domain Separation文字列：

`ALICE_GENERIC_OPERATION_REQUEST_V1`

HMAC入力は以下のBinary構造とする。

```text
[Domain Separation Length: 4 bytes]
[Domain Separation]
[Canonical JSON Length: 4 bytes]
[Canonical JSON]
```

両方のLengthはUTF-8エンコード後のバイト数を使用する。

Lengthの形式：

- 符号なし32ビット整数
- 固定4バイト
- Big-Endian

HMAC-SHA-256は、このBinary入力全体に対して実行する。

### 6.9 Requestサイズ制限

Canonical JSONのUTF-8バイト数に対して64 KiBの上限を設ける。

Domain SeparationおよびLength Prefixは上限判定に含めない。

上限を超過した場合、Digest生成前に拒否する。

HTTPステータスは413 Content Too Largeとする。

HTTP受信段階のサイズ制限も別途設定し、Canonicalization前の過大入力を防止する。

## 7. Secret管理

### 7.1 Secret Provider

環境ごとにSecret Providerを切り替える。

| 環境 | Secret Provider |
|---|---|
| Local | 環境変数またはGit管理外のSecretファイル |
| AWS | AWS Secrets Manager |

HMAC計算処理は共通実装とする。

Secretが取得できない場合はFail Closedとする。

### 7.2 Secret Version

secretVersionはProviderに依存しない論理IDとする。

例：

`generic-operation-hmac-v1`

Secret Version IDは一度使用した後、永久に再利用してはならない。

### 7.3 Active Secret Version

新規Bindingでは、アプリケーション設定で明示されたActive Secret Versionを使用する。

- Local：環境変数または設定ファイル
- AWS：環境・デプロイ設定

Providerによる自動選択やDynamoDBによるActive Version管理は行わない。

Operation TypeごとのSecret分離も行わない。

### 7.4 起動時取得

Backend起動時にActive Secretを取得し、メモリ上に保持する。

- 起動時取得に失敗した場合はBackend起動失敗
- 起動後はメモリ上のSecretを使用
- 定期再取得は行わない
- Provider側でSecretが削除されても、取得済みSecretで稼働を継続する
- 再起動時に取得できなければ起動失敗

### 7.5 Secretアクセス制御

Secretは通常のアプリケーションメモリに保持する。

HMAC計算サービスだけにSecretを注入する。

Application ServiceやRepositoryにSecretそのものを渡してはならない。

Secretは以下に出力してはならない。

- Application Log
- Exception
- Debug Output

利用終了後は可能な範囲でメモリ上の値を破棄する。

### 7.6 Secret Rotation

Secret Rotationはデプロイ制御で実施する。

切替手順：

1. 新規Operation受付を停止する。
2. 処理中のOperation受付処理を完了させる。
3. 新しいActive Secret Versionを設定する。
4. Backendインスタンスを切り替える。
5. 全インスタンスの起動・Secret読込・ヘルスチェックを確認する。
6. 新規Operation受付を再開する。

アプリケーション内に独自の分散切替制御機構は設けない。

既存Bindingの再送には、Bindingに保存されたsecretVersionを使用する。

### 7.7 旧Secret保持

有効なBindingが参照しているSecret Versionは削除してはならない。

DynamoDB TTLの物理削除状態だけを根拠に削除してはならない。

旧Secretを取得できない場合、Digest検証を省略せず、Operation受付を拒否する。

## 8. Digest生成・検証サービス

### 8.1 責務

Digestサービスは以下の操作を提供する。

- Digest生成
- Digest検証

Secretの取得・保持・参照はサービス内部に隠蔽する。

SecretそのものをApplication層に公開してはならない。

### 8.2 Digest比較

Digest比較にはConstant-Time Comparisonを使用する。

通常のString.equalsによる比較は禁止する。

### 8.3 Fail Closed

Digest生成または検証に失敗した場合はOperation受付を拒否する。

- 新規Operationを作成しない
- Bindingを変更しない
- Digest検証を省略しない
- 自動リトライを行わない

エラーコード：

`IDEMPOTENCY_SERVICE_UNAVAILABLE`

HTTPステータス：

`503 Service Unavailable`

Retry-Afterヘッダーは付与しない。

クライアント側の自動リトライも行わない。

再送する場合は呼び出し元の判断で実施し、同じIdempotency Keyを使用する。

## 9. Version管理

### 9.1 Request Schema Version

Operation Typeごとに独立管理する。

| Operation Type | 初期Version |
|---|---:|
| MEMORY_EXPORT | 1 |
| MEMORY_RESTORE | 1 |

整数の連番方式とする。

Schemaの互換性に影響する変更時にVersionを更新する。

欠番・再利用は認めない。

### 9.2 Digest Version

整数の連番方式とする。

Digest契約に影響する変更時に更新する。

欠番・再利用は認めない。

### 9.3 Version Registry

Registryは静的なアプリケーションコードで管理する。

登録内容：

- operationType
- requestSchemaVersion
- digestVersion

secretVersionはRegistryに含めない。

新しい組み合わせを追加する場合はアプリケーションリリースを必要とする。

有効なBindingが参照している組み合わせは削除してはならない。

### 9.4 再送時のVersion検証

既存Bindingに対する再送では、以下の順序で検証する。

1. Operation TypeとSchema Versionの組み合わせを確認
2. Digest Versionの対応状況を確認
3. Bindingに保存されたSecret Versionを取得
4. 保存済み仕様に従ってDigestを再計算
5. Constant-Time Comparisonで照合

既存BindingとRequest Schema Versionが異なる場合はConflictとする。

未登録のSchema Version × Digest Versionの組み合わせは拒否する。

エラーコード：

`UNSUPPORTED_VERSION_COMBINATION`

HTTPステータス：

`422 Unprocessable Entity`

旧Digest Versionの実装は、有効なBindingが参照する間は保持する。

## 10. Operation受付処理

### 10.1 新規Request

新規Requestの受付では以下を実施する。

1. Idempotency KeyのUUID v4検証
2. Keyの小文字正規化
3. Key Hashの生成
4. Request Schema Validation
5. Request Schema Versionの確認
6. Version Registryの確認
7. Canonical JSON生成
8. 64 KiBサイズ検証
9. Active Secret Versionを使用したDigest生成
10. Operation・History・BindingのTransaction保存

### 10.2 既存Bindingが存在する場合

1. BindingをStrong Readで取得
2. Bindingの有効期限を確認
3. 期限内なら既存Version情報を使用
4. Request Schema Versionを比較
5. Digest Versionを確認
6. 保存されたSecret Versionを取得
7. Digestを再計算
8. Constant-Time Comparisonで比較

Digest一致の場合：

既存Operationを返す。

Digest不一致の場合：

`IDEMPOTENCY_KEY_CONFLICT` を返す。

既存BindingおよびOperationは変更しない。

### 10.3 Schema Version不一致

同一Idempotency KeyでもSchema Versionが異なる場合は再利用を拒否する。

新しいSchema Versionを利用する場合は、新しいIdempotency Keyを使用する。

## 11. DynamoDB Transaction

### 11.1 保存単位

以下の3つを単一のDynamoDB Transactionで保存する。

1. Generic Operation
2. Operation History
3. Idempotency Binding

全件成功または全件失敗とする。

部分保存を許可しない。

### 11.2 Transaction失敗

失敗原因に応じて処理を分岐する。

| 原因 | 処理 |
|---|---|
| Binding競合 | Binding再取得・Digest検証 |
| Operation ID競合 | 受付失敗 |
| DynamoDB一時障害 | 受付失敗 |
| その他の内部障害 | 受付失敗 |

自動リトライは行わない。

### 11.3 Binding競合

複数Requestが同じ期限切れBindingを更新した場合：

1. 条件付き更新に成功したRequestのみがBindingを更新する。
2. 失敗したRequestはBindingを再取得する。
3. 再取得したBindingのVersionを確認する。
4. Digestを検証する。
5. 同じRequestなら既存Operationを返す。
6. 異なるRequestならConflictを返す。

同一Requestの同時送信によるOperation重複を防止する。

## 12. エラー仕様

| エラーコード | HTTP | 内容 |
|---|---:|---|
| IDEMPOTENCY_KEY_CONFLICT | 409 | 同一Keyで異なるRequest |
| OPERATION_CONFLICT | 409 | Operation ID競合 |
| IDEMPOTENCY_SERVICE_UNAVAILABLE | 503 | Digest生成・検証サービス利用不能 |
| OPERATION_SERVICE_UNAVAILABLE | 503 | DynamoDB一時障害 |
| UNSUPPORTED_VERSION_COMBINATION | 422 | 未登録Version組み合わせ |
| INTERNAL_ERROR | 500 | その他の内部障害 |
| Requestサイズ超過 | 413 | Canonical JSONが64 KiB超過 |

Digest不一致時の外部応答は汎用的なConflictとする。

Digest値、Secret、内部の検証詳細は外部に公開しない。

### 12.1 内部ログ

Digest不一致時は以下のみ記録する。

- Operation Type
- 既存Operation ID
- Digest Version
- Request Schema Version
- Secret Version
- 発生日時

以下は記録しない。

- Digest値
- Secret
- Idempotency Key
- Idempotency Key Hash
- Correlation ID
- Backend Instance ID

## 13. Binding有効期限切れ後の処理

Bindingが期限切れになった場合、同じIdempotency Keyの再利用を許可する。

DynamoDB TTLの物理削除完了は待たない。

既存Bindingが残っている場合は、期限切れを条件に条件付き更新する。

新しいRequestが同時に複数到着した場合は、Transaction競合処理に従う。

## 14. セキュリティ要件

以下を必須とする。

1. HMAC SecretをGitに保存しない。
2. Secretをログに出力しない。
3. SecretをApplication ServiceやRepositoryに公開しない。
4. Digest比較はConstant-Time Comparisonを使用する。
5. Digest検証失敗時はFail Closedとする。
6. 旧Secret Versionを有効なBindingが参照している間は削除しない。
7. 旧Digest Versionの実装を必要期間保持する。
8. 未登録Versionの組み合わせを受け付けない。
9. Idempotency Keyの元値をDynamoDBに保存しない。
10. Bindingの再利用は条件付き更新で行う。

## 15. 既存Phase 2設計との接続

本仕様は既存Generic Operation LifecycleおよびOperation Repositoryを前提とする。

既存設計との接続では以下を確認する。

- Operation本体のoperationTypeとの整合性
- Operation HistoryとのTransaction整合性
- BindingのStrong Read
- DynamoDB条件付き更新
- expiresAtの論理期限判定
- 既存Operationの保持期間との整合性
- Request Digestの生成責務とRepository責務の分離

RepositoryはRequest Digestを受け取って永続化する責務を持ち、Digest生成自体は専用サービスが担当する。

## 16. 実装時の追加確認事項

以下は既存設計との同期または、提供されたQ判断だけでは決められない事項である。既存Accepted契約を黙って書き換えず、未解決として扱う。

| 項目 | 実装時の確認 |
|---|---|
| Request Projection | Restore ExecuteのPlan設定をDigest用Canonical Requestへどう投影するか |
| Restore Digest | Plan ID / Archive Digestの取得元は特定済み。Plan設定のProjectionとIf-Matchの扱いを確定する |
| API文書同期 | §40.6 Export Idempotency契約がQ89と矛盾。Restore Plan CreateとExecuteの境界も明記が必要 |
| Database文書同期 | §49.4へ確定PK/SK、Binary `keyHash`属性、Cleanup後90日期限を反映する必要がある |
| Version Retention | Q94により自動削除なし。旧Secret / Digest Versionは手動管理し、参照追跡Cleanupを作らない |
| Migration | 既存Generic BindingはVersion属性とBinary Key Hashを持たない。移行・既存Item適用の設計は未決定 |
| Test Vector | RFC 8785/HMACの固定Test VectorとSchema別Projection値を実装前に固定する |

旧Secret・旧Digest Versionの削除はPhase 2では自動化せず、手動管理とする。Binding参照状況に基づく自動削除・Version参照追跡による自動Cleanupも実装しない（Q94）。

## 17. 完了条件

R-02の実装完了判定には、最低限以下を満たすこと。

- UUID v4の検証・正規化
- Key Hashの生成とBinary保存
- Strict Schema Validation
- RFC 8785 JCS
- HMAC-SHA-256
- Domain SeparationとLength Prefix
- Constant-Time Comparison
- Secret Providerの環境別切替
- Active Secret Versionの明示設定
- 起動時Secret取得
- 旧Secret Versionによる既存Binding検証
- Version Registry
- Operation・History・Bindingの単一Transaction
- 同時Requestの競合制御
- 90日間のBinding有効期限
- 期限切れBindingの条件付き再利用
- Fail Closed
- エラー分類
- ログへのSecret・Digest・Key情報漏洩防止

Unit Test、DynamoDB Local Repository Integration Test、API Integration TestおよびConcurrency / Security Testで上記を検証する。AWS実環境を使った動作検証はPhase 2対象外とする。

---

## 18. 設計状態

**R-02 Idempotency：Q1〜Q94 Design Approved。**

Q1〜Q94の判断を本文と追跡表へ反映する。Q93は既存Accepted Binding PK/SKを保持し、Q94はVersion自動削除・参照追跡自動CleanupをPhase 2から除外する。

既存契約との矛盾は下記§26へ記録し、関連資料の更新を別作業として扱う。本書のQ89〜Q92はこの作業指示で上書きされた既存記述に優先するが、他資料のAccepted記述を自動変更するものではない。

## 19. Operation Type別API適用範囲とRequest Schema

### 19.1 MEMORY_EXPORT — Request Schema Version 1

API Design §40.4のRequest Bodyを基礎とする。

| 項目 | 型・制約 | Digest上の扱い |
|---|---|---|
| `passphrase` | 必須String、12〜128 Unicode Code Point、最大512 UTF-8 Byte、Whitespaceのみ不可。Trim / Normalize / Case変換なし | Q89は既存Export Request SchemaをDigest対象定義の根拠とする。Passphraseは唯一のBody項目でArgon2idによる暗号化Key導出に使われるため、Q89と既存SchemaからDigest Projectionへ含めると導く（既存仕様の直接記述ではなく、Q89の適用解釈） |
| Unknown Field | 拒否 | Digestを生成しない |
| `null` / 非String / 空Object | 拒否 | Digestを生成しない |

HTTP Body上限は4 KiB。Q89によりExportはGeneric Operation Idempotency対象で、Idempotency-Keyは必須。同じKey・同じPassphrase Requestなら既存Operationへ収束し、異なるPassphraseは異なるDigestとなり409とする。新しいExportは新Keyを使う。Passphraseの原文はBindingやLogへ保存せず、Canonical RequestとHMAC計算中にのみ扱う。

**既存資料で確認できた事実:** Passphraseは必須の唯一のRequest Body項目で、12〜128 Unicode Code Point / 最大512 UTF-8 Byte。値はTrim / Unicode Normalize / Case変換されず、Argon2id KDFでArchive暗号化用Keyを導出する。SaltとNonceはArchiveごとに新規生成される。Export再送は同じPassphraseで可能とされ、Backend実装は見つからない。

**Q89の適用解釈:** Request SchemaをDigest対象の根拠とし、DigestはRequestの意味的同一性を判断する。Passphraseが唯一のRequest項目で、Archive暗号化Keyに影響するため、PassphraseをDigest Projectionへ含める。Q91のPassphrase除外判断はRestore/Planの契約でありExportへ適用しない。この包含判断はQ89と既存資料から導くもので、API Designの直接記述ではない。

既存API Design §40.6はExportにIdempotency-Keyを要求せず、Retryで別Archiveを作るAccepted契約であり、Q89と矛盾する。API Designの更新は本作業対象外のため、本仕様書はQ89を優先し、API文書同期を残作業として記録する。

### 19.2 MEMORY_RESTORE — Execute Request Schema Version 1

Generic Operationの対象はRestore Executeのみとする。Restore Plan Createは対象外であり、Archive Digestによる既存のPlan作成収束契約を維持する。

API Design §40.18のExecute Request:

| 項目 | 型・制約 | Digest上の扱い |
|---|---|---|
| Path `restorePlanId` | Path Parameter。`/memory-restore-plans/{restorePlanId}/execute` | Plan Resourceを特定し処理結果に影響する。Q91によりPlan IDとして一度含め、固定Route文字列を重ねてDigest化しない（Projection上の扱いは設計解釈） |
| Archive Digest | `MemoryRestorePlan.archiveDigest` | Q91により含める。Memory Design §20.14ではEncrypted ArchiveのExact Byte列に対するSHA-256。Plan作成時に取得しPlanへBinding、Execute前に再確認 |
| Request Body `confirmationToken` | 必須Opaque String、API入力・単回利用検証を行う | Q91により除外。認証・認可・確認は省略しない |
| Restore設定Body | Execute Bodyは`confirmationToken`のみ。設定値は事前のPlan PATCHで保存 | Q91では設定BodyがDigest対象。API §40.14–40.16の`resolutions`, `preferencesChoice`, `reintroductionConfirmed`, `deletionHistoryWarningAcknowledged`がPlanへ保存されるが、Digest Projectionへ含める正規形・選択集合は未定義 |
| `If-Match` | Execute Request Header。Strong Plan ETag / Plan Version precondition | API §40.17–40.18で現行Plan Versionとの一致をExecute前に検証。Q91は意味的影響がある場合のみDigest対象。独立した意味的影響は既存資料に明記なし。Plan ID・Archive Digest・保存設定の完全Projectionがあれば、ETagは事前条件として検証し別途Digestへ含めない案が考えられるが未確定 |
| Passphrase | Execute Bodyに存在しない | 対象外 |

Body上限は4 KiB。UUID v4 Idempotency-Key、Strong `If-Match`、Confirmation Tokenはすべて必須。Plan IDはPathから、Archive DigestはPlanの`archiveDigest`から取得できる。Plan設定は事前PATCHで入力・Validationされ、Execute時にはPlan状態とConfirmation Token Bindingが再検証される。BackendにはこれらAPI実装が見つからない。未決事項は設定値の固定Canonical Projection、Planの読取・Digest・Execute間の一貫したSnapshot境界、If-Matchを別途Digestへ含める必要性である。

### 19.3 Canonical Projection

Canonical JSONは`{"operationType": ..., "request": {...}}`の固定構造とし、Request内のメンバーはStrict Schema Validation後のOperation Type別Projectionから生成する。`correlationId`と`createdAt`は含めない。Request Schema Version、Digest Version、Secret Versionも含めない。

Q91で明示されていないメンバーの名前・値源・順序を推測で追加しない。Schema / Projectionが未解決のOperation Typeは受付・Digest生成へ接続しない。

## 20. Validation・Digest・Acceptance順序

1. Authentication / User scopeを確認する。
2. UUID v4 / RFC 4122 Variantを厳密に検証し、小文字化する。
3. Operation TypeとRequest Schema Versionを確認する。
4. Strict Schema Validationを行い、未知項目・欠落・型・制約違反を拒否する。Nullと省略を区別する。
5. Static RegistryでSchema × Digest Versionを確認する。
6. Key Hashを小文字UUID UTF-8のSHA-256で生成する。
7. Existing BindingをStrong Readする。再送なら保存済みSchema / Digest / Secret Versionを順に検証し、保存Secret VersionだけでDigestを再計算する。
8. Operation Type別ProjectionをRFC 8785 JCSで正規化する。日時がSchemaに含まれる場合はRFC 3339 + timezoneを検証しUTC化する。Unicode正規化はしない。Array順序は保持する。
9. Canonical JSON UTF-8が64 KiB以下であることを確認する。
10. DomainとCanonical JSON双方に4-byte unsigned big-endian byte-length prefixを付けたInputに対しHMAC-SHA-256を実行し、小文字64文字hexを生成する。
11. Existing BindingならConstant-Time比較し、一致時だけ指示先Operationを返す。不一致は409、既存データは変更しない。
12. 新規作成はOperation / 初期History / Bindingを単一Transactionに含める。既存R-01契約上必要なLock Condition、Pending Index、Audit Action等も既定の原子性に含め、R-02仕様で削除・置換しない。

Canonical JSON上限超過は413。未登録Version組み合わせは422。Digest / Secret処理障害は503、Fail Closedで自動Retry・Retry-Afterなし。

## 21. Binding Data Model / Lifecycle

Bindingは既存Memory TableのItemであり、新Table / GSIを追加しない。Keyは次の通り。

```text
PK = MEMORY_OPERATION#IDEMPOTENCY#USER#<encodedUserId>#<lowercase-hex-keyHash>
SK = KEY
```

`keyHash`属性は32-byte Binary。Operation TypeはKey Hashに含めず、Digestに含める。

Bindingは`operationId`, `operationType`, `requestDigest`, `requestSchemaVersion`, `digestVersion`, `secretVersion`, `keyHash`, `createdAt`, `expiresAt`および既存Cleanup属性を持つ。元Keyは保存しない。

Cleanup未完了中はBinding再利用・期限切れを禁止する。Operation削除およびCleanup完了を確定する既存最終TransactionでBindingをCleanup Completeとし、期限を`max(createdAt + 90d, cleanupCompletedAt + 90d)`に確定する。TTLは物理削除に使えるが論理判定はApplicationが行う。論理期限到達前の再利用は禁止する。

## 22. Transaction・競合契約

- Binding不在時は条件付きPutを行う。
- 同一Keyの作成競合ではStrong Readし、勝者BindingのVersionに対応するDigestを再計算して比較する。
- 同一Requestのみ勝者Operationへ収束し、DigestまたはOperation Typeが異なれば409。
- Cleanup済みBindingの期限切れ再利用は同じBinding ItemへのConditional Updateとし、Cleanup関連TTL等を解除する。
- Operation、History、Bindingの一部だけが保存された状態を許可しない。
- Transaction失敗はCancellation Reasonに従って分類する。Binding競合は再取得・検証、Operation ID競合は拒否、その他は失敗として扱う。失敗理由のない自動Retryは禁止。

## 23. Error Contract / Logging

| 条件 | Code | HTTP |
|---|---|---:|
| Key競合・Digest不一致 | `IDEMPOTENCY_KEY_CONFLICT` | 409 |
| Operation ID競合 | `OPERATION_CONFLICT` | 409 |
| Digest / Secret利用不能 | `IDEMPOTENCY_SERVICE_UNAVAILABLE` | 503 |
| DynamoDB一時障害 | `OPERATION_SERVICE_UNAVAILABLE` | 503 |
| 未登録Schema × Digest Version | `UNSUPPORTED_VERSION_COMBINATION` | 422 |
| その他内部エラー | `INTERNAL_ERROR` | 500 |
| Canonical JSON 64 KiB超過 | Request-size error | 413 |

`Retry-After`は返さず、Client自動Retryもしない。Digest不一致時の内部ログはOperation Type、既存Operation ID、Digest Version、Request Schema Version、Secret Version、Timestampに限定し、Digest、Secret、Raw Key / Key Hash、Correlation ID、Backend Instance IDは記録しない。

## 24. Phase 2 Scope・除外範囲

**対象:** MEMORY_EXPORT / MEMORY_RESTORE ExecuteのGeneric Operation Idempotency、Validation、Key Hash、Version Registry、JCS / HMAC、Secret Provider、Binding / Expiry、API適用、Error Mapping、Local Unit / DynamoDB Local Repository Integration / API / Concurrency / Security Tests。

**対象外:** AWS実環境検証（Secrets Manager、IAM、DynamoDBを含む）、Restore Plan CreateへのGeneric Operation適用、将来Operation Type、旧Secret / Digest自動削除、動的Registry、DynamoDBによるActive Version、分散Secret切替、Client自動Retry、未定義Request Schema項目追加。

## 25. 設計判断の追跡

| 判断番号 | 反映箇所 |
|---|---|
| Q1–Q6 | §2、§19、§24（対象Operation、Request項目、Digestに含めない相関 / 生成時刻） |
| Q7–Q48 | §6–§10、§14、§20、§23（JCS / HMAC、Secret、Version、Validation、Fail Closed、Logging） |
| Q49–Q64 | §3–§5、§21–§22（Binding期限、Key形式・Hash、既存Key構造、Transaction・競合） |
| Q65 | §23（Error Code / HTTP） |
| Q66–Q75 | §9、§19–§20（Schema / Digest Version、Registry、Version再送検証） |
| Q76–Q86 | §6、§19–§20（Canonical JSON、Length Prefix、64 KiB） |
| Q87–Q88 | §4、§21、§7（Binding属性、Cleanup連動、旧Version保持） |
| Q89 | §19.1（ExportをGeneric Idempotency対象にする） |
| Q90 | §19.2（Restore Executeのみ。Plan Create除外） |
| Q91 | §19.2–§19.3（Restore Digest Projection） |
| Q92 | §5、§21（Cleanup完了後の`max(createdAt+90d, cleanupCompletedAt+90d)`） |
| Q93 | §3.3、§4.2、§21（既存Accepted PK/SKを維持。小文字hexKeyHashをPKに使用し、32-byte Binary属性も保持。Base64URL化や旧Key形式への移行なし） |
| Q94 | §7.7、§16、§24（旧Secret / Digest Versionは手動管理。自動削除・Binding参照追跡によるCleanupなし） |

## 26. 未解決事項・既存契約との差分

以下は独自に確定せず、該当設計の同期・判断を必要とする。

1. API Design §40.6はExport Idempotency-Keyを不要としRetryで別Archiveを作るが、Q89はKey必須・同Request再利用を定める。
2. Export PassphraseはAPI Requestの唯一のBody項目でArgon2id Key Derivationへ使用される。Q89に沿いDigest Projectionへ含めるのが妥当という結論は既存事実からの設計解釈であり、API DesignにはDigest規則が直接書かれていない。
3. API §40.18のExecute BodyはConfirmation Tokenのみ。Plan ID、Archive Digest、Plan設定の値源は特定できるが、Q91がいうRestore設定BodyのCanonical Projection、状態Snapshot境界が未確定。Confirmation Tokenは対象外。
4. `If-Match`はPlan Version preconditionとして検証される。設定内容とPlan IDをDigest化する際に、ETagを別メンバーとして含める必要性は未決定。
5. Database Design §49.4のTTL / Cleanup記述はQ92の具体期限との同期が必要。Binding PK/SKはQ93で既存構造を維持し、Base64URL方式へ移行しない。
6. 既存コードにはGeneric Request Digest生成、Schema / Version Registry、Generic Secret Provider、Version属性、Export / Restore API適用がない。Repositoryが任意String digestを受け取る現状は完全仕様を満たさない。
7. Generic Operation Binding persistence pathの`keyHash`は現在Stringであり、Q93の32-byte Binary属性契約と異なる。PK中のHashは既存のlowercase hex表現であり、Base64URLへ変更しない。
8. Q94により旧Version自動削除・Binding参照追跡CleanupはPhase 2実装対象外。手動管理とする。
