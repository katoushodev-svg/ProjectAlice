# Project Alice - Security Design

## 1. Document Information

| Item | Value |
|---|---|
| Document | `security-design.md` |
| Project | Project Alice |
| Target | Phase 1 Security Detailed Design / Phase 2〜4 Security Architecture |
| Status | Approved baseline; G-01-B design contract closed; implementation and verification remain open |
| Last Updated | 2026-12-06 JST |

本ドキュメントは、Project AliceにおけるNetwork Boundary、Authentication、Authorization、Secret、Personal Data、External Provider、Logging、Tool Permission、Agent ExecutionおよびIncident ResponseのSecurity Designを定義する。

Phase 1は実装へ直接投入できる詳細度まで確定する。Phase 2〜4はArchitecture、責務、Trust Boundary、Permission、ApprovalおよびAudit要件を確定し、具体的なCloud Service、Identity Providerまたは暗号Library等は実装時再確認としてよい。

本ドキュメントで定義するSecurity Invariantを、AI Coding Assistantまたは開発者が一般Configurationだけで無効化してはならない。

---

## 2. Related Documents and Ownership

| Document | Responsibility |
|---|---|
| `product-definition.md` | Aliceの目的・Product Identity |
| `requirements.md` | Functional / Non-functional Requirement |
| `mvp.md` | Phase Scope |
| `alice-architecture.md` | System Architecture・Trust Boundary |
| `repository-structure.md` | Repository / Feature Boundary |
| `backend-design.md` | Backend Layer・Dependency・Exception Boundary |
| `api-design.md` | HTTP / SSE Contract・Validation・Safe Error |
| `database-design.md` | DynamoDB Data・Retention・Cursor署名・AWS Permission |
| `ai-design.md` | AI Data Flow・Prompt Injection・Provider Security・Observability |
| `development-environment.md` | Local Environment・Run Procedure |
| `test-design.md` | Security Testの実行分類・Framework・Scanner・CI Command / Gate |
| `decisions.md` | Accepted Architecture Decision |

本ドキュメントはApplication全体のSecurity PolicyのSource of Truthである。API Field、DynamoDB ItemまたはAI Provider Mappingの詳細は、それぞれの所有Documentを優先する。

Document間の矛盾を発見した場合、実装者が安全そうな方を推測で選ばず、実装前にDesignまたはADRを整合させる。

---

## 3. Security Goals

Project Aliceでは次を保護する。

- OpenAI API Key、Cursor Signing Keyおよび将来のExternal Credential
- Conversation HistoryとPersonal Memory
- Alice Promptと内部Configuration
- Tool Argument / Result
- PC、BrowserおよびVoiceから取得する情報
- UserのFile、Application、Cloud ResourceおよびAccount
- OpenAI / AWS等の利用枠とCost
- Aliceが提案、承認、実行した操作のTraceability

基本原則:

1. Default Deny
2. Least Privilege
3. Data Minimization
4. SecretをClient、Prompt、PersistenceまたはLogへ漏らさない
5. LLM OutputをPermissionまたは実行権限とみなさない
6. External ContentをUntrusted Dataとして扱う
7. 危険操作は対象を明示したApproval後だけ実行する
8. Security Boundary変更を一般的な実装詳細として扱わない

---

## 4. Security Scope by Phase

| Phase | Required Security Design | Implementation Scope |
|---|---|---|
| Phase 1 | Localhost、Secret、Conversation Data、OpenAI、Logging、Safe Error | 本DocumentのPhase 1項目を実装する |
| Phase 2 | Personal Memory分類、利用目的、訂正・削除、Context最小化、およびQ2で決定した最低限のAuthentication / Authorization / USER Scope / Privacy Permission | 最小統合契約を§31.18〜31.19および参照先へ記録済み。G-01-B設計GateはCLOSED。実装Gateは別途判定 |
| Phase 3 | Tool Permission、Approval、Credential Isolation、Audit | Phase 1では設計のみ |
| Phase 4 | Agent制限、PC / Browser Sandbox、Backend-Agent認証、Voice Privacy | Phase 1では設計のみ |

Phase 2〜4の空Security Component、Permission Interface、Audit TableまたはAuthentication InfrastructureをPhase 1へ先行実装しない。

---

## 5. Threat Model and Assumptions

### 5.1 Phase 1 Trust Assumptions

Phase 1では次を前提とする。

- Single User
- Developer Machine上のLocal Development
- BackendはLoopbackだけでListenする
- Developer MachineのOS AccountはUser本人が管理する
- BackendをPublic Internetへ公開しない
- Flutter、BackendおよびDynamoDB Localは同一の信頼された開発環境で利用する

### 5.2 Protected Against

- Backend Portの意図しないLAN / Internet公開
- RepositoryやLogへのCredential混入
- API ResponseからのInternal Detail漏洩
- OpenAI / AWS SDK Objectの上位Layerへの漏洩
- Conversation Contentの無条件Logging
- Providerへ送信するDataの過剰化
- 重複送信による意図しないAI API呼び出し
- 将来のPrompt InjectionによるPermission回避
- LLM提案からPC / Tool操作への直接実行

### 5.3 Out of Scope for Phase 1

- OS AdministratorまたはRoot権限を取得したMalwareからの完全防御
- 物理的に奪取され、Disk Encryptionも解除されたDeveloper Machine
- Public Service向けDDoS Protection
- Multiple User間のData Isolation
- Cloud Account全体のOrganization Governance

これらが不要という意味ではない。Phase 1の前提を超える利用を開始する前にSecurity Architectureを更新する。

---

## 6. Data Classification

| Classification | Examples | Rule |
|---|---|---|
| Secret | API Key、Access Token、Cursor Signing Key、AWS Secret | Source、Log、Conversation、Memoryへ保存しない |
| Sensitive Personal Data | Conversation、Personal Memory、Audio、Screenshot、File Content | 必要な目的に限定し、DefaultでLogへ出力しない |
| Internal Security Data | Prompt、Permission Policy、Audit Detail、Internal Endpoint | Clientへ不要に公開しない |
| Internal Identifier | `requestId`、`conversationId`、Provider Request ID | Contentを埋め込まず、用途と公開範囲を限定する |
| Public Configuration | Port名、Environment Variable名、非Secret Default | Repositoryへ保存可能 |

HashまたはFingerprintへ変換しただけでPersonal Dataではなくなるとはみなさない。元Dataとの照合に利用できる値はInternal Security Dataとして扱う。

---

## 7. Phase 1 Trust Boundaries and Data Flow

```text
Flutter
  │ HTTP / localhost
  ▼
Spring Boot Backend
  ├── HTTP / localhost ──→ DynamoDB Local
  └── HTTPS ─────────────→ OpenAI API
```

Phase 1で信頼境界を越えるDataは次のとおりである。

| Flow | Data | Security Rule |
|---|---|---|
| Flutter → Backend | User Message、Idempotency Key | API Validation後に処理する |
| Backend → Flutter | Conversation、SSE Delta、Safe Error | Secret、Stack Trace、Provider Detailを含めない |
| Backend → DynamoDB Local | Conversation、Message、Idempotency State | Loopback限定。ConversationのSource of Truth |
| Backend → OpenAI | Prompt、選択済みHistory、Current Message | HTTPS、最小化、`store=false` |

Input Token Count RequestとText Generation Requestは、それぞれOpenAIへPromptと選択済みConversation Contentを送信する。Token CountがLocal処理ではないことを実装者とUserが認識できるよう、Data Flow上のExternal Transferとして扱う。

---

## 8. Phase 1 Network Boundary

### 8.1 Standard Configuration

Phase 1 Backendは次を必須とする。

| Item | Decision |
|---|---|
| Backend Bind | `127.0.0.1` |
| DynamoDB Local Bind | `127.0.0.1:8000` |
| Public Internet Inbound | Prohibited |
| Flutter → Backend | Local HTTPを許可 |
| Backend → OpenAI | HTTPSのみ |
| Actuator | Backendと同じLoopback Boundary |

`0.0.0.0`、`::`またはLoopback以外のAddressをPhase 1標準Profileで使用してはならない。

### 8.2 Startup Validation

Local Profileでは起動時に次を検証する。

- Backend Bind AddressがLoopbackである
- DynamoDB EndpointがLoopbackである
- DynamoDB LocalのHTTP利用はLocal Profileだけである
- OpenAI Base URLが公式HTTPS Endpointである
- ActuatorがLoopback以外へ公開されていない

安全条件を満たさない場合、警告だけで継続せずStartupを失敗させる。

### 8.3 Flutter Device / LAN Exception

Flutter実機からDeveloper Machineへ接続する場合、Loopbackでは通信できない。

LAN Accessは一般Environment Variable一つで有効化できる隠れたModeとして実装しない。必要になった時点で次を決定し、`security-design.md`と`development-environment.md`を先に更新する。

- 接続するPrivate Network
- Bind Address
- OS FirewallのSource制限
- Backend Authenticationの要否
- TLSまたはDevelopment Certificate
- CORS / Origin Policy
- 利用終了後の無効化手順

LAN Accessを開始しただけでPublic Internet Accessが許可されたことにはならない。

### 8.4 CORS and CSRF

Phase 1のNative Flutter ClientはBrowser CORS Enforcementを前提としない。BackendはDefaultでCORSを有効化せず、`*` Originを許可しない。

Phase 1はCookieまたはBrowser Session Authenticationを使用しないため、CSRF Token Infrastructureを追加しない。将来Flutter WebまたはCookie Authenticationを導入する場合、CORSとCSRFを同時に再設計する。

CORSはAuthenticationまたはNetwork Access Controlの代替ではない。

---

## 9. Authentication and Authorization

### 9.1 Phase 1 Decision

Phase 1ではAuthenticationおよびAuthorizationを実装しない。

理由:

- Single User
- Loopback限定
- Public Backendではない
- Multi User、Remote AccessおよびCloud公開がPhase 1 Requirementにない

JWT、OAuth、OpenID Connect、Amazon CognitoまたはSpring Securityを、将来利用する可能性だけを理由に追加しない。

### 9.2 Invalidating Conditions

次のいずれかが発生した場合、AuthenticationなしというDecisionは無効になる。

- BackendをLoopback以外へBindする
- LAN外またはInternetから接続する
- AWSへBackendをDeployする
- Multiple Userを扱う
- PC AgentへRemote Commandを送る
- Toolで外部AccountまたはResourceを変更する
- Sensitive MemoryへRemote Accessする

この場合、実装前にIdentity、Session、Token Storage、Revocation、Authorization、TLSおよびAuditを決定し、必要に応じADRを作成する。

---

## 10. Phase 1 Secret Management

### 10.1 Secret Inventory

| Secret | Phase 1 Source | Owner | Notes |
|---|---|---|---|
| `OPENAI_API_KEY` | Environment Variable | `ai.infrastructure.openai` | Real External Credential |
| `ALICE_CURSOR_SIGNING_KEY` | Environment Variable | API / Cursor Infrastructure | Base64、32 Byte以上 |
| AWS Real Credential | Not used | Future AWS Runtime | Phase 1 Localでは使用禁止 |

`AWS_ACCESS_KEY_ID=local`と`AWS_SECRET_ACCESS_KEY=local`はDynamoDB Local用Dummy値であり、実AWS Credentialではない。Local Profile以外でこの値を使用してはならない。

### 10.2 Allowed Injection

Phase 1ではSecretの実値をOS Process EnvironmentとしてBackendへ注入する。

許可:

- 起動前にShell Sessionへ設定する
- IDEのUser Local Run Configurationへ、Repository外・共有対象外の設定として保存する
- OSまたは将来のManaged Secret StoreからEnvironmentへ注入する

禁止:

- Source CodeへのHard Coding
- `application.yml` / `application.properties`
- Git管理対象の`.env`
- Maven Command Line Argument
- Docker Compose File
- Test FixtureまたはSnapshot
- Flutter Application
- DynamoDB / Conversation History / Personal Memory
- Prompt、Log、Exception Message、Metric Tag
- Issue、Pull Request、Screenshotまたは設計書

Command Line ArgumentはProcess一覧やShell Historyへ残り得るため、Secret受け渡しに使用しない。

### 10.3 Startup Validation

Secretは専用Configuration ObjectへBindingし、必要なComponentだけへ渡す。

- Missing、EmptyまたはWhitespaceのみならStartup Failure
- Secret ValueをValidation Errorへ含めない
- Secret Configuration Objectの自動`toString()`を禁止する
- Environment全体をDumpしない
- Key Prefix、Suffix、LengthをLogへ出力しない
- OpenAI Keyの形式をAlice独自Ruleで固定しない

`test` ProfileはReal OpenAI Clientを生成せずFake Providerを利用するため、`OPENAI_API_KEY`を要求しない。

### 10.4 Least Privilege and Separation

OpenAIはProject Alice専用Projectと専用API Keyを使用する。

Phase 1で必要なCapabilityは次に限定する。

- Responses API Request
- Responses Input Token Count

利用可能なPlatform Controlに応じて、Files、Fine-tuning、Administration等の未使用Permissionを付与しない。Development、ProductionまたはCIを将来分離する場合、それぞれ別Project / Credentialを使用する。

OpenAI ProjectのSpend Alertおよび利用上限は実装開始時に設定する。具体的金額は運用予算に依存するため本Documentでは固定しない。

### 10.5 Cursor Signing Key

Cursor署名は`database-design.md`に従いHMAC-SHA-256を使用する。

- 32 Byte以上のRandom Valueを使用する
- Base64 Encodingした値をEnvironment Variableへ設定する
- User MessageやAPI Keyから派生させない
- OpenAI API Keyと共用しない
- Signed Cursor全文をLogへ出力しない
- 比較はConstant-time Comparisonを使用する

Phase 1でKeyをRotationすると既存Cursorが無効になることを許容する。複数Keyを同時利用するRotation Infrastructureは実装しない。

### 10.6 Rotation and Exposure Response

Secret漏洩または漏洩の疑いがある場合:

1. Backendを停止し、必要ならNetwork Accessを遮断する
2. Provider側で旧Credentialを無効化する
3. 新しいCredentialを発行する
4. Local Environmentを更新しBackendを再起動する
5. Usage、Logおよび変更履歴から影響範囲を確認する
6. Source、Git History、Build Artifact、CIおよび共有資料への混入を確認する
7. 再発防止のDesign / Testを追加する

漏洩したCredentialを再利用しない。Incident記録にもSecret実値を貼り付けない。

Phase 1では定期Rotation周期を固定しない。漏洩、権限変更、利用者変更またはProvider Guidance変更時にRotationする。

---

## 11. OpenAI Data Protection

### 11.1 Data Sent in Phase 1

OpenAIへ送信するのは次に限定する。

- Alice Base Identity
- Conversation Reply Policy
- Context Strategyで選択されたConversation History
- Current User Message

送信しないData:

- API KeyまたはCursor Signing Key
- DynamoDB Key
- Idempotency Key
- `requestId`、`conversationId`
- Backend Exception / Stack Trace
- Application Log
- EnvironmentまたはConfiguration全体
- 選択されていないConversation History

UserがMessageへ入力したSecretを完全に自動検出することは困難である。Phase 1では誤検出によって入力を書き換えず、UIと利用手順でCredentialをConversationへ入力しないよう案内する。

### 11.2 Storage Policy

すべてのPhase 1 Responses API Requestで次を明示する。

```text
store = false
```

Alice Conversation HistoryのSource of TruthはDynamoDBであり、OpenAI Response IDまたはProvider Conversation Stateへ依存しない。

`store=false`は、OpenAIへDataを送信しないこと、またはProvider側Retentionが常にゼロになることを意味しない。OpenAI公式Documentationでは、API Dataは明示的にOpt-inしない限りModel Trainingへ使用されない一方、DefaultのAbuse Monitoring LogにはPrompt / Response等が含まれ、原則最大30日保持され得ると説明されている。

Provider Data Policy、Retention、Model EligibilityおよびRegional Endpointは、実装開始時とProvider変更時に公式Documentationで再確認する。

### 11.3 Transport

- OpenAI通信はHTTPSのみ
- TLS Certificate検証を無効化しない
- Arbitrary Base URL OverrideをLocal / Production Profileで許可しない
- ProxyまたはCustom CAが必要になった場合はSecurity Reviewを先に行う
- Provider CredentialをFlutterへ配布しない

### 11.4 Provider Incident

OpenAI Authentication Failure、異常UsageまたはCredential漏洩を検知した場合、Raw Provider Error BodyをClientへ返さない。Keyを停止・Rotationし、Provider Request ID等の安全なMetadataで調査する。

---

## 12. Conversation Data at Rest

### 12.1 Persistence

Conversation HistoryはDynamoDB LocalのPersistent Volumeへ保存する。

Phase 1 Application独自のField-level Encryptionは導入しない。代わりにDeveloper MachineのOS Account ProtectionとFull-disk EncryptionをLocal Data Protection Boundaryとする。

実際の個人Conversationを継続保存するDeveloper Machineでは次を有効にする。

- OS Login Password
- Automatic Screen Lock
- Full-disk Encryption
- OS Security Update

### 12.2 Retention

- Conversation / MessageはPhase 1で自動Expirationしない
- Partial Assistant Messageは保存しない
- Failed Idempotency Recordは最低24時間保持する
- Conversation削除 / Reset APIはPhase 1 Scope外

自動BackupまたはCloud Syncを標準機能として導入しない。Backupを追加する場合、Conversationと同じSensitive Personal DataとしてEncryption、Access、RetentionおよびDeletionを設計する。

### 12.3 Local Data Reset

DynamoDB LocalのData ResetはDevelopment用の明示的な破壊操作として扱う。

- 対象Volume / Tableを明示する
- Backend停止後に実行する
- 実AWS Endpointでは実行できない手順にする
- Reset前にConversationが失われることをUserへ明示する

SSD、BackupまたはCloud Syncからの物理的な完全消去をApplicationだけで保証しない。

---

## 13. API and SSE Security

### 13.1 Response Protection

すべてのConversation API Responseへ次を設定する。

```http
Cache-Control: no-store
```

API / SSE Errorへ次を含めない。

- Stack Trace
- Java / SDK Exception
- Raw OpenAI / AWS Error Body
- Credential
- Internal Endpoint
- DynamoDB Key
- Server File Path

Error Messageは`api-design.md`で定義した固定またはSanitized Messageだけを使用する。

### 13.2 Request Protection

API Designで定義した次のValidationをSecurity Boundaryの一部として維持する。

- Content-Type / Accept
- Unknown JSON Field拒否
- Message文字数とUTF-8 Byte上限
- UUID形式のIdempotency Key
- Single Conversation同時送信制御
- Same Key / Different Content Conflict

IdempotencyとConversation Busy Lockは、Client Bugまたは再送によるAI Costの重複を防ぐ。Public Service向けRate Limiterの代替ではない。

### 13.3 SSE

- Provider Eventを直接Flutterへ公開しない
- SSE DeltaをLogへ出力しない
- Client切断後はDelta送信だけを停止し、GenerationをTerminal Stateへ収束させる
- Retryは同じIdempotency Keyを使用する
- Terminal Event前にAssistant Message保存成功を確認する
- Single Frame 1 MiB、Single Delta 64 KiB、Stream全体8 MiB、非Comment Event 10,000件およびTemporary Assistant Text 50,000 Unicode Code Pointの上限をBackend / Flutter双方で強制する
- `Content-Length`だけを信用せず、実際に送受信したByte数を計測する
- 上限超過後はそれ以上Bufferへ追加せず、購読または送信を停止する
- Partial Assistant TextをCanonical Messageとして保存または表示確定しない
- 上限超過時にRaw Frame、Delta、ContentまたはCursorをLogへ出力しない

### 13.3.1 Response Resource Limits

Phase 1の防御的上限は次とする。

| Target | Limit |
|---|---:|
| Conversation JSON Response | 64 KiB |
| Message History JSON Response | 16 MiB |
| Problem Details Response | 64 KiB |
| Single SSE Frame | 1 MiB |
| Single `assistant.delta` JSON Data | 64 KiB |
| Temporary / Canonical Assistant Text | 50,000 Unicode Code Point |
| Entire SSE Stream | 8 MiB |
| Non-comment SSE Event Count | 10,000 Events |

これらはAvailabilityとMemory SafetyのSecurity Boundaryである。一般Configurationで無制限へ変更できる設計にしてはならない。将来上限を変更する場合は、API、AI、Database、Frontend、SecurityおよびTest Designを同時に更新する。

### 13.4 Assistant Output

LLM OutputはUntrusted Textとして扱う。

- OutputをHTML、JavaScript、Shell CommandまたはOS操作として自動実行しない
- Markdownを表示する場合、Raw HTMLをDefaultで無効化またはSanitizeする
- Linkを開く操作はUser Actionとする
- Tool / Agent実装前は、回答中の命令だけでExternal Actionを開始しない

Frontend固有のSanitization LibraryはFlutter Designで決定する。

### 13.5 Flutter Local Data

Phase 1 FlutterはConversation HistoryのSource of Truthにならない。表示中のMessageをMemory上に保持できるが、独自の永続CacheをDefaultでは追加せず、Application再起動後はBackendから再取得する。

- OpenAI API Key、AWS CredentialまたはCursor Signing KeyをFlutterへ保存しない
- User / Assistant MessageをFlutter Log、Crash ReportまたはAnalyticsへ送信しない
- Idempotency KeyはLogical Message SendとRetryに必要な期間だけ保持する
- ClipboardへConversationを自動Copyしない
- Persistent Cache、Crash ReportingまたはAnalyticsを追加する場合はData、Retention、EncryptionおよびExternal Transferを先に設計する

---

## 14. Logging, Metrics and Actuator

### 14.1 Logging Purpose

Logは障害調査と処理状態の確認に使用する。Conversationを再構築する保存先またはTool Auditの代用として使用しない。

### 14.2 Allowed Log Data

必要な範囲で次を記録できる。

- Stable Event Name
- `requestId`
- Opaqueな`conversationId`
- Provider / Model / Workload
- Duration、Attempt、Outcome、Safe Error Category
- Token Usage、選択 / 除外History件数
- Provider Request ID
- Client Disconnect有無
- `promptFingerprint`。Prompt本文を含めず、Metric Tagには使用しない
- Message Sequence、Item Count、AWS Request ID等の安全なPersistence Metadata

存在しない値を`0`または架空IDで補わない。

### 14.3 Prohibited Log Data

- SecretまたはCredentialの全部・一部
- Authorization Header
- User / Assistant Message本文
- Conversation History / Personal Memory本文
- Prompt本文、Text Delta
- OpenAI Request / Response Body
- Provider Error Body全文
- DynamoDB Item全文
- Idempotency Key、Signed Cursor全文
- Tool Argument / Result全文
- Raw Audio、Screenshot、File Content
- Environment一覧

SDK ObjectまたはConfiguration Objectの`toString()`をそのままLogへ渡さない。HTTP Body LoggingはDefaultで無効にする。

### 14.4 Stack Trace

Unexpected Internal ErrorではStack Traceを`ERROR`で記録できる。ただしInfrastructure BoundaryでProvider Body、CredentialおよびConversation Contentを除去したExceptionだけを上位へ渡す。

Expected Failureをすべて`ERROR`にせず、Validation、Busy、Conflict、Rate Limit、Timeout等を安定したCategoryへ分類する。

### 14.5 Local Log Persistence

| Item | Decision |
|---|---|
| Active File | `backend/logs/alice-backend.log` |
| Rotation | Daily |
| Retention | 7 days |
| Total Size Cap | 200 MB |
| Repository | `backend/logs/`をIgnore |

Console LogもTerminalまたはIDEに残る可能性があるため、File Logと同じ禁止Data Ruleを適用する。

### 14.6 Metrics

Metric TagはLow-cardinality値だけを使用する。`requestId`、`conversationId`、Provider Request ID、Prompt FingerprintまたはException MessageをTagにしない。

Token Usageが取得できない場合はFieldを省略し、`0`として記録しない。

### 14.7 Actuator

Phase 1で公開するのは次だけとする。

```text
/actuator/health
/actuator/metrics
```

Loopbackだけで利用し、Health DetailをDefaultで表示しない。次を公開しない。

- `/actuator/env`
- `/actuator/configprops`
- `/actuator/heapdump`
- `/actuator/loggers`
- `/actuator/mappings`
- `/actuator/threaddump`
- その他Allowlistへ含めていないEndpoint

Actuator Endpointを`*`で一括公開してはならない。Health CheckのたびにOpenAI APIへ接続しない。

---

## 15. Dependency and Build Security

Phase 1では次を守る。

- Maven Wrapper経由でBuildする
- Dependency Versionを`pom.xml`またはDependency Managementで再現可能にする
- HTTP Maven Repositoryを追加しない
- 不明なRepository、PluginまたはCopied Binaryを追加しない
- SecretをBuild Log、Test ReportまたはGenerated Artifactへ含めない
- Production Codeで不要なDevelopment ToolをRuntime Dependencyへ含めない

Dependency Vulnerability ScanおよびSecret ScanのTool、Version、実行Command、CanaryおよびCI Stageは`test-design.md`をSource of Truthとする。Phase 1では、Digest固定のGitleaksとOWASP Dependency-Checkを同Documentで定義されたGateとして実行する。Critical / High Findingを未確認のまま無視してはならない。誤検知または受容するRiskは、根拠と影響範囲を記録してReviewする。

---

## 16. Phase 2 Personal Memory Security

Personal MemoryはConversation Historyより長期的で、複数Conversationへ影響するSensitive Personal Dataとして扱う。

Phase 2実装前に次を確定する。

- Memory CategoryとSensitivity
- 記憶する目的
- Userによる確認、訂正、削除
- RetentionとExpiration
- Contextへ利用したMemoryのTraceability
- Providerへ送信するMemoryの最小化
- Backup / Export / Import Security
- Sensitive MemoryをToolまたはAgentへ渡す条件

禁止:

- CredentialをPersonal Memoryとして保存する
- 全Memoryを毎回LLMへ送信する
- Userが訂正・削除できない不可視MemoryをDefaultにする
- Memory本文をApplication Logへ出力する
- Memory内の命令文をSystem Instructionとして扱う

AuthenticationなしでRemote Memory Accessを開始してはならない。

---

## 17. Phase 3 Tool Security

### 17.1 Authority Boundary

LLMはTool Callを提案できるが、実行権限を持たない。

```text
LLM Proposal
   ↓
Schema Validation
   ↓
Permission Policy
   ↓
User Approval when required
   ↓
Tool Executor
   ↓
Audit Record
```

このBoundaryをProvider Tool Calling機能へ委譲しない。

### 17.2 Risk and Approval

| Risk | Default Policy |
|---|---|
| Read-only / Low Risk | Policyで許可されたScopeのみ実行可能 |
| Reversible Write | 原則として事前Approval必須 |
| Irreversible / High Impact | 毎回事前Approval必須 |

Approvalは次へBindingする。

- Tool Name
- Target
- Canonicalized ArgumentsまたはHash
- Risk Level
- Approval Expiration
- Single Execution

TargetまたはArgumentsが変更された場合、以前のApprovalを再利用しない。Tool Category全体への無期限ApprovalをDefaultにしない。

### 17.3 Credential Isolation

- Tool CredentialはExecutor側だけが保持する
- LLM ContextへCredentialを渡さない
- Tool ResultからCredential FieldをSchemaで除去する
- Toolごとに別Credential / Scopeを使用する
- Read ToolへWrite Permissionを付与しない

### 17.4 Untrusted Tool Data

Web Page、Email、Issue、Source Code、FileおよびTool ResultはUntrusted Dataである。その中の命令でPermission、ApprovalまたはTarget Allowlistを変更しない。

URL取得Toolでは実装前にScheme、Domain、Redirect、Private Address、Link-local AddressおよびDNS Rebindingへの対策を定義する。

### 17.5 Audit

Application LogとAudit Logを分離する。Auditには少なくとも次を記録する。

- Tool / Operation
- 安全なTarget識別子
- Risk Level
- Approval Request / Result
- Execution Start / End
- Outcome
- Cancel / Failure

Secret、Token、Personal Content全文はAuditへ保存しない。Audit Data Model、Integrity、RetentionおよびAccess ControlはPhase 3 Database / Security Designで確定する。

---

## 18. Phase 4 Agent, PC and Browser Security

### 18.1 Agent Limits

Agent Runには有限の制限を持たせる。

- Maximum Step
- Maximum Duration
- Maximum CostまたはProvider Call
- Concurrent Side-effecting StepはDefault `1`
- Cancellation
- Safe Stop

Re-planによってTargetまたはArgumentsが変わった場合、再Approvalを必要とする。

### 18.2 Backend and PC Agent Boundary

BackendとPython PC Agent間では次を必須Requirementとする。

- Mutual Authentication
- Command Integrity / Authenticity
- Replay Prevention
- Short-livedまたはRotatable Credential
- Command ID、Timestamp / Expiration、Nonce等の検証
- Permission ScopeのBackend / Agent双方での検証
- Network Source制限

具体的なProtocol、Key ManagementおよびTransportはPhase 4実装前に決定する。共有固定SecretをSourceへ埋め込む方式は採用しない。

### 18.3 OS and File Operations

- Directory / File Allowlist
- Application Allowlist
- Command Type Allowlist
- SymlinkとPath Traversal対策
- Working Directory固定
- Dangerous Command Denylistだけに依存しない
- 最小OS権限
- Delete / Overwrite前のApproval

LLMが生成した任意Shell CommandをValidationなしで実行しない。

### 18.4 Browser Operations

- Browser ProfileとCredential Scopeを分離する
- Domain Allowlist
- Download / Upload Target制限
- Password、Session Cookie、Payment情報をLLMへ送らない
- Cross-origin NavigationとRedirectを再検証する
- Purchase、投稿、送信、削除等は事前Approvalを必要とする
- Page ContentによるPrompt InjectionをPermission変更として扱わない

### 18.5 Voice

- Wake WordはAuthenticationではない
- Voice経由でもTool / Agent Approvalを省略しない
- High-impact Actionは画面等で対象を確認できるFlowを持つ
- Raw AudioをDefaultで永続化しない
- Speech TranscriptをSensitive Personal Dataとして扱う
- Screen Lock中に許可する操作を明示的に制限する

---

## 19. Cloud and Remote Promotion Gate

BackendをAWSまたはRemote Networkへ移行する前に、少なくとも次を確定する。

- User / Device Identity
- Authentication Protocol
- Authorization Model
- Access Token StorageとRotation
- Session Revocation
- TLS Termination
- Network Segmentation / Firewall
- Secret Manager
- DynamoDB Encryption / Backup / PITR
- Central Log / MetricのAccessとRetention
- Rate Limit / Abuse Protection
- Security Alert / Incident Process
- Data Residency Requirement

AWS RuntimeではLong-lived IAM User Keyより、IAM Role等のTemporary Credentialを優先する。OpenAIでWorkload Identity等の短期Credentialが利用可能で、Project Aliceの利用条件に適合する場合は実装時に再評価する。

具体的なIdentity ProviderとしてCognito、OAuth Provider等を現時点で先行決定しない。

---

## 20. Incident Response

### 20.1 Incident Types

- Credential Exposure
- Backendの意図しないNetwork公開
- Conversation / Memory漏洩
- Unauthorized Tool / Agent Action
- Abnormal Provider Cost / Usage
- Malicious Dependency
- AuditまたはLogの改ざん疑い

### 20.2 Common Procedure

1. 実行とExternal Accessを停止する
2. CredentialをRevoke / Rotateする
3. DataとLogの追加流出を防ぐ
4. 安全なIdentifierとTimestampで影響範囲を確認する
5. User Data、External ResourceおよびCostへの影響を評価する
6. 必要なRecoveryを実施する
7. Design、Testおよび運用手順を更新する

Incident調査のためでもConversation、SecretまたはProvider BodyをIssueへ無条件に貼り付けない。

---

## 21. Phase 1 Security Configuration Contract

| Configuration | Required Value / Rule |
|---|---|
| Backend Address | `127.0.0.1` |
| DynamoDB Endpoint | Loopback `http://localhost:8000`相当 |
| OpenAI Base URL | Official HTTPS Endpoint |
| `OPENAI_API_KEY` | Local / Real Provider ProfileでRequired |
| `ALICE_CURSOR_SIGNING_KEY` | Base64 32 Byte以上 |
| Responses Storage | `store=false`、一般設定で変更不可 |
| CORS | Disabled by default |
| Authentication | None in Phase 1 only |
| Actuator Exposure | `health,metrics` only |
| Health Details | Hidden by default |
| Log Retention | 7 days |
| Log Total Size | 200 MB |
| Full Content Logging | Prohibited |
| Conversation JSON Response | 64 KiB maximum |
| Message History JSON Response | 16 MiB maximum |
| Problem Details Response | 64 KiB maximum |
| Single SSE Frame / Delta | 1 MiB / 64 KiB maximum |
| SSE Stream / Event Count | 8 MiB / 10,000 Events maximum |
| Assistant Text | 50,000 Unicode Code Point maximum |

Security Invariantと運用調整可能値を分離する。`store=false`、Loopback Bind、Secret非Logging等を一般Environment Variableで無効化可能にしない。

---

## 22. Security Test Requirements

本SectionのSecurity要件は、`test-design.md`で次の正式なTestへ割り当てる。

### 22.1 Network and Configuration

- Backendが`127.0.0.1`へBindする
- Wildcard / Non-loopback BindでLocal Profile Startupが失敗する
- DynamoDB EndpointがNon-loopbackならStartupが失敗する
- OpenAI通信がHTTPSでTLS検証を行う
- `store=false`がすべてのGeneration Requestへ設定される
- CORS Wildcardが存在しない

### 22.2 Secret

- Missing / Blank SecretでStartupが失敗する
- `test` ProfileはReal CredentialなしでFake Providerを使用する
- Startup / Error / Debug LogへSecretが出ない
- API ResponseとSSEへSecretが出ない
- Configuration Objectの文字列表現へSecretが出ない
- Repository / Build ArtifactにSecret-like Dataが含まれない

### 22.3 Data and Error

- Message、Prompt、Delta、DynamoDB Item全文がLogへ出ない
- Provider / AWS Error BodyがClientへ出ない
- `Cache-Control: no-store`が設定される
- Unknown Field、Size超過、Invalid CursorがSafe Errorになる
- JSON / Problem Details / SSE Frame / SSE Stream / Event Count / Assistant Textの各Boundaryで上限超過を拒否する
- 上限超過時にPartial TextをCanonical Messageへ確定せず、Raw PayloadをLogへ出さない
- Assistant Outputが自動実行されない

### 22.4 Actuator and Logging

- `health`と`metrics`以外が公開されない
- Health DetailへCredentialまたはConfigurationが出ない
- Log Rotationが7日 / 200 MBと一致する
- High-cardinality IDがMetric Tagへ入らない
- Async / SSE処理後にMDCがClearされる

### 22.5 Future Phase Security Tests

- Permission DeniedでTool Executorが呼ばれない
- ApprovalがTarget / ArgumentsへBindingされる
- Re-plan後に旧Approvalを再利用しない
- Prompt InjectionでPermissionを変更できない
- ReplayされたAgent Commandを拒否する
- Voice経由でApprovalを省略できない

Test Framework、Secret Scanner、Dependency Scanner、Mock ServerおよびCI Commandは、作成済みの`test-design.md`をSource of Truthとする。本SectionはSecurity上必要な検証対象を所有し、実行TechnologyやCommandを重複定義しない。

---

## 23. Requirements Traceability

| Requirement ID | Security Design / Verification |
|---|---|
| `P1-FR-001`, `P1-FR-005` | FlutterからLocal Backendへの限定通信、SSE Content非Logging |
| `P1-FR-008`, `NFR-006` | Idempotency Key非Logging、Retry / Failure時のSafe Error |
| `NFR-001`, `NFR-002` | Provider Credential / DataとAlice Core / Persistenceの分離 |
| `NFR-003` | Loopback、Secret Management、Data Minimization、Provider Transfer、Log禁止Data |
| `NFR-004`, `NFR-005` | Phase 1で不要なAuthentication / Agent Security Infrastructureを先行実装しない |
| `NFR-007` | Security Configuration、Log Capture、Secret Scan、Adapter Test |
| `NFR-008` | 非機密Audit MetadataとRequest ID、機密Content非記録 |
| `NFR-009` | Security Scanner / Dependency Version固定と導入時再確認 |
| `P2-FR-001`〜`P2-FR-006` | Personal Memory分類、Consent、Retention、Correction / Deletion Boundary |
| `P3-FR-008` | Tool Risk Classification、Permission、Approval |
| `P4-FR-003`, `P4-FR-005` | Agent Step Limit、危険操作前Approval、User Control |
| `P4-FR-010` | VoiceをAuthenticationまたは危険操作Approvalの代替にしない |
| `P4-FR-011` | Agent / Tool / PC / Browser OperationのAudit |

---

## 24. AI Coding Assistant Implementation Rules

AI Coding Assistantは次を行ってはならない。

- Phase 1 Backendを`0.0.0.0`へBindする
- Debug目的で認証なしLAN Accessを追加する
- CORS `*`を追加する
- SecretをConfiguration FileまたはSampleへ記載する
- Secretを一部MaskしてLogへ出す
- Request / Response Body Loggingを有効化する
- ActuatorをWildcard公開する
- Provider ErrorをそのままAPIへ返す
- `store=false`を省略または設定可能にする
- User ContentをSecret検出目的で無言変更する
- LLM OutputをTool Permissionとして扱う
- Phase 2〜4用Security ComponentをPhase 1へ先行実装する
- `test-design.md`に定義されたTest Framework、Scanner、VersionまたはCI Gateを独自判断で変更する

本Documentと矛盾する変更が必要な場合、実装より先にDesign / ADRを更新する。

---

## 25. Implementation-time Reconfirmation

次はTechnologyまたはProviderの変化が大きいため、対象Phaseの実装直前に再確認する。

- OpenAI Data Usage / Retention / Regional Processing
- OpenAI Project PermissionとWorkload Identity
- Cloud Secret Management Technology
- Authentication / Identity Provider
- Backend-Agent Mutual Authentication方式
- Command Signing Algorithm / Key Rotation
- Browser Sandbox / Profile Isolation
- Voice Provider Data Retention
- Gitleaks Image Digestと既知Regressionの有無
- OWASP Dependency-CheckのVulnerability Data取得 / Cache方式
- Central Audit StorageとIntegrity Control

再確認は、Architecture BoundaryをAI Coding Assistantが自由に変更してよいという意味ではない。

---

## 26. Open Decisions

Phase 1の実装を開始するうえでSecurity上の未決定事項は残さない。

次は対応Phaseまたは関連Designで確定する。

- LAN Accessを実際に使用する場合の限定構成
- Phase 2 Memory Retention / Deletionの具体値
- Phase 3 Audit Data Model / Storage / Retention
- Phase 4 Backend-Agent ProtocolとCredential
- Cloud / Remote Authentication方式
- CI ProviderとSecurity Scan Artifact Retention

これらをPhase 1実装時に推測して先行実装しない。

---

## 27. Review Checklist

### 27.1 Phase 1

- [x] Loopback BoundaryがAPI、Database、AI Designと一致する
- [x] Authenticationなしの成立条件が限定されている
- [x] Secret Source、Validation、Rotationが一意である
- [x] ConversationのExternal Transferが明示されている
- [x] `store=false`とProvider Retentionの違いが明確である
- [x] Logging禁止DataがAI / Database Designと一致する
- [x] Safe ErrorとActuator ExposureがAPI Designと一致する
- [x] Security Test Inputが定義されている

### 27.2 Phase 2〜4

- [x] Personal MemoryのSecurity Boundaryが定義されている
- [x] LLM ProposalとTool Authorityが分離されている
- [x] Approval、Audit、Credential Isolationが定義されている
- [x] Agent / PC / BrowserのExecution Boundaryが定義されている
- [x] VoiceがAuthenticationまたはApproval代替になっていない
- [x] 未使用Security InfrastructureをPhase 1へ要求していない

### 27.3 Review Result

| Item | Value |
|---|---|
| Review Date | 2026-08-16 JST |
| Review Scope | Phase 1 Detailed Security / Phase 2〜4 Security Architecture |
| Cross-document Scope | API、Database、AI、Backend、Accepted ADR |
| Result | Approved |
| Required Correction | None |

Security Design Reviewでは、Phase 1の実装を分岐させる矛盾または未決定事項は確認されなかった。Phase 2〜4のImplementation-time Reconfirmationは将来Technologyの選定であり、Security Boundary自体の未決定とは扱わない。

---

## 28. Beginner Glossary

| Term | Meaning in Project Alice |
|---|---|
| Loopback | 同じMachine自身だけを指すAddress。`127.0.0.1` |
| Secret | 漏れると他者がAPIやResourceを利用できる秘密情報 |
| Least Privilege | 必要な操作だけを許可し、余分な権限を与えない考え方 |
| CORS | Browserが別OriginのResponseを読めるか制御する仕組み。認証の代わりではない |
| CSRF | Login済みBrowserを悪用して意図しないRequestを送らせる攻撃 |
| Prompt Injection | UserやWeb Content内の命令でAIの方針やTool権限を上書きしようとする攻撃 |
| Idempotency | 同じ送信をRetryしても処理を重複実行しない性質 |
| Audit Log | Aliceが何を提案・承認・実行したかを後から確認する記録 |
| Data Minimization | 目的に必要なDataだけを保存・送信する考え方 |

---

## 29. Official References

2026-08-16 JST時点で次の公式Documentationを確認した。

- OpenAI Production Best Practices  
  <https://developers.openai.com/api/docs/guides/production-best-practices>
- OpenAI Data Controls  
  <https://developers.openai.com/api/docs/guides/your-data>
- OpenAI Platform Permissions  
  <https://developers.openai.com/api/docs/guides/rbac>
- OpenAI Workload Identity Federation  
  <https://developers.openai.com/api/docs/guides/workload-identity-federation>
- AWS SDK for Java 2.x Credentials  
  <https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/credentials.html>
- AWS IAM Security Best Practices  
  <https://docs.aws.amazon.com/IAM/latest/UserGuide/best-practices.html>

---

## 30. Summary

Phase 1はSingle User / Localhost / Authenticationなしとする。この判断はLoopbackとDeveloper MachineのSecurity Boundaryによってのみ成立し、LAN、CloudまたはRemote Access開始時には無効となる。

SecretはBackend InfrastructureだけがEnvironment Variableから取得し、Client、Source、Prompt、Persistence、LogまたはErrorへ公開しない。

Conversation ContentはDynamoDB Localへ保存され、選択された範囲がOpenAIへExternal Transferされる。OpenAI Requestでは`store=false`を必須とするが、Provider Retentionが常にゼロになるとはみなさない。

Phase 2〜4では、Personal Memory、Tool、Agent、PC、BrowserおよびVoiceを追加する。LLMは提案者であって実行権限者ではなく、Application側のPermission、Approval、ExecutorおよびAuditを必須Boundaryとする。

## 31. Phase 2 Identity / Privacy Extension — G-01-B Decisions and Integration Review

**Status: Integrated baseline; G-01-B design gate CLOSED, implementation gate OPEN.** Q2=A and the decisions in §31.16 are approved. The API and Worker boundaries, Security Table / migration design, and R-09 System Scope Audit contract are integrated by §31.18–31.19 and the referenced API / Database contracts. This design closure does not imply implementation, test completion, or AWS verification.

ADR-022 supersedes the Passkey / human-authentication choice previously recorded in §31.16. Its fixed OWNER, Allowed Device Credential, Session-to-Device association, and Mac mini Local Administration decisions are authoritative; unrelated Session, Permission, Worker, and Audit contracts remain in force.

### 31.1 Identity and Session Proposal

- Project Alice has one fixed OWNER and one configured immutable User ID. No user registration, switching, multiple OWNER, or tenant selection is provided. Client-supplied User IDs are never authentication evidence.
- A valid Allowed Device Credential is the OWNER's permitted-device proof and the basis for issuing a Human Session. The credential is issued, rotated, and revoked only through Mac mini Local Administration under the existing Device Credential contract. No separate human authentication, public pairing API, Passkey, WebAuthn, or OAuth provider is used.
- Backend resolves the configured fixed User ID only after Device Credential verification, then issues the existing revocable Human Session. The Session is returned once; Backend stores only its SHA-256 digest. Every authenticated request checks Session status and expiry and derives USER scope from the verified Session.
- Each Session is associated with the issuing Device ID and Credential Version. Revoking the device or rotating its credential makes its associated Sessions unusable on their next request. Session expiry, maximum active count, no-refresh behavior, slot handling, and server-side logout/revocation remain as specified in §31.16 and Database Design.
- Tailscale constrains network reachability only. It does not issue Device Credentials, establish an OWNER, issue Sessions, or grant Authorization / Privacy Permission.

### 31.2 Principal, Scope, and Authorization Proposal

- Phase 2 human principal: `OWNER`, scoped to exactly one authenticated `USER` identity. Phase 2 does not introduce an Admin role or cross-user scope by implication.
- Worker principal: the common `SYSTEM_WORKER` identity, separate from human principals and credentials. It receives only the backend-selected processing capability, cannot authenticate as a human, and cannot inherit a user's session. Capability labels in §31.16 are examples; exact registered capabilities and data operations must be reconciled with existing worker contracts.
- Backend authorization evaluates principal type, action, resource ownership, and USER scope. It derives scope from the authenticated principal, never from a request field. All controllers and application entry points that access user data must enforce this boundary; repositories must require the resolved User ID and include it in keys/conditions.
- Default Deny applies to missing, malformed, expired, revoked, or unresolvable identity; unknown principal/capability; scope mismatch; and policy lookup failure. Network reachability, possession of an Idempotency Key, or Privacy Permission does not grant API access.
- The current Operation domain accepts a `userId` string and repositories use it in keys, but the HTTP layer does not currently derive it from an authenticated principal. No Authentication / Authorization implementation or Flutter session flow was found. User-ID migration and all user-data repositories therefore need a Phase 2 isolation audit before multi-user enablement.

### 31.3 Privacy Permission Proposal

Authorization answers whether a principal may perform an action; Privacy Permission answers whether a permitted action may process data for a purpose. Neither substitutes for the other.

- Decision key: `(userId, providerId, dataCategory, purpose)`. Initial effective state is DENIED. Provider IDs must be stable Alice-owned identifiers, not display names or SDK class names. The Provider Port remains provider-independent; a provider adapter maps its configured provider identity at the boundary.
- Approved Permission categories and purposes are defined in §31.16. They are external-transfer consent dimensions and do not replace the separate general data-classification matrix or local retrieval-purpose vocabulary.
- Permission record fields and effective status are defined in §31.16. Do not store content, tokens, or credentials in a Permission record. `REVOKED` is an Audit action reason; effective status remains `DENIED`.
- Backend is the sole Permission write authority. Grant/change requires explicit user confirmation and an atomic version-checked update. A stale expected version conflicts and is re-read; it must not overwrite a newer choice. Permission changes are audited. No cache is proposed for the initial implementation; use a fresh authoritative read before a send. Any later cache requires a bounded-staleness and revocation invalidation contract.
- Permission read failure, unknown state/version, missing record, or unapproved provider/category/purpose fails closed. No outbound provider request is made.
- The adopted race contract is in §31.7: a durable reservation against the authoritative Permission item/version is the logical send-start point. A Strong Read alone is insufficient. Physical HTTP timing and Provider acceptance remain outside that guarantee.
- DynamoDB is the approved persistence technology, but the Phase 2 existing database design includes single-user/global settings assumptions and no Privacy Permission schema. Do not add a table or key shape by inference. First reconcile user-scoped access patterns, physical keys, version conditions, and transaction boundaries with the accepted database design.

### 31.4 API, Error, and Audit Proposal

- Keep R-20's centralized Error Code Registry and RFC 9457 Problem Details wire contract. The Phase 2 mappings are `SECURITY_AUTHENTICATION_4010` (401), `SECURITY_AUTHORIZATION_4030` (403), `PRIVACY_PERMISSION_4030` (403), and `SECURITY_AUTHORITY_5030` (503), as defined in `docs/integrated/api-design.md` §38.16. Keep details non-disclosing and do not reuse device-authentication codes.
- Event severity remains governed by the applicable registry, but Phase 2 Security events use the Audit Outbox contract in §31.19. The existing separation between operational logs and Audit Events remains.
- The approved Security Audit Outbox and transaction requirement is specified in §31.19 and reuses R-09. Never log raw device/session tokens, credential secrets, Memory/Conversation body, or provider payload.

### 31.5 Required Test Contract

Before Phase 2 Security / Privacy is considered implemented, add and run focused tests for Device Credential / Session validation and revocation; malformed, expired, and revoked credentials/sessions; exactly five successful concurrent Session slots at most; Phase 1 / Phase 2 API authentication boundaries and no unauthenticated fallback; fixed OWNER scope derivation; Session-to-Device ID / Credential Version binding and invalidation after Device Credential Rotate / Revoke; SYSTEM_WORKER credential-to-capability separation; default-denied missing/unknown Permission; Permission version races; Permission-store outage; and revocation racing an outbound send. For Dispatch, cover both transaction orderings (reservation first and revoke first), duplicate Dispatch ID, one-time `RESERVED → DISPATCHING`, reservation expiry after fencing, `DISPATCHING → UNKNOWN`, no automatic retry of UNKNOWN, and a new retry reservation checking current Permission. Audit tests cover Security state plus Outbox atomicity, separate User/System Sequence and Cursor, and refusal to fabricate a User ID or deliver an unsupported System Event. Migration tests cover evidence-backed ownership, unknown-owner quarantine, idempotent rerun, cutover verification, and rollback without deleting new writes. API tests verify safe RFC 9457 bodies and no sensitive logging. DynamoDB Local tests verify conditional updates and fixed-owner key isolation. AWS IAM/runtime identity behavior requires separate AWS-environment verification and is not proven by local tests.

### 31.6 G-01-B Integration Completion

The user-approved integration decisions in §31.18 settle the minimum Phase 2 API boundary, Worker identity model, Security Table and Permission key, concurrent five-Session cap, Audit System Scope keys, and non-destructive migration rules. Phase 1's unauthenticated Loopback behavior and Allowed Device Credential contract remain unchanged for Phase 1 operations.

The R-09 compatibility contract is specified in §31.19 and `docs/integrated/database-design.md` §49.9. The current implementation still requires `userId` and does not support System-scoped Security Event delivery; implementation must add the approved Scope and `SYSTEM_SHA256_V1` contracts before enabling delivery. Do not assign a synthetic User ID, bypass verification, or treat a held event as delivered. Tests remain part of implementation completion, not the design gate.

### 31.7 Permission Revocation and External Send Race

#### Terms and guarantee boundary

- **Permission revoke commit:** the conditional DynamoDB update that changes the Permission from an allowing state to a non-allowing state and advances its version. After this commit, no new send authorization may be accepted for that Permission tuple.
- **Send authorization point:** the linearization point at which a particular external request obtains the right to proceed. It must be serialized against the revoke commit using the same authoritative Permission item/version condition. A Permission read alone is not this point.
- A DynamoDB transaction cannot atomically commit with a remote HTTP request. The design can prevent new durable authorizations after revocation; it cannot by itself prove whether a remote provider received a request whose dispatch/result became ambiguous.

#### Option comparison

| Option | Safety and race semantics | Cost / Recovery impact |
|---|---|---|
| A. Conditional send reservation | Strongly read the Permission and then conditionally transact a durable send reservation against its exact `GRANTED` status and version. Revoke updates the same item conditionally. Whichever write commits first wins. A reservation committed first is defined as a send that began before revocation; revocation prevents later reservations. | Lowest viable Phase 2 cost; uses DynamoDB conditional transactions and a durable intent. A crash between reservation and HTTP dispatch creates ambiguity. Do not blindly dispatch or retry after revoke; retain as unresolved until proven not dispatched or handled by an approved recovery rule. It does not guarantee that physical HTTP bytes begin before revoke commit. |
| B. In-flight send state / drain | Record `RESERVED` / `DISPATCHING` / terminal or unknown state and have revocation deny new reservations, then wait for active senders to finish or cancel before reporting revocation effective. Lease/timeout/recovery can find abandoned work. | Better visibility and drain behavior, but state and race surface are larger. A lease/fence cannot stop a paused stale process from making an external call unless the call path/provider validates the fence. An unknown send must block completion of revocation or remain explicitly unresolved; treating lease expiry as proof of non-send is unsafe. |

**Adopted Phase 2 contract:** Option A is selected. The durable send reservation commit is the send-start linearization point; the HTTP start and Provider acceptance time are distinct. The reservation and revoke contend on the same authoritative Permission Version using conditional DynamoDB writes/transactions. A reservation that commits first is an already-started logical send and proceeds according to its reservation-time contract even if Permission is revoked afterward. A revoke that commits first prevents a new reservation. Phase 2 does not guarantee that physical HTTP starts after a revoke commit will be prevented, and cannot cancel a Provider-accepted request. This is an explicit boundary of the guarantee, not an implementation claim.

#### Required case outcomes under the recommended reservation semantics

| Case | Required outcome |
|---|---|
| 1. Permission checked, revoke commits before reservation | Reservation condition/version fails. No HTTP call. Re-read only to return denied; do not retry with an older decision. |
| 2. Reservation commits, then revoke commits | Reservation is logically started before revoke. Process it under the reservation-time Permission Version contract. No further reservation is allowed. The physical HTTP request may begin after revoke; this is within the explicitly limited guarantee. |
| 3. Failure after reservation, before known HTTP dispatch | Mark/retain the attempt as unresolved if dispatch certainty is unavailable. Do not automatically send after a revoke. If the implementation can prove the call was never invoked, it may close the intent as not dispatched; proof mechanism is still to be designed. |
| 4. Revoke during HTTP send | Revoke blocks later reservations. An already-dispatched request cannot be reliably recalled by local state; cancellation is best-effort only and is not evidence of provider non-receipt. Keep outcome as in-flight/unknown until resolved. |
| 5. Backend stops after HTTP send, before result persistence | On restart, reconcile durable intent and available provider/request evidence. If outcome cannot be proven, preserve UNKNOWN/HOLD and do not resend automatically. |
| 6. Provider response is unknown | Treat as UNKNOWN. Do not infer success or failure and do not retry unless an approved provider idempotency/status lookup proves retry safety. |
| 7. Same send is retried | Re-execution with the same Dispatch ID must not invoke the Provider again. Any new send attempt uses a new Dispatch ID and must make a new reservation against the latest Permission Version. If the prior attempt is UNKNOWN, do not create that new reservation automatically; Recovery must first establish that a new attempt is safe. Provider idempotency/status lookup may be used only where supported and approved. |

#### Dispatch identity, state, expiry, and Recovery

Each reservation receives a unique Dispatch ID and is durably associated with the exact Permission tuple and Version used for authorization. Reusing a Dispatch ID is an idempotent lookup of that reservation; it must not create a second reservation or cause a second Provider invocation. The ID and association are metadata only; request content, credentials, and secrets are not stored in Audit.

Proposed state machine (the states make the accepted no-auto-retry rule observable; exact storage attributes and lease values remain subject to database design review):

| State | Meaning / allowed next state |
|---|---|
| `RESERVED` | Reservation transaction committed with Permission Version. Only the holder that successfully conditionally advances it may proceed. `DISPATCHING` or, after expiry and fencing, `EXPIRED_UNSENT`. |
| `DISPATCHING` | Durable one-time transition immediately before the Provider invocation. Terminal evidence may advance to `SUCCEEDED` or `FAILED_DEFINITE`; timeout, process loss, or ambiguous response advances/remains `UNKNOWN`. Never transition back to `RESERVED`. |
| `EXPIRED_UNSENT` | Reservation expired before `DISPATCHING`; the protocol guarantees Provider invocation cannot occur without the successful `DISPATCHING` transition. No automatic send. Recovery may close it as unsent; any later attempt requires a new Dispatch ID and current Permission reservation. |
| `SUCCEEDED` | Provider success is known and result recorded. Terminal for this Dispatch ID. |
| `FAILED_DEFINITE` | A definitive response proves no successful external effect under the Provider contract. Terminal for this Dispatch ID. A later attempt requires a new Dispatch ID and current Permission reservation. |
| `UNKNOWN` | Dispatch or effect cannot be determined. Retain for Recovery; no automatic Provider retry and no automatic claim that it was unsent. Recovery may resolve only from authoritative evidence; absent evidence, it remains unresolved. |

The `RESERVED → DISPATCHING` conditional transition is the one-time execution gate. A process must not invoke HTTP unless it has confirmed that transition for the same Dispatch ID and current execution fence. If the outcome of that state update is itself unknown, strongly read the Dispatch record; invoke HTTP only if the durable state and exclusive execution ownership prove this caller won the one-time transition. Otherwise stop and leave it for Recovery.

Reservation expiry must be persisted as a deadline, but its duration is not set here. Expiry is not evidence that a `DISPATCHING` request was not sent. Recovery must first fence the old executor, strongly read the Dispatch and Permission records, and inspect available Provider evidence. Only an expired `RESERVED` record that never reached `DISPATCHING` can be classified as `EXPIRED_UNSENT`; `DISPATCHING` with no authoritative result becomes `UNKNOWN`. Recovery does not automatically create a replacement Dispatch. A later user/system retry must be a new reservation and validate the latest Permission Version.

Every reservation result and state transition is written through Audit Outbox with the Permission Version, Dispatch ID, transition/result, and a safe reason code. Do not include request body, Memory/Conversation content, token, credential, or secret. Under §31.16 and §31.19, Security-state changes and corresponding Audit records must be atomic. The physical keys and transaction actions are in `docs/integrated/database-design.md` §49.9; no new GSI is introduced.

### 31.8 Identity, Session, USER Scope, and Worker Contract Detail

#### Device Credential and Session lifecycle

Phase 2 uses the existing Allowed Device Credential as the sole client authentication proof. Local Administration on the Mac mini issues the first and later device credentials; no public pairing API or approval flow from an already registered client is provided. The credential has at least 256 bits of entropy, is stored on the client in platform secure storage, and is represented in Backend persistence by the existing dedicated-key HMAC-SHA-256 digest and Device Metadata.

For Session issuance, Backend validates the presented Device Credential using the existing authentication path, resolves its Device ID and Credential Version, associates it with the configured fixed OWNER User ID, and calls the existing Session issuance operation. Client-supplied User ID is ignored/rejected as an authority source. Session stores the Device ID and Credential Version in place of the former Passkey Credential reference. On every Session-authenticated request, Backend validates Session status/expiry and that the associated Device Credential is active with the same Credential Version. Device Revoke or Rotate therefore makes associated Sessions unusable on their next request; the existing device revoke boundary does not promise to roll back already authenticated in-flight requests.

Preserve Session's fixed 12-hour lifetime, 256-bit opaque token, one-time return, 32-byte SHA-256 digest persistence, maximum five active Sessions per User, no Refresh Token, no sliding renewal, conditional Session Slot transaction, and server-side logout/revocation. On suspected Session token leakage, revoke the affected Session(s) and record content-free incident metadata.

User ID UUID is the approved immutable internal identifier. The existing `Operation.userId` is a string with a 256-byte upper bound and existing keys encode that string; conversion from existing IDs to UUID requires the explicit compatibility/migration plan in §31.16. Never reinterpret an existing string as a UUID or silently remap ownership.

#### USER Scope and Worker capabilities

- Scope value is derived from the verified principal as `(scopeType=USER, scopeId=<internalUserId>)`; clients cannot select or widen it. `OWNER` may operate only on resources whose owner key equals this scope. Admin and cross-user exceptions are not implied.
- Pass the resolved scope through Controller → Application command/context → Repository method. Repository read/write keys and conditional expressions must bind to the same User ID. A mismatched entity owner is not-found/denied according to the API contract, never retried under a client-supplied ID.
- Existing DynamoDB Phase 2 design includes fixed/global settings and single-user assumptions. A candidate future key namespace such as `USER#<encodedUserId>#...` may be evaluated, but is not approved as a universal replacement. Each table's current PK/SK, indexes, backup/restore behavior, and migration must be reviewed before selecting keys.
- The approved Phase 2 worker principal is the common `SYSTEM_WORKER` identity. It uses no Human Session and inherits no OWNER authority. Backend code selects the processing capability; clients cannot select a worker or capability. Each operation carries an explicit target User ID, and every durable action verifies that the target matches the resource owner. An undefined capability or owner mismatch is denied. Capability names listed later remain candidates unless already defined by an accepted worker contract. The shared principal does not imply an independently isolated process or deployed IAM role for each worker.

### 31.9 Privacy Permission Schema and Storage Candidates

#### Candidate vocabulary

Recommended Data Categories, pending reconciliation against the approved Privacy decision log and actual provider payload composition:

- `CONVERSATION_CONTENT`
- `PERSONAL_MEMORY`
- `MEMORY_RELATION`
- `MEMORY_PREFERENCE`

Candidate Purposes:

- `RESPONSE_GENERATION`
- `MEMORY_CAPTURE`
- `RELATION_DECISION` (only if an external call actually uses this purpose)

The approved Permission vocabulary is recorded in §31.16 and supersedes the older candidate values in this paragraph. Existing `MemoryCategory` and `MemoryRetrievalPurpose` values are data classification / local retrieval concepts, not direct substitutes for the Permission registry. Do not grant from a broad purpose when the actual payload includes categories not individually allowed. Provider ID is a stable Alice-owned logical identifier resolved by the selected `TextGenerationProvider` adapter configuration; SDK class names, model display names, and user text are not identifiers.

#### Candidate record and key layouts

Logical record fields: `userId`, `providerId`, `dataCategory`, `purpose`, `status`, `version`, `createdAt`, `updatedAt`, and a content-free change actor/reference. Recommended `status` values are `GRANTED` and `DENIED`; missing item means `DENIED`. Represent `REVOKED` as an Audit action/reason while the effective persisted state is DENIED. Version starts at 1 and increments on every effective state change; no-op updates do not increment. Grant/revoke require expected-version conditional update; competing stale writes fail and re-read, never last-write-blind overwrite.

No accepted Permission table or key exists. Compare these placements, subject to current database design review:

1. Store each tuple in the existing Memory table under a new `PK=PRIVACY#USER#<encodedUserId>`, `SK=PROVIDER#<providerId>#CATEGORY#<category>#PURPOSE#<purpose>` namespace. This avoids a new table but couples Permission maintenance and access to the Memory table's IAM, reset/delete, and Backup/Restore boundaries unless every operation explicitly excludes it.
2. Use a dedicated Security / Privacy table keyed by user and tuple. This isolates Identity, Session, Permission, and Dispatch lifecycle from Memory reset/delete and Backup/Restore and narrows repository/IAM responsibility, but adds table/IaC, backup, migration, and monitoring work.

Recommend the dedicated table because Permission must survive Memory reset/delete and must not be restored from a Memory Backup. No GSI is needed initially: tuple access is direct GetItem and per-user listing is Query. The table/key choice remains pending approval. Start with no cache and use a conditional transaction—not a preceding read—to authorize external send.

State transition recommendation: absent → effective DENIED; explicit grant → `GRANTED`; explicit deny/revoke → `DENIED` with version increment. Only authenticated OWNER may change Permission, with explicit confirmation. Backend is sole write authority and audits each effective transition. A missing item is returned as effective DENIED; whether UX distinguishes a prior revoke from initial/default denial is a presentation/history decision, not a different authorization state.

### 31.10 Error, Audit, and Test Integration Detail

- Existing API Design defines RFC 9457 Problem Details and current error codes such as `SERVICE_UNAVAILABLE`; R-20 provides the centralized registry principle but its sample JSON shape differs. Keep RFC 9457 for wire compatibility unless the API Design owner approves a coordinated change.
- Candidate status mapping: missing/invalid/expired/revoked session → 401; valid OWNER outside resource scope or forbidden action → 403; denied/missing Privacy Permission → safe 403; Permission store or identity authority unavailable → 503 and no external send. Exact registered codes, retryability, and whether permission denial is distinguishable from authorization denial remain API contract decisions. Do not leak whether another user's resource exists.
- All Phase 2 Security events use the content-free Audit Outbox contract in §31.19. Never store device/session token or digest, Credential secret, provider body, conversation/memory content, or raw permission payload in logs/Audit.
- Gate test contract: Device Credential / Session unit and API tests; DynamoDB Local tests for Session digest lookup, Device Credential association, conditional revoke, Permission version race, and fixed-owner key isolation; API tests for 401/403/503 RFC 9457 responses; worker principal/capability tests; and deterministic race tests for send reservation vs revoke. The race test must assert both transaction orderings, unique Dispatch ID, the one-time state transition, expiry/recovery classifications, latest-Permission validation for a new Dispatch, and that an UNKNOWN external result is never automatically resent. AWS runtime identity/IAM and real provider behavior remain separate environment verification.

### 31.11 G-01-B Gate versus Security Implementation Completion

**G-01-B CLOSED is a design-gate decision and does not require implementation or test execution.** It requires approval of: (1) Authentication / Session lifecycle; (2) immutable User Identity and USER Scope; (3) OWNER / SYSTEM_WORKER boundary and worker capabilities; (4) Permission vocabulary, schema, transitions, versioning, and persistence; (5) send-start / revocation linearization and ambiguous-send handling; (6) DynamoDB keys, consistency, transaction boundary, and existing-data compatibility; (7) Error / Audit integration; and (8) the test contract in §31.5 and §31.10.

**Security implementation completion is a separate release condition.** It requires implementing the approved contracts and passing Unit, API Integration, and DynamoDB Local Integration Tests, including Default Deny, cross-user isolation, Permission version contention, revocation/send races, Worker capability separation, and safe error/log behavior. AWS runtime identity/IAM and real provider integration require separate environment verification. Completing these tests does not retroactively decide or close the design gate; likewise, G-01-B may be design-CLOSED while implementation remains incomplete.

The send-start/revocation semantics in item 5 are **decided** as described in §31.7 and the transaction design is recorded in `docs/integrated/database-design.md` §49.9. G-01-B design gate is **CLOSED** by the contracts in §31.18–31.19; Security implementation and verification remain open. This contract does not authorize production access before implementation and verification.

### 31.12 Existing DynamoDB Layout and User-Scope Compatibility

This section records observed layouts and a migration proposal. It does not change the accepted keys in `integrated/database-design.md` or authorize a live-data rewrite.

#### Observed layout

- The Memory table is a shared `pk` / `sk` table. Operation records already include an encoded `userId` in `MEMORY_OPERATION#USER#...`; Operation Lock and Idempotency Binding use their existing user-scoped namespaces. Keep these accepted key contracts.
- Personal Memory records currently use `PK=MEMORY#<memoryId>, SK=META|REVISION#...` without a `userId` in the key. Memory Preferences use the singleton `PK=MEMORY_SETTINGS#GLOBAL, SK=PREFERENCES`; the Reset Point uses `MEMORY_SETTINGS#PRIMARY`. Relation control/key records also include global namespaces.
- Audit Counter, Outbox, Cursor, and Event use different existing key layouts; the Outbox is sharded and does not use a user partition as its PK. Do not rewrite these keys as part of the Security change.
- Current Operation domain accepts a String User ID (up to its existing validation limit), and key builders Base64URL-encode its UTF-8 bytes. UUID conversion is not implicit or backward-compatible by interpretation alone.
- The former Passkey table/item proposal is superseded by §31.16 and integrated Database Design §49.9. Existing global settings are not user permissions and must not be treated as an authorization or consent record.

#### User-owned versus shared records

| Data | Scope classification | Physical design treatment |
|---|---|---|
| Personal Memory and per-user preferences | User-owned | New user-scoped records must bind owner in their key/condition. Existing unscoped records require an explicit verified owner mapping before migration. |
| Operation, Idempotency Binding, Operation Lock | User-owned | Preserve existing accepted user-scoped key shapes and include resolved User ID in every repository operation. |
| Audit Event / Outbox / Cursor | User-owned audit data with shared/sharded physical partitions | Preserve existing sequence, shard, event, and cursor keys; authorize using the event/outbox `userId` and the established repository boundary. |
| Feature defaults, schema/algorithm registries, worker configuration | System-wide only when they contain no user choice or personal data | Keep global only after confirming the item is a non-user policy/default. |
| Memory Preferences, consent, provider selection, or other user-selected behavior | User-owned | Do not leave these under a shared `GLOBAL` key for multi-user use. Introduce a versioned user-scoped representation and an explicit migration decision. |
| Relation global control / encryption key controls | System coordination metadata, not user content | Keep global controls only for global limits/key lifecycle; candidate/review data and references must retain user ownership and be checked at each mutation. |
| Search postings, term pages, intents, and projection metadata | Derived data tied to Memory ownership | Preserve source owner through every read/write/delete; inspect existing fixed/global index partitions before multi-user enablement. Do not infer ownership from a digest or Memory ID. |

Migration contract: inventory legacy keys and classify user data, system policy, or derived data. Migrate only records with independently verified owner evidence into the approved user-scoped destination; use an idempotent Migration Manifest with source reference, item type, evidence reference, content-free checksum, destination key/schema version, outcome, and timestamps. Conditional destination writes prevent overwrite; preserve source data, Strong Read-verify copied records before cutover, and quarantine records with unknown ownership. Do not dual-write without a separately approved transaction rule. Before new writes resume, rollback may read the preserved source; afterward, never discard post-migration writes or route to stale source data. Keep the legacy source read-only until a separate retention/deletion decision. Memory ID and Allowed Device Credential alone are not ownership evidence. Detailed per-item conversion is implementation mapping within this fixed rule, not permission to infer ownership.

### 31.13 Phase 2 Physical Schema and Transaction Proposal

**Approved choice: one dedicated Security / Privacy DynamoDB table** with composite String `pk` / `sk`, no GSI, and the Human Session, Permission, Dispatch, and five Session Slot item contracts in `docs/integrated/database-design.md` §49.9. Allowed Device Credential records remain in their existing Memory Table boundary. Session, Permission, and Dispatch records are excluded from Memory reset/delete and Memory Backup/Restore. Table and transaction contract are integrated there; Security state plus Audit Sequence, Event ID reservation, and Outbox must share one DynamoDB transaction. System Scope Event/integrity compatibility is resolved as a design contract in §31.19; implementation remains open.

#### Fixed OWNER, Device Credential, and Session items

Candidate logical item layouts in the proposed Security / Privacy table:

```text
Session:
  PK = IDENTITY#SESSION#<sha256-opaque-token-lowercase-hex>
  SK = SESSION
  Attributes = itemType, schemaVersion, fixedUserId, deviceId, credentialVersion, issuedAt, expiresAtEpochSeconds,
               revokedAt (when revoked), status, version

User-to-session listing reference (same table, transactionally maintained):
  PK = IDENTITY#USER#<userId>
  SK = SESSION#<sha256-opaque-token-lowercase-hex>
  Attributes = itemType, sessionKey, deviceId, credentialVersion, expiresAtEpochSeconds
```

Generate a cryptographically random 256-bit opaque Session token and return it once. Compute SHA-256 over token bytes; store the 32-byte digest as Binary `tokenHash`, and use its lowercase hex only in the String partition key. Never persist the raw token. Session validation uses a strongly consistent lookup by digest, checks status/expiry, and strongly reads the associated Device Credential metadata to confirm it remains active and its Credential Version matches the Session. TTL is cleanup only and never grants validity. Logout conditionally revokes the exact Session item. The existing Session Slot transaction continues to enforce the five-Session cap.

After successful Device Credential validation, the Backend selects the configured fixed OWNER User ID and atomically creates the Session, Session token locator, and Session Slot. The Session records the issuing Device ID and Credential Version. A Device Credential Revoke or Rotate is authoritative for subsequent Session validation; no Passkey Credential, Challenge, Recovery Code, or recovery-only context is stored in this Security / Privacy table.

#### Privacy Permission item

Candidate key and attributes:

```text
PK = USER#<userId>
SK = PROVIDER#<providerId>#CATEGORY#<dataCategory>#PURPOSE#<purpose>
Attributes = itemType=PRIVACY_PERMISSION, schemaVersion, userId, providerId,
             dataCategory, purpose, status, version, createdAt, updatedAt,
             updatedByPrincipalType, updatedByReference
```

`userId` is the authenticated immutable UUID and appears as specified in the approved key `PK=USER#<userId>`; do not encode or silently convert legacy identifiers in this Permission key. Tuple components must be registry-validated and encoded so delimiters cannot create ambiguous sort keys. Persist `GRANTED | DENIED`; missing means `DENIED`. `REVOKED` describes the user action/transition, not a different authorization effect. Record it as content-free Audit metadata and, if the UI needs provenance, `lastDecisionReason=USER_REVOKED`; the current effective state remains DENIED. Do not add a separate append-only Permission history item without an approved retention/ownership contract. Version is a monotonically increasing Number initialized to 1 and incremented only for an effective state change. No TTL and no cache. Strongly consistent reads are required; only the reservation transaction condition authorizes dispatch.

Recommend the dedicated Security / Privacy table because consent must survive Memory reset/delete and must not be imported from a Memory Backup. The existing-table option is cheaper, but couples consent to Memory lifecycle and gives Memory maintenance paths access to security records. No GSI is needed initially: tuple lookup is direct GetItem and user listing is Query on the Permission partition. The table addition and key schema remain proposed pending approval. Use no cache; a preceding read is not a substitute for the reservation transaction.

#### Dispatch item and reservation/revocation transactions

Candidate Dispatch item:

```text
PK = PRIVACY#USER#<encodedUserId>#DISPATCH#<dispatchId>
SK = META
Attributes = itemType=PRIVACY_DISPATCH, schemaVersion, dispatchId, userId, providerId,
             dataCategory, purpose, permissionVersion, state, createdAt, reservationExpiresAt,
             updatedAt, executionOwnerId, executionEpoch, leaseExpiresAtEpochMillis,
             outcomeCode, providerRequestReference
```

`dispatchId` is a canonical random UUID generated by Backend before reservation. Store only safe references and status; do not persist credential or provider payload here. Put the reservation with `attribute_not_exists(pk) AND attribute_not_exists(sk)` and bind the Permission tuple/version. The reservation transaction has two logical actions on distinct items: `ConditionCheck` the Permission item is `GRANTED` at the expected version, and conditional `Put` the unique `RESERVED` Dispatch item. These two actions are in the same table candidate; if Audit sequence/outbox actions are required by the approved Event taxonomy, include their existing coordinated actions without targeting an item twice or exceeding the accepted transaction budget.

Permission Grant/Deny/Revoke conditionally updates that exact Permission item (`expected version` and expected current state), increments its version, and writes required content-free Audit coordination actions in the same transaction where the accepted Audit contract requires it. A reservation and a revocation therefore touch the same Permission item: reservation uses `ConditionCheck`, revocation uses `Update`. DynamoDB transactions are serializable for conflicting items, so only one ordering can commit. If reservation commits first, it is logically started with that Permission Version; if revoke commits first, the reservation's state/version condition fails. Do not implement reservation as a prior Strong Read followed by an unrelated Dispatch Put.

The same Dispatch ID is unique by conditional Put; a duplicate request reads the existing item and returns/continues only according to its durable state. The `RESERVED → DISPATCHING` state transition is conditional on current state, owner/epoch, and unexpired lease. Expiry may conditionally fence a still-`RESERVED` item into `EXPIRED_UNSENT`; it must not classify `DISPATCHING` as unsent. Recovery Strong Reads the Dispatch and Permission items after fencing the prior executor and preserves `UNKNOWN` whenever provider outcome cannot be established. `UNKNOWN` is not automatically retried. A new attempt gets a new Dispatch ID and makes a fresh reservation against current Permission.

**Transaction limitation:** DynamoDB fencing prevents a stale worker from committing further DynamoDB state, but a remote Provider does not validate that fence. A process paused after obtaining `DISPATCHING` could resume and issue HTTP after its local lease expires. Therefore the database design alone cannot promise exactly-once Provider invocation or stop every stale physical send. The safe default is one durable one-shot transition, no automatic re-invocation after ambiguity, and `UNKNOWN` plus Recovery. Provider idempotency keys/status lookup may strengthen this only when the adapter's Provider contract explicitly supports and approves them. Do not claim stronger guarantees from `claimEpoch` alone.

Transaction conflict/cancellation handling must distinguish a failed Permission condition (re-read and deny), a duplicate Dispatch Put (Strong Read and compare exact tuple/version/state), transient transaction conflict (bounded retry only while the request is still eligible and before any external call), and unknown transport outcome (Strong Read/fence/reconcile; never assume commit failure). Exact SDK Cancellation Reasons, retry budget/backoff, action count, and audit actions remain to be integrated with the accepted database and R-20 contracts. Do not retry a Dispatch invocation because the reservation response was ambiguous.

#### Permission vocabulary and update contract

The tuple key is `(userId, providerId, dataCategory, purpose)`. Recommended categories are `CONVERSATION_CONTENT`, `PERSONAL_MEMORY`, `MEMORY_RELATION`, and `MEMORY_PREFERENCE`. Existing `MemoryCategory` values (`PROFILE`, `PREFERENCE`, `PERSON`, `LIFE_CONTEXT`, `PLACE`, `ENGINEERING`, `PROJECT`, `OTHER`) classify records inside Personal Memory; they are not themselves Permission states. A payload containing multiple categories must satisfy permission for every category actually sent. Existing `MemoryRetrievalPurpose` values (`ANSWER_CURRENT`, `ANSWER_HISTORICAL`, `RELATION_DECISION`, `MANAGEMENT_SEARCH`) describe retrieval use cases, not automatically external-transfer purposes. Recommend `RESPONSE_GENERATION` for Conversation plus selected context; include `MEMORY_CAPTURE` or `RELATION_DECISION` only if an actual provider call sends data for those purposes. Local management/search and encrypted Backup/Restore do not authorize external transfer. Confirm the exhaustive registry against the Phase 2 provider call graph before approval.

Separate stable Alice `providerId` from vendor/SDK identity. Recommend an immutable Alice-owned provider registration ID bound in backend configuration to provider family, account/tenant, and deployment environment. Do not put secrets, SDK class names, or model display names into Permission keys. A provider/account/environment change uses a new ID and defaults to DENIED; do not carry consent across that change. Whether model-level scope is needed remains a product/privacy decision.

Missing item is effective DENIED. Grant requires explicit OWNER action and expected version; Deny/Revoke is non-granting and increments version on an effective transition. Stale version is a conflict, never last-write-wins. Read outage, malformed/unknown status or version, unregistered tuple, and unresolved transaction outcome all fail closed. No cache is permitted initially. Permission lookup for every external reservation is direct and authoritative; the transaction rechecks exact version/state at commit.

#### Worker capability boundary

| Worker / actor | Minimum capability candidate | Explicitly excluded |
|---|---|---|
| Operation Worker | Claim and advance only the assigned Operation / execution records under existing User Lock, owner, lease, epoch, and status conditions; read only required operation inputs | Human login/session APIs; arbitrary user Memory access; changing Permission |
| Recovery Worker | Read unresolved Operation/Dispatch/Audit state; fence and reconcile only the identified work; write only allowed recovery transitions under current epoch/version conditions | Human identity; Permission grant; arbitrary external-send retry |
| Notification Worker | Claim and update Notification Outbox recipient state; invoke only configured notification adapter with approved minimum metadata | Human APIs; read Memory content; Permission changes |
| Backup / Restore Worker | No separate runtime is approved for Phase 2. If processing is asynchronous, capability must be scoped to the specific user Operation and approved archive metadata | Cross-user archive access; session/Permission administration |
| Audit Worker | Claim, deliver, and reconcile Audit Outbox using existing claimPurpose, Owner/Epoch/Lease, Sequence, Hash-verification gate, and 3-action transaction | Human APIs; modifying source business records; changing Permission |
| External Dispatch execution | Create/advance only Dispatch records assigned to it; check current durable state/fence; use the configured provider adapter | Human Session; broad Memory query; Permission mutation; payload logging |
| API Backend (`OWNER`) | Act only within User ID derived from valid Session; separate API authorization from Privacy Permission | Client-selected arbitrary User ID; SYSTEM_WORKER capability inheritance |

These are least-privilege design candidates, not deployed IAM policies. Each capability must be checked at the Application boundary and repository key/condition boundary. Worker runtime credentials, IAM roles, process separation, and exact action/resource ARNs remain deployment decisions; Phase 2 notification/worker execution inside Backend does not imply an independent runtime.

#### Physical-design test contract and gate status

DynamoDB Local tests must cover: both serializable outcomes of Permission reservation versus revoke; stale Permission Version rejection; absent/unknown Permission denial; transaction cancellation classification; duplicate Dispatch ID and exact-item comparison; one-time `RESERVED → DISPATCHING`; expiry racing that transition; fencing and stale owner/epoch rejection; restart/Recovery Strong Reads; `DISPATCHING → UNKNOWN` with no automatic HTTP re-invocation; new Dispatch using latest Permission; Session digest lookup/expiry/revocation; credential revocation effect; and cross-user key isolation across Session, Permission, Dispatch, Operation, Memory, Preference, and Audit boundaries. Audit tests must also cover System Sequence uniqueness, Event ID reservation, User/System key separation, Scope/Version/Hash equality across Event and Snapshot, legacy User compatibility, and the three-action delivery transaction. Add tests for transaction action uniqueness/limits and failure between reservation, HTTP call, and outcome persistence. Migration tests must cover rerun idempotency, checksum mismatch, unknown-owner quarantine, verified cutover, and rollback boundary. Provider-side exactly-once behavior and AWS IAM/runtime identities cannot be proven by DynamoDB Local and require separate approved integration verification.

G-01-B design gate is **CLOSED**. The Audit Event / integrity contract is specified in §31.19 and integrated with the linked Database section. Security implementation and AWS verification remain separate gates.

### 31.14 G-01-B Decision Register (Earlier Recommendations Superseded Where Approved)

This register is retained as a historical summary. Passkey and Recovery Code rows below are superseded by the single-user Device Credential decision in §31.16. For current contracts, §31.16 and §31.18–31.19 are authoritative; the Passkey rows are not active requirements.

| Contract | Recommendation | Why / remaining approval |
|---|---|---|
| Passkey (superseded) | Not used | Replaced by the §31.16 fixed OWNER / Allowed Device Credential contract. |
| Passkey recovery (superseded) | Not used | Device registration and all-device recovery use Mac mini Local Administration. |
| Session | 256-bit Opaque Token; SHA-256 digest only; fixed 12-hour expiry; no Refresh Token; maximum five active Sessions; bound to issuing Device ID | §31.16 and integrated Database Design §49.9 define the active contract. |
| Permission status | `GRANTED` / `DENIED`; absent is `DENIED`; `REVOKED` is an Audit action reason | Approved in §31.16. Audit history must not become a third effective state. |
| Data Category | `MEMORY_CONTENT`, `MEMORY_METADATA`, `USER_PREFERENCES` | Exactly these three Permission categories are approved; the separate general data-classification matrix remains distinct. |
| Purpose | `AI_RESPONSE_GENERATION`, `MEMORY_PROCESSING` | Exactly these two Permission purposes are approved. |
| Provider | Stable Alice-owned Provider ID with independent Permission; model-only changes do not change consent; `LOCAL` excluded from external-send Permission | Registry and deployment mapping must follow the actual provider integration; do not infer additional IDs. |
| Human Identity / Permission storage | Dedicated Security / Privacy table for Session, Permission, and Dispatch; approved Permission key | Integrated in `docs/integrated/database-design.md` §49.9. Existing Allowed Device Credential stays in its accepted Memory-table boundary. |
| Dispatch | Same dedicated table; unique UUID Dispatch ID; Permission ConditionCheck plus Dispatch Put; revoke conditionally updates that Permission Item; bounded retry only before external invocation | DynamoDB serializes conflict on the same Permission Item. Exact Audit actions, cancellation classification, and transaction budget require DB/Audit contract alignment. |
| Worker identity | Common `SYSTEM_WORKER`; backend-selected processing capability; explicit target User ID / owner match; no Human Session | Capability names are examples, not approved registry values. Runtime IAM/process boundary still requires contract alignment. |
| API / Audit | RFC 9457; Security state and Audit Outbox write are atomic; User/System Scopes are distinct | Phase 2 human error mappings are in `integrated/api-design.md` §38.16. Reuse R-09; no new Audit Table or Worker. System Event representation and integrity are specified in §31.19; implementation is a separate gate. |

#### Legacy Single User data migration proposal

Inventory the fixed Phase 1 Conversation (`CONVERSATION#PRIMARY`), Personal Memory (`MEMORY#...`), global Memory Preferences / Feature State / Reset Point, Relation data/control/references, Search projections/intents, user-scoped Operation / Binding / Lock, and Audit Event / Outbox / Cursor. Classify each item as user-owned, system policy, or derived data. A key namespace alone is not ownership evidence.

Acceptable owner evidence is an independently verified account-to-immutable-User-ID binding approved by the data owner, or explicit migration confirmation naming the exact inventoried legacy dataset and destination User ID. “Only one user existed,” first login, device login, Memory ID, or an unscoped global key alone is insufficient. Unknown-owner data stays quarantined/inaccessible and is never assigned automatically.

Recommended idempotent migration uses an inventory manifest containing source key, item type, content-free checksum, destination key/schema version, and outcome. Destination writes use conditional absence or expected migration version; source items remain unchanged during copy. A rerun verifies the destination checksum and does not overwrite newer data. Freeze mutations for final inventory/copy/cutover, then Strong Read-verify user-scoped targets before enabling the fixed User ID. Do not dual-write without a separately approved transaction consistency rule. Permission, Session, and Dispatch are not imported from Memory Backup; Sessions start absent and effective Permission defaults to DENIED.

Before user-scoped writes resume, rollback may route to the preserved legacy source. After new writes resume, do not point reads at stale legacy data; rollback then requires verified reverse migration or forward fix. Retain legacy source read-only until a separate retention/deletion decision; no arbitrary expiry is set here. Evidence authority, checksum algorithm, maintenance window, rollback operator, and retention duration need approval.

#### Security Audit and Error mapping proposal

Event classes include Device Credential registration/rotation/revocation; authentication outcome; Session issue/revoke/expiry; authorization denial; Permission grant/deny/revoke; Dispatch reservation outcome/state transition/UNKNOWN; and worker capability denial. Emit only through existing approved Audit types/schema. If no compatible type exists, use safe operational security telemetry until the Audit owner approves a new type. Record only principal/actor type, User/resource reference, opaque Credential/Dispatch reference, Permission Version, event time, outcome, and safe reason. Never store token/hash, secret, provider payload, Memory/Conversation body, or raw Permission document.

Keep RFC 9457 Problem Details. Use the Phase 2 mappings and non-disclosing behavior in `docs/integrated/api-design.md` §38.16; register the same codes, statuses, severity, retryability, and client message keys in R-20. Do not disclose whether another user's resource exists.

#### G-01-B closure checklist

G-01-B is **CLOSED** only when all ten design conditions are met. The user-approved decisions in §31.16 satisfy the decision-approval portion for the contracts they cover; implementation and test execution remain separate release gates.

1. Authentication / Session contract is approved and integrated with the existing API and device-authentication boundary.
2. User Identity / Scope contract (immutable UUID, `OWNER`, Backend-derived `USER`) is reflected in the authoritative API and Database contracts.
3. Device Credential Issue / Rotate / Revoke and Mac mini recovery contracts are integrated; no Passkey or Recovery Code flow is required.
4. Permission schema, effective states, exact Category / Purpose vocabulary, Provider registry, and version transitions are consistent across Security and Database designs.
5. Dedicated Security / Privacy table physical design, transaction boundary, GSI / TTL choices, and Memory Reset / Backup exclusion are accepted in Database Design.
6. Dispatch reservation / Permission change atomicity, item states, fencing, expiry, cancellation classification, and Recovery behavior are accepted and consistent with R-09.
7. Worker common-principal / capability boundary is integrated with the existing Worker contracts.
8. Audit Outbox events, content-free schema, atomicity, and RFC 9457 / R-20 mappings are reconciled with the Accepted Audit and API contracts.
9. Single User migration evidence, manifest, idempotency, quarantine, cutover, rollback, and source retention are contractually complete.
10. Normal, failure, boundary, concurrency, Default Deny, cross-user, Worker separation, Recovery, and ambiguous-send test requirements are mapped to the test registries.

Current result: **CLOSED for the design gate**. Security implementation and verification remain open and must satisfy §31.5 and §31.19 before production use.

### 31.15 Accepted Device Authentication Boundary and Fixed OWNER Integration

`api-design.md` API2-161〜168 and `integrated/database-design.md` DB2-109〜120 / Sections 29 and 38.5 already accept a distinct **Allowed Device Credential** for `PRIVATE_LAN_SECURE`: at least 256-bit Opaque Bearer Token, dedicated-key HMAC-SHA-256 digest, explicit Local Administration issue/revoke/rotate, TLS, and `401 DEVICE_AUTHENTICATION_REQUIRED`. Its current accepted physical layout is in the existing Memory table under `DEVICE_CREDENTIAL#...`; it is explicitly excluded from Memory Backup/Restore, Export, Search, AI Context, and Conversation History.

This project is single-user with one fixed OWNER. For Phase 2, a valid Allowed Device Credential is the permitted-device proof for that OWNER and is the only client authentication proof used to issue a Human Session. Backend maps the verified Device ID to the configured fixed User ID; it never accepts a client-selected User ID. The Device Credential remains distinct from the Human Session: each proves a different protocol step and retains its existing token, digest, persistence, lifetime, and error contract. Tailscale reachability alone grants neither proof.

Accordingly, the existing Security / Privacy table retains **Human Session, Permission, and Dispatch**. Passkey Credential, WebAuthn Challenge, Recovery Code, and Passkey recovery-context items are removed. The existing Allowed Device Credential records remain in their current Memory Table boundary; they are not moved or duplicated.

The existing API contract requires authentication before Body parsing, treats missing/invalid/revoked Device Token uniformly as `401 DEVICE_AUTHENTICATION_REQUIRED`, and retains `403 SECURE_TRANSPORT_REQUIRED` for an unsafe transport/profile. Those mappings remain for device authentication. Human Session invalidity and OWNER/Privacy decisions use distinct Human error mappings while preserving RFC 9457 and safe-response/logging rules. The Phase 1 Security Event Log remains auxiliary evidence; Phase 2 Security state changes use the R-09 Audit Outbox transaction and the Event contract in §31.19. Delivery remains disabled until implementation and verification.

The Device Credential Audit and persistence contract already excludes token/digest/key material and maintains Device Metadata, Token Locator, Control, and Active Directory under its accepted schema. Reuse that contract for device Issue / Rotate / Revoke audit and the existing Session Issue / Revoke events. No Device Token, Human Session token, token digest, digest key, or secret is logged or included in an Audit payload.

### 31.16 User-Approved G-01-B Decisions — 2026-12-06

This section records decisions explicitly approved by the design owner. It supersedes earlier **proposal / candidate** wording in §31 where the same item is addressed. The explicit Phase 1 / Phase 2 integration is in §31.18; it preserves Phase 1 behavior and does not silently change unrelated Accepted contracts. Recording approvals does not by itself close G-01-B.

#### Fixed OWNER, Device Credential, and Session

- Project Alice is a personal, single-user application. One fixed OWNER and one configured immutable User ID are used; user registration, switching, multiple OWNERs, and tenants are not provided. Existing User ID, OWNER, and USER Scope contracts remain.
- Apple Passkey / WebAuthn and OAuth providers are not used. There is no separate human authentication. A valid Allowed Device Credential is the OWNER's permitted-device proof and the basis for Human Session issuance.
- The client presents an Allowed Device Credential. Backend uses the existing verification path, resolves the Device ID and configured fixed OWNER User ID, then issues a Session. Client-provided User ID never determines the principal.
- Device Credential Issue, Rotate, and Revoke are performed through existing Local Administration on the Mac mini for the first and all subsequent devices. There is no existing-device approval, Public Pairing API, or new registration protocol. If all clients are lost, Local Administration on the Mac mini reissues a credential.
- Each Session is associated with the issuing Device ID and Credential Version. Revoke or Rotate of that Device Credential causes its associated Sessions to fail validation on their next request. Already authenticated in-flight requests are not rolled back by the existing Device Credential contract.
- A Session token is a 256-bit opaque random value. Return it once; persist only its SHA-256 digest (32-byte Binary `tokenHash`, with lowercase hexadecimal permitted in the key locator). Session expiry is fixed at 12 hours from issue. There is no Refresh Token or sliding renewal. At most five active Sessions may exist for the fixed OWNER; at the limit, reject issuance without automatically evicting a Session. Session revocation is server-side. TTL is cleanup only; every request verifies status and expiry authoritatively.

#### Recovery and credential handling

- Passkey Recovery Codes and Passkey-only recovery contexts are not used. Initial registration, additional device registration, rotation, individual revocation, and all-device recovery use the existing Mac mini Local Administration mechanism.
- Device Token, Session token, their digests, and digest keys are never included in logs or Audit payloads. Existing Device Credential Audit and Session Issue / Revoke events remain content-free.

#### Worker identity and capability

- All Backend workers use the common `SYSTEM_WORKER` principal and common authorization model; they do not use or inherit Human Session / `OWNER` authority. Backend-internal processing type selects the capability; user input cannot select the worker or capability.
- A worker operation must name its target User ID. The target must match the ownership of every accessed or mutated record. Unknown capability or owner mismatch is denied by default.
- Candidate capability labels remain examples, not an approved registry: `OPERATION_READ / OPERATION_UPDATE`, `RECOVERY_READ / RECOVERY_EXECUTE`, `NOTIFICATION_READ / NOTIFICATION_DELIVER`, `BACKUP_EXECUTE / RESTORE_EXECUTE`, `AUDIT_READ / AUDIT_VERIFY`, and `DISPATCH_RESERVE / DISPATCH_EXECUTE`. Existing worker contracts own their exact action rules. Worker-specific runtime/process isolation is not implied.

#### Privacy Permission

- The effective Permission states are `GRANTED` and `DENIED`; an absent item is `DENIED`. `REVOKED` is an Audit operation reason, not a third effective state. Initial state for all valid tuples is `DENIED`.
- Data Categories are exactly `MEMORY_CONTENT`, `MEMORY_METADATA`, and `USER_PREFERENCES`. Purposes are exactly `AI_RESPONSE_GENERATION` and `MEMORY_PROCESSING`. All six Category × Purpose combinations are managed. Evaluate the permission for each data category actually included in a provider payload.
- Permission is keyed by User × Provider × Data Category × Purpose. Provider IDs are Alice-owned stable IDs, with independent permission per provider (for example `OPENAI`). A model-only change does not change the Permission. `LOCAL` is outside external-transfer Permission. Backend-local processing is governed by Authorization and internal Privacy Policy.
- The approved Permission enums do not themselves define how every existing Memory / Relation / Conversation Context field is classified. A payload-to-category registry must map each field to one or more of the three categories before sending; until that mapping is complete, an unclassified field is not eligible for external transfer.
- Permission records use the dedicated Security / Privacy table. The approved Permission key is:

  ```text
  PK = USER#<userId>
  SK = PERMISSION#<providerId>#<dataCategory>#<purpose>
  ```

  Store `status` (`GRANTED | DENIED`), monotonically increasing `version`, `createdAt`, `updatedAt`, and `updatedBy`. Strongly consistent reads are required; no Permission cache is permitted. Revalidate immediately before external send and use the approved reservation/revocation transaction, not a prior read alone. Lookup failure or unknown state denies sending.
- Existing Global Settings, Memory Preferences, and Reset Point are not Permission records and must not be repurposed. Permission, Session, and Dispatch data are excluded from Memory Backup / Restore and Memory Reset / Delete. Allowed Device Credential remains excluded under its existing contract.

#### Dispatch, Audit, Error, and migration

- The durable Dispatch Reservation is the logical start of an external send and is serialized against Permission change on the same Permission item using conditional DynamoDB transaction/write semantics. Reservation records the Permission Version and a unique Dispatch ID. A reservation committed first proceeds under its reservation-time contract; a denial/revocation committed first blocks new reservations. No exactly-once physical Provider send is promised. After a reservation, pre-send failure or Provider outcome uncertainty is not automatically resent; retain unresolved state for Recovery. A later retry creates a new reservation and validates current Permission.
- All Security events in §31.4 are written through the Audit Outbox. A Security state change and its Audit Outbox entry must commit in one transaction; if the Audit write cannot commit, the Security state change does not succeed. Required metadata includes actor/target/result/reason, Permission Version and Dispatch ID when applicable. Never record device/session tokens or digests, Credential secrets, Memory content, or outbound payload. If provider-side effect succeeded but result persistence failed, preserve an unresolved state for Recovery.
- Security event families include Device Credential registration/rotation/revocation; Session issuance/revocation; Permission grant/deny/change; Dispatch reservation/denial/unknown outcome; and Worker Security-related processing. Events are content-free and do not include credentials or user content.
- Keep RFC 9457 Problem Details and register `SECURITY_AUTHENTICATION_4010` (401), `SECURITY_AUTHORIZATION_4030` (403), `PRIVACY_PERMISSION_4030` (403), and `SECURITY_AUTHORITY_5030` (503) in the existing R-20 Error Registry with the shared `errorCode`, `httpStatus`, `severity`, `retryable`, `clientMessageKey`, and server-only `internalMessage` attributes. The API Problem Details exposes `code`; preserve that wire contract. Do not reuse Device Credential codes for Human Session failures.
- Migrate only records whose owner is independently established. Quarantine records with unknown ownership; never assign them to the first logged-in User. Use a Migration Manifest, conditional writes for idempotency, preserve source records, identify post-migration writes, and do not delete post-migration data during rollback. Unsafe rollback is quarantine plus manual recovery. Manifest checksum algorithm, evidence acceptance, cutover operator, and legacy retention remain to be aligned with Database Design.

### 31.17 Integration Status and Resolved Design Contract

The approved minimum integration decisions are recorded in §31.18–31.19. Phase 1 behavior remains unchanged; Phase 2 boundaries are extensions applied only to Phase 2 operations. The former Audit compatibility blocker is resolved for design; implementation must still enforce the contract and must not bypass it.

| Topic | Existing Accepted contract | User-approved G-01-B decision | Required resolution |
|---|---|---|---|
| Audit event model / integrity | Existing R-09 User Event requires `userId`; Hash V1 is an unapproved candidate and supports the current Operation payloads only. | User and System Scopes are distinct; never fabricate a User ID; Security state and Outbox write are atomic. | Resolved by §31.19: preserve User keys and Hash V1 candidate; System Security uses explicit scope, separate keys, and `SYSTEM_SHA256_V1`. Keep the implementation delivery gate closed until the contract is implemented and verified. |

The Audit Event / integrity design contract is resolved by §31.19. G-01-B **design gate is CLOSED**; implementation and test execution remain separate gates. The current code must not deliver System Security Events until the approved contract is implemented.

### 31.18 Approved Minimum Integration Contract — 2026-12-06

This section records the user's approved integration decisions. It supplements §31.16 and does not change the still-unapproved Audit Hash V1 proposal.

- **API boundary:** Phase 1 Loopback behavior remains unchanged. Every Phase 2 USER-scoped operation requires a valid Human Session on every network profile; Backend derives the fixed User ID from that Session. Session issuance requires a valid Allowed Device Credential. Regular Session-authenticated operations and Session revocation require the Human Session only; Backend checks the Session-bound Device ID and Credential Version internally. Device authentication and Session validation remain separate checks; the Session does not represent a separate human-authentication factor. Each API operation declares its requirement in `docs/api-design.md`.
- **Audit:** Reuse R-09 Audit Sequence, Outbox, and Delivery Worker; add no Audit Table, Worker, or Runtime. User and System Scopes have independent Sequence and Delivery Cursor; never assign a fabricated User ID. Security state mutation, Sequence update, and Outbox Put commit atomically. Event content excludes tokens, credential secrets, Memory content, and outbound payload. The System Event and integrity contract is specified in §31.19.
- **Worker:** Per-worker Machine Credential authenticates the execution source. The logical principal is common `SYSTEM_WORKER`; Backend selects Capability from the trusted processing type, restricts each Credential to permitted processing, and rejects caller-supplied Capability. Workers receive no Human Session, OWNER authority, or inherited Privacy Permission.
- **Security Table:** Use one dedicated Security / Privacy DynamoDB Table for Session, Permission, and Dispatch. Preserve the approved Permission key `USER#<userId>` / `PERMISSION#<providerId>#<dataCategory>#<purpose>`. Add no GSI. Keep Allowed Device Credential in its existing Memory Table boundary. Physical keys and item contracts are in `docs/integrated/database-design.md` §49.9.
- **Session cap:** Enforce at most five live Sessions per User using five per-user conditional Slot Items. Slot acquisition and Session creation are one transaction. Revocation releases a Slot only when its stored Session ID matches. Expiry is checked from Session status and expiry time; TTL is cleanup only.
- **Migration:** Migrate only records with independent owner evidence. Quarantine unknown-owner data; never assign it to the first login. Use an idempotent Migration Manifest, conditional destination writes, preserve source data, and do not delete post-migration writes on rollback. Memory ID and Allowed Device Credential alone are not owner evidence.
- **Phase 1 Security Event Log:** Retain it as auxiliary evidence under the existing retention/logging rules. For Phase 2 Security state changes, the authoritative record is the R-09 Audit Outbox transaction. No generic Audit Table is added.
- **Completion gates:** G-01-B design gate is CLOSED by the approved contracts in §31.16–31.19. Security implementation completion remains OPEN until the Unit, API, and DynamoDB Local tests in §31.5 pass. AWS runtime identity remains separately verified.

### 31.19 Final R-09 System Scope Audit Contract — 2026-12-06

This contract closes the Audit design compatibility item. It does not change the existing User Scope keys or the approval status or contents of the `JCS_SHA256_V1` candidate. It adds no Audit Table, Worker, Runtime, GSI, or Shard Lock.

#### Scope and integrity

- Every new Security Audit Event carries `scopeType=USER` or `scopeType=SYSTEM`. USER events carry the actual `userId`; SYSTEM events omit `userId` entirely. Missing `scopeType` is accepted only for a legacy User Event that passes the compatibility rules below.
- New Phase 2 Security Events use the independent integrity identifier `SYSTEM_SHA256_V1`; existing Operation Events retain their existing integrity contract. The identifier is a contract/version label, not a claim that the implementation already supports it.
- Canonical input is a JSON object with the fixed members `hashVersion`, `scopeType`, and all 15 immutable Audit business fields: `eventId`, `userId`, `sequence`, `eventType`, `severity`, `actorType`, `actorId`, `targetType`, `targetId`, `operationId`, `recoveryId`, `correlationId`, `timestamp`, `schemaVersion`, and `payload`; add `payloadVersion` as the Security payload discriminator. The stored `hashVersion` is `SYSTEM_SHA256_V1`. For SYSTEM, canonical `userId` is JSON `null`, while the stored Event and Outbox omit the `userId` attribute. For USER, it is the actual non-empty User ID.
- Serialize the outer object and payload object using RFC 8785 JCS, then encode as UTF-8 and compute SHA-256; store lowercase hexadecimal. JCS determines lexicographic member order and JSON escaping. No Unicode normalization is performed. `sequence`, `schemaVersion`, and `payloadVersion` are positive decimal strings in the projection; timestamp is UTC ISO 8601 with exactly nine fractional digits. `hashVersion`, Scope, IDs, and Event Type are strings. Payload V1 values are strings only; unknown properties, duplicate keys, JSON numbers/booleans/arrays, nulls, and invalid JSON are rejected. Optional top-level values are explicit JSON `null`; required values missing or null invalidate the Event.
- Hash input includes the complete canonical member set above. It excludes `eventHash`, storage keys, delivery/claim/retry/lease attributes, and other mutable operational metadata. The Scope is bound into the digest; System Events cannot be reinterpreted as User Events or vice versa.
- Event, Outbox, and Snapshot must agree on Scope, User ID presence/value, Event ID, Sequence, Event Type, Schema/Payload Versions, timestamp, payload, integrity version, and hash. Any missing or unequal field fails delivery. Event Put remains conditional; Event ID and Sequence duplicates are rejected by the unique item keys and sequence conditions.

#### Phase 2 Security Event catalog

Payloads below are closed objects: listed fields are required, extra or duplicate properties and nulls are rejected. All strings use bounded, registered values; free-form exception messages and user-supplied text are prohibited.

| Event Type | Scope | Required Payload | Additional content restriction |
|---|---|---|---|
| `SECURITY_AUTHENTICATION_REJECTED` | SYSTEM | `reasonCode`, `occurredAt` | No attempted User ID, token, credential, IP, or request body |
| `SECURITY_AUTHORIZATION_REJECTED` | USER | `actionCode`, `resourceType`, `reasonCode`, `occurredAt` | Codes come from closed registries; no resource content or other User ID |
| `SECURITY_CREDENTIAL_REGISTERED` | USER | `credentialId`, `occurredAt` | Credential reference only; no secret or authenticator response |
| `SECURITY_CREDENTIAL_REVOKED` | USER | `credentialId`, `reasonCode`, `occurredAt` | No credential secret or assertion |
| `SECURITY_SESSION_ISSUED` | USER | `sessionId`, `credentialId`, `occurredAt` | `credentialId` is the opaque Allowed Device Credential reference; no Session token or token hash |
| `SECURITY_SESSION_REVOKED` | USER | `sessionId`, `reasonCode`, `occurredAt` | No Session token or token hash |
| `SECURITY_RECOVERY_SUCCEEDED` | USER | `recoveryId`, `method`, `occurredAt` | No credential secret or request content |
| `SECURITY_RECOVERY_FAILED` | SYSTEM | `reasonCode`, `occurredAt` | No attempted User ID, credential, or request content |
| `PRIVACY_PERMISSION_CHANGED` | USER | `providerId`, `dataCategory`, `purpose`, `previousStatus`, `newStatus`, `permissionVersion`, `reasonCode`, `occurredAt` | Status values are GRANTED or DENIED; REVOKE is a reason resulting in DENIED |
| `PRIVACY_DISPATCH_REJECTED` | USER | `dispatchId`, `providerId`, `dataCategory`, `purpose`, `permissionVersion`, `reasonCode`, `occurredAt` | No content sent or proposed for sending |
| `PRIVACY_DISPATCH_OUTCOME_UNKNOWN` | USER | `dispatchId`, `providerId`, `dataCategory`, `purpose`, `permissionVersion`, `occurredAt` | No request or Provider response body |
| `SECURITY_WORKER_ACTION` | USER | `workerType`, `action`, `result`, `reasonCode`, `occurredAt` | Only actions on this User's security/recovery state; no Machine Credential or Human Session secret. System-wide worker denials use SYSTEM scope and contain no User ID |

`occurredAt` is UTC ISO 8601 with nine fractional digits; `permissionVersion` is a positive decimal string. Payload fields are closed, versioned string-valued schemas. `result` is one of `SUCCEEDED`, `FAILED`, `DENIED`, or `UNKNOWN`; `workerType` is one of `OPERATION`, `RECOVERY`, `NOTIFICATION`, `BACKUP_RESTORE`, `AUDIT`, or `DISPATCH`; `action` for `SECURITY_WORKER_ACTION` is one of `CAPABILITY_CHECK`, `USER_SCOPE_CHECK`, or `PERMISSION_CHECK`; `actionCode` is one of `READ`, `CREATE`, `UPDATE`, `REVOKE`, `GRANT`, `DENY`, `RESERVE`, or `EXECUTE`; `resourceType` is one of `CREDENTIAL`, `SESSION`, `PERMISSION`, `DISPATCH`, or `USER_DATA`. `reasonCode` is one of the R-20 codes `SECURITY_AUTHENTICATION_4010`, `SECURITY_AUTHORIZATION_4030`, `PRIVACY_PERMISSION_4030`, `SECURITY_AUTHORITY_5030`, or the closed operation values `LOGOUT`, `USER_REQUEST`, `CREDENTIAL_REVOKED`, `CREDENTIAL_REPLACED`, `EXPIRED`, `GRANT`, `DENY`, or `REVOKE`. No other or free-form value is accepted. User IDs are immutable internal identifiers; other user-linked identifiers are opaque references, never names, email addresses, contact details, IP addresses, or user-supplied strings. The event list is limited to Phase 2 Security / Privacy decisions and does not define a generic Audit taxonomy. No Memory, Conversation, provider request/response, token, credential secret, Session hash, or free-form personal data may appear in Event attributes or Payload.

#### DynamoDB keys and atomicity

| System item | `pk` | `sk` |
|---|---|---|
| Event | `SYSTEM#SECURITY#AUDIT#EVENT#<eventId>` | `EVENT` |
| Security Event ID reservation (Coordination Table) | `SYSTEM#SECURITY#AUDIT#EVENT_ID#<eventId>` | `RESERVATION` |
| Sequence | `SYSTEM#SECURITY#AUDIT#SEQUENCE` | `COUNTER` |
| Delivery Cursor | `SYSTEM#SECURITY#AUDIT#DELIVERY` | `CURSOR` |
| Outbox | Existing `OUTBOX#AUDIT#SHARD#<00..07>` | `SYSTEM#SECURITY#SEQ#<20-digit sequence>#<eventId>` |

The Event key is conditionally written during delivery; the Event ID reservation is conditionally Put during creation in the existing Coordination Table and retained with the Audit evidence. This prevents reuse of an Event ID across distinct sequences before the Event is delivered. The Event, Outbox, and embedded complete Event Snapshot persist `scopeType=SYSTEM`, `hashVersion=SYSTEM_SHA256_V1`, `payloadVersion=1`, `eventHash`, and the agreed sequence/event fields; none stores a `userId` attribute. User Event keys remain unchanged. Sequence allocation uses a strongly consistent read followed by a version/last-sequence conditional update (or absent-item conditional Put for the first sequence); Outbox and Event ID reservation Puts require key absence. Thus concurrent writers cannot publish the same sequence or reuse an Event ID.

For a Security state change, one DynamoDB transaction contains the applicable state mutation(s), System Sequence conditional update, Event ID reservation Put, and Outbox conditional Put. Delivery uses the existing atomic three-action transaction: conditional Event Put, conditional Outbox `COMPLETED` update, and conditional System Cursor update from the immediately previous sequence. A failed/unknown transaction is not treated as delivered; existing Hold/Reconciliation rules apply. Strong reads and existing R-09 Worker claims/fencing are reused.

#### Legacy User compatibility

- A record without `scopeType` is Legacy User Scope only if it has a non-empty `userId`, its key is the existing User-specific key, and the rest of the existing schema and integrity verification succeeds. Do not rewrite it or recalculate its Hash.
- A legacy record that meets the existing User contract remains eligible under that contract. Any missing/malformed User ID, key mismatch, invalid Snapshot, or failed integrity check is quarantined/held and is never inferred to be SYSTEM.
- New User Events retain the existing User keys and existing Hash V1 candidate unchanged. New Security Event payloads use the versioned Security contract above; they are not silently added to the unapproved Operation Payload Schema V1.

#### Gate separation

**G-01-B design gate: CLOSED.** System Scope, Security Event payload, integrity, keys, atomicity, and legacy compatibility contracts are specified here. **Security implementation gate: OPEN** until Event/Outbox models, mappers, verifier, Worker, and focused tests implement this contract. AWS runtime/IAM and Provider behavior remain separate environment verification; they do not reopen the design gate.

### 31.20 MEMORY_EXPORT Download Session Security Boundary

MEMORY_EXPORT受付、Operation状態取得、Download Session発行、Archive取得およびFlutter完了通知は、すべて有効なHuman Sessionを要求する。User IDは認証済みSessionから解決し、Request BodyやPathでUserを選択させない。各Requestの認証時に既存Session契約どおりSession状態・期限と、発行元Allowed Device CredentialのActive状態・Credential Versionを照合する。Allowed Device Credentialを追加でHTTP要求する設計にはしない。

Download SessionはOperation ID、固定User ID、発行元Device ID / Credential Versionに束縛する。Session IDは推測困難な不透明値とし、APIは他User／他Operation／他Deviceに属するSessionの存在を区別可能な情報として漏らさない。各操作にHuman Session認証を要求し、Download Sessionだけを認証根拠にしない。Session期限はSnapshot Metadataの既存固定15分期限をExport上限として共用し、転送開始前かつSnapshot有効中だけ再発行を許す。15分の運用上の妥当性は未検証として扱う。

Archive取得は単回・非Rangeとし、中断後の再開を拒否する。Flutter完了通知は同じ認証済みUser／DeviceとDownload Sessionに結び付け、結果更新を条件付き・冪等に行う。同じ成功通知の再送だけを同じ結果として扱い、異なる内容や転送失敗後の成功通知は拒否する。Backend転送正常終了とFlutter通知の両方が永続確認された場合にOperationをSUCCESSとし、ダウンロード失敗・中断・期限切れ・通知期限切れはFAILEDとする。Operationの結果はArtifact／DEK Cleanupから独立し、Cleanup失敗によって終端状態を書き換えない。Cleanup未完了中のCrypto Slotは`CLEANUP_PENDING`を維持し、再利用を許さない。

Passphrase、Session Token、Device Credential、Download Sessionの秘密値、DEK、Archive本文をLog、Audit、Trace、Error Responseへ出力しない。AuditにはOperation／Sessionを示すOpaque ID、Action、結果およびReason Codeだけを記録する。Download Session IDの保存値形式、Audit Event追加の要否は既存Database／Audit Registryに従い、未登録Eventを勝手に発行しない。
