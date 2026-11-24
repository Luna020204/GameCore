# 게임 머니: 지갑과 거래 원장 (GC-201)

GameCore의 게임 머니는 플레이어 지갑(`wallets`)과 바꿀 수 없는 거래 원장(`ledger_entries`)으로 관리합니다. 모든 잔액 변경은 `WalletService`를 거치며, 지갑 갱신과 원장 기록이 한 트랜잭션에서 함께 이루어집니다.

> 공통 타입과 계약(PR0), 스키마와 Repository(PR1), `WalletService`(PR2), economy 구성 요소와 감사(PR3A), GameCore 시작과 로그인 연결(PR3B)까지 들어 있습니다. 각 절에 담당 PR을 표시했습니다. 플레이어가 쓰는 명령은 잔액 조회([`/balance`](#잔액-조회-명령-balance-bal-ms-62))뿐이고, 거래 기능은 아직 없습니다.

> 서버 매입 시장(24시간 판매량, 가격, 판매)은 [docs/market.md](market.md)에 있습니다.

## 현재 상태와 배포 주의 (PR3B 기준)

- **연결된 것:** `GameCoreServices`가 시작할 때 `economy.starting-balance-minor`를 읽고, `EconomyServices`를 만들고, 원장 유형 검사를 기다립니다. `PlayerAccountService`는 로그인 트랜잭션에서 로그인 참여자를 호출합니다. `GameCore.wallets()`로 `WalletService`를 얻을 수 있습니다.
- **서버에서 지금 일어나는 것:** 플레이어가 접속하면 지갑이 만들어지고, 초기 잔액이 0보다 크면 지급됩니다(기본값 0). **지갑은 로그인에서만 만들어집니다**(D16). 운영 코드에서 `WalletService`를 부르는 곳은 `/balance`의 조회(`wallet`)뿐이어서, 그 밖의 거래는 일어나지 않습니다.
- **시작 시 검사:** 설정이 잘못되면 DB를 열기 전에, 원장 유형이 이 버전과 맞지 않거나 검사가 제한 시간(`database.startup-timeout-seconds`, 열기·마이그레이션과 별도로 한 번 더) 안에 끝나지 않으면 DB를 닫고 GameCore를 비활성화합니다.
- **실패한 거래는 아무것도 남기지 않습니다.** 거절되거나 실패한 거래는 트랜잭션 전체가 롤백됩니다. 거래는 지갑이나 초기 지급을 만들지 않습니다.
- **커밋 결과가 불명확할 때(`CommitOutcomeUnknownException`, 시간 초과 등):** **새 Transaction ID를 만들지 마세요.** 원래 ID로 `findTransaction(id)`를 확인하고, 없으면 **같은 ID와 같은 내용**으로 다시 요청합니다. `CommitOutcomeUnknownException`이면 매니저가 FAILED가 되므로 서버를 재시작한 뒤에 확인합니다. 새 ID로 보내면 같은 거래가 두 번 반영될 수 있습니다.
- **⚠️ PR1이 병합된 뒤 서버를 시작하면 V2가 자동으로 적용됩니다.** `Migrations.all()`에 V2가 들어 있어서, GameCore가 시작하면서 마이그레이션을 실행할 때 `ledger_entry_types`, `wallets`, `ledger_entries`를 만듭니다. 로그에 `Database ready at schema version 2`가 남습니다.
  - **스키마 변경은 되돌릴 수 없습니다.** 마이그레이션은 앞으로만 진행하고, V2가 적용된 DB를 이전 버전 GameCore로 열면 시작을 거부합니다.
  - **배포 전에 DB를 백업하세요.** 서버를 정상 종료한 뒤 `plugins/GameCore/`의 `.db` 파일과, 있다면 `-wal`·`-shm` 파일까지 함께 복사합니다([README](../README.md)의 백업 절차와 같음).
- **기존 DB:** V1(`players`)까지 적용된 DB는 V2만 추가로 적용됩니다. **기존 `players` 데이터는 그대로 유지**되고, 지갑은 미리 만들지 않습니다. V2가 중간에 실패하면 전부 롤백되어 V1 상태로 남고, 원인을 해결한 뒤 다음 시작 때 다시 적용됩니다.

## 화폐 단위와 상한

- 금액은 `Money`이고 **최소 단위(minor)의 정수**로 저장합니다. **$1 = 100 minor**(소수 둘째 자리)입니다. `float`·`double`은 쓰지 않습니다.
- 일반 게임머니는 **Dollar(`$`)** 입니다(SlabByte, [branding.md](branding.md)). 바뀐 것은 플레이어에게 보이는 표기뿐이고, 저장값(minor), 가격, 원장, 거래 ID, DB 열, 코드 이름(`Money.MINOR_PER_COIN` 등)은 그대로입니다. 별도 화폐 아이템, 환율, 새 DB 마이그레이션은 없습니다. 프리미엄 화폐 Bits는 아직 없습니다(branding.md의 향후 설계).
- **표시 형식(`Money.display()`):** `$` + 천 단위 쉼표입니다. 센트가 0이면 소수점을 생략하고(`$1,250`, `$100`), 센트가 있으면 반올림하거나 버리지 않고 정확히 둘째 자리까지 보입니다(`$12.50`, `$0.25`, `$0.01`). 부호는 `-$75.50`, `+$100`(`Money.displaySigned`)입니다. 음수나 상한을 넘는 보고서 합계도 `Money.display(long)`로 같은 형식입니다.
- **원본 1개당 시세(`Money.displayRate`):** 소수 넷째 자리까지 보이고(넷째 자리에서 반올림), 같은 규칙으로 뒤의 0을 생략합니다: `$0.0398`, `$1.25`, `$250`. 0보다 크지만 `$0.0001`보다 작은 시세는 `$0`이 아니라 `<$0.0001`로 보입니다.
- 거래 금액은 정수 달러로 강제하지 않습니다. 센트 단위 거래와 잔액은 그대로입니다.
- `Money.format()`(`1250.00`, 기호·쉼표 없음)은 로그, 관리자 감사 기록, `Money.parse`가 다시 읽는 형식으로 그대로 둡니다. 관리자가 금액을 칠 때도 `$`나 쉼표 없이 `100`, `12.50`처럼 칩니다.
- 금액과 지갑 잔액은 **0 ~ 10^15 minor**($10,000,000,000,000)입니다. 이 범위를 벗어나는 `Money`는 만들 수 없습니다.
- `Money.parse("12.34")`는 소수 둘째 자리까지만 받습니다. 그보다 길면 반올림하지 않고 거부합니다. 부호, 공백, 자릿수 구분 기호, 지수 표기도 거부합니다.
- `Money`는 0을 허용합니다(빈 잔액). 0원 거래는 서비스가 거절합니다(아래).

## 오류 처리 정책

| 상황 | 결과 |
|---|---|
| 형식 오류: 음수, 상한 초과, 잘못된 Transaction ID나 reason | 값을 만들 때 `IllegalArgumentException`(호출자 코드에서 즉시) |
| null 인자 | 서비스 메서드는 실패한 `CompletableFuture`(`NullPointerException`)를 돌려주고 DB 작업은 하지 않음 |
| 형식은 맞지만 할 수 없는 요청: 0원, 잔액 부족, 상한 초과, 계정 없음, 같은 계정 간 이체, ID 충돌 | `WalletResult.Rejected(RejectReason, detail)`. 아무것도 바뀌지 않음 |
| DB 오류 | Future 실패(`DatabaseException`, `CommitOutcomeUnknownException`, 매니저 닫힘·FAILED 시 `IllegalStateException`) |

- `NullPointerException`과 `IllegalArgumentException`은 프로그래머 오류입니다. 같은 입력으로 재시도해도 소용없습니다.
- **DB 오류는 "반영되지 않음"을 뜻하지 않습니다.** 같은 Transaction ID로 확인하거나 재시도합니다([database.md](database.md#failed-상태와-종료재시작)).
- `Rejected.detail`은 로그와 진단용 영어 문장입니다. 플레이어에게 그대로 보여 주지 않고, 플레이어용 문구는 `RejectReason`으로 만듭니다.

## Transaction ID 규칙

- 호출자가 **업무 요청 하나당 ID 하나**를 만들어 넘기고, 그 요청을 재시도할 때도 **같은 ID**를 씁니다. 그래야 잔액이 한 번만 바뀝니다.
- 형식은 1~64자, `a-z 0-9 : . _ -`입니다. `TransactionId.of(...)`로 만들고, 자연스러운 키가 없으면 `TransactionId.random()`을 씁니다.
- **`sys:`로 시작하는 ID는 GameCore 전용**이라 `TransactionId.of`가 거부합니다(예: 초기 지급 `sys:wallet-init:<uuid>`).
- 같은 ID로 다시 요청하면 (유형, 송신자, 수신자, 금액, reason)을 비교합니다. 같으면 `AlreadyApplied`(잔액 변화 없음), 다르면 `Rejected(TRANSACTION_ID_CONFLICT)`입니다.
- 실패한 요청은 원장에 기록하지 않으므로, 잔액 부족으로 실패한 ID가 나중에 같은 ID로 성공할 수 있습니다. **오래된 요청을 재시도하지 않는 것은 호출자의 책임**입니다.
- 서로 다른 ID로 같은 일을 두 번 요청하면(더블 클릭 등) 서비스가 막을 수 없습니다. 업무 단위로 결정적인 ID를 만드세요.

## reason 규칙

- 필수이고, **고정된 기계용 코드**입니다. 형식은 `module.reason`(소문자, 숫자, `_`, 점으로 구분, 점 1개 이상), 64자 이하입니다. 예: `claim.purchase`, `wallet.initial`
- 재시도 비교 항목에 들어가므로 사용자 문구나 번역 문장을 넣지 않습니다.

## 거래 유형

| 유형 | 송신자 | 수신자 | 의미 |
|---|---|---|---|
| `MINT` | 없음 | 있음 | 서버가 돈을 만듦(초기 지급 포함) |
| `SINK` | 있음 | 없음 | 돈이 경제에서 빠짐(Claim 비용 등) |
| `TRANSFER` | 있음 | 있음 | 서로 다른 두 플레이어 사이 이동 |

- 서비스는 `LedgerEntryType` enum의 값으로만 원장을 씁니다. DB의 유형 테이블에 행을 추가하는 것만으로는 새 유형을 쓸 수 없습니다.
- 조회할 때는 모르는 유형이라도 원본 코드(`LedgerTypeCode`)를 그대로 보존합니다.
- **새 유형은 명시적인 마이그레이션, enum 상수, 서비스 메서드, 감사 규칙 검토를 한 PR에서 함께** 추가합니다.

## 스키마와 마이그레이션

V2 마이그레이션 `Create wallets and ledger` 하나가 아래를 함께 만듭니다. 중간에 실패하면 전부 롤백되고 V1 상태가 그대로 남습니다. V1까지 적용된 기존 DB에서는 V2만 적용되며, **지갑은 미리 만들지 않습니다**(backfill 없음).

| 테이블 | 내용 |
|---|---|
| `ledger_entry_types` | 유형 코드(대문자와 `_`, 32자 이하)와 `has_from`·`has_to`(0 또는 1, 적어도 한쪽은 1). 초기 행: MINT(0,1), SINK(1,0), TRANSFER(1,1) |
| `wallets` | `player_uuid`(PK, `players` FK), `balance_minor`(정수, 0 ~ 10^15), `created_at`, `updated_at`(≥ `created_at`) |
| `ledger_entries` | `entry_id`(기록 순서), `transaction_id`(**UNIQUE**, 1~64자), `type`(유형 테이블 FK), `from_uuid`·`to_uuid`(`wallets` FK), `amount_minor`(1 ~ 10^15), `reason`(1~64자), `from_balance_after`·`to_balance_after`, `created_at` |

DB가 직접 강제하는 규칙:
- 송신자와 수신자 중 적어도 하나가 있어야 하고, 둘이 같을 수 없습니다.
- 송신자가 있으면 `from_balance_after`가 있어야 하고, 없으면 없어야 합니다. 수신자와 `to_balance_after`도 같습니다. 값은 0 ~ 10^15입니다.
- **형태 트리거:** 행의 송신자·수신자 유무가 `ledger_entry_types`의 형태와 맞아야 합니다. 맞지 않거나 모르는 유형이면 `ledger entry does not match its type`으로 거부합니다.
- **불변 트리거:** `ledger_entries`와 `ledger_entry_types`는 UPDATE와 DELETE가 거부됩니다(`… are immutable`).
- FK 때문에 원장 행이 있는 지갑이나, 지갑이 있는 플레이어는 지울 수 없습니다.
- 잔액 상한 10^15는 `Migrations`에도 상수로 들어 있습니다. database 패키지는 economy를 참조할 수 없어서, `Money.MAX_MINOR`와 같은지는 테스트(`SqliteWalletRepositoryTest`)로 확인합니다.

**새 거래 유형 추가:** 새 마이그레이션에서 `INSERT INTO ledger_entry_types …` 한 줄로 추가합니다. 테이블을 다시 만들 필요가 없습니다. 같은 PR에 `LedgerEntryType` 상수, 서비스 메서드, 감사 규칙 검토, 테스트를 함께 넣습니다(위 "거래 유형" 절). 시작할 때는 `LedgerTypeCheck`가 Java 유형이 모두 DB에 같은 형태로 있는지 확인하고, 아니면 시작을 중단합니다. DB에만 있는 유형은 경고만 남깁니다.

## Repository (패키지 내부)

`SqliteWalletRepository`와 `SqliteLedgerRepository`는 서비스만 쓰는 저장 계층입니다.
- **호출자가 넘긴 Connection으로 SQL 한 문장씩만 실행합니다.** 트랜잭션을 열거나, 커밋하거나, 롤백하지 않습니다. 호출자가 예외로 끝나면 Repository가 쓴 내용도 함께 롤백됩니다.
- **업무 규칙(0원 거절, 멱등성, 같은 계정 이체)은 서비스(PR2)가 판단합니다.** Repository가 하는 일은 다음뿐입니다.

| 메서드 | 동작 |
|---|---|
| `wallets.insertIfAbsent` | 잔액 0인 지갑을 만듭니다. 이미 있으면 아무것도 하지 않고 false. 계정이 없으면 FK 오류 |
| `wallets.debit` | 잔액이 충분할 때만 차감합니다(`WHERE balance_minor >= ?`). 아니면 false이고 변화 없음 |
| `wallets.credit` | 결과가 상한 이하일 때만 더합니다. 아니면 false이고 변화 없음 |
| `ledger.insert` | 한 행을 쓰고, 같은 트랜잭션에서 다시 읽어 저장된 모습(`entry_id` 포함)을 돌려줍니다. 같은 Transaction ID면 UNIQUE 오류 |
| `ledger.findByTransactionId` | ID로 한 행 조회 |
| `ledger.history` | 그 지갑이 송신자이거나 수신자인 행을 최신순으로 조회. `beforeEntryId` 커서 방식(첫 페이지는 `Long.MAX_VALUE`), limit 1~100 |

- `updated_at`은 뒤로 가지 않습니다(`max(updated_at, ?)`).
- 조회할 때 유형, Transaction ID, reason은 **저장된 값 그대로** 읽습니다. 그래서 이 버전이 모르는 유형의 행도 실패 없이 읽힙니다. 테이블 제약이 막았어야 할 손상된 행은 `SQLException`으로 보고합니다.

## WalletService 사용법

| 메서드 | 하는 일 |
|---|---|
| `wallet(owner)` | 지갑 조회. 없으면 `Optional.empty()`이고 **지갑을 만들지 않음** |
| `mint(id, to, amount, reason)` | 서버가 발행해 `to`에 지급 |
| `sink(id, from, amount, reason)` | `from`에서 차감해 경제 밖으로 회수(Claim 비용 등) |
| `transfer(id, from, to, amount, reason)` | `from`에서 `to`로 이체. 두 잔액이 한 트랜잭션에서 함께 바뀜 |
| `findTransaction(id)` | 그 ID로 기록된 원장 행. 반영된 적 없으면 empty |
| `history(owner, beforeEntryId, limit)` | 최신순 이력. 첫 페이지는 `Long.MAX_VALUE`, limit 1~100 |

모든 메서드는 바로 `CompletableFuture`를 돌려주고 DB 스레드에서 완료합니다. Paper API는 부르지 않으므로, 결과로 게임 상태를 바꾸려면 메인 스레드로 돌아갑니다. 돌려받은 Future를 취소해도 DB 작업은 멈추지 않습니다.

### 결과
- `Applied(entry)`: 이번 호출로 잔액이 바뀌었습니다.
- `AlreadyApplied(entry)`: 같은 ID와 같은 내용(유형, 송신자, 수신자, 금액, reason)의 요청이 이미 반영됐습니다. 이번에는 아무것도 바뀌지 않았습니다. 지금 잔액이 부족해도 이미 반영된 요청이면 이 결과입니다.
- `Rejected(reason, detail)`: 아무것도 바뀌지 않았고 Transaction ID도 소비되지 않습니다.
  - DB를 거치지 않고 바로 거절하는 경우: 0원(`INVALID_AMOUNT`), 같은 계정 간 이체(`SAME_ACCOUNT`)
  - 트랜잭션 안에서 거절하는 경우: `TRANSACTION_ID_CONFLICT`, `UNKNOWN_PLAYER`, `NO_WALLET`, `INSUFFICIENT_FUNDS`, `BALANCE_LIMIT`
  - `UNKNOWN_PLAYER`는 그 UUID의 계정이 없다는 뜻이고, `NO_WALLET`은 계정은 있지만 지갑이 없다는 뜻입니다. `NO_WALLET`은 그 플레이어가 로그인한 뒤 같은 ID로 다시 요청하면 처리될 수 있습니다.
- **실패한 Future:** null 인자(`NullPointerException`, DB 작업 없음), 잘못된 이력 페이지(`IllegalArgumentException`), 그리고 DB 오류입니다. **DB 오류는 "반영 안 됨"을 뜻하지 않습니다.** `findTransaction(id)`로 확인하거나, 같은 ID로 같은 요청을 다시 보내세요. 최대 한 번만 반영됩니다.

### 한 거래의 처리 순서 (`inTransaction` 하나)
1. Transaction ID로 원장을 조회합니다. 있으면 내용을 비교해 `AlreadyApplied` 또는 `TRANSACTION_ID_CONFLICT`로 끝납니다.
2. 거래에 관련된 지갑을 송신자, 수신자 순서로 읽습니다(`WalletProvisioning.findWallet`). **지갑을 만들지 않습니다.** 지갑이 없으면 `NO_WALLET`, 계정이 없으면 `UNKNOWN_PLAYER`로 거래 전체를 거절합니다. 지갑이 있으면 주인이 오프라인이어도 거래할 수 있습니다.
3. 쓰기 전에 **송금자 잔액과 수령자 상한을 모두 검사합니다.** 실패하면 내부 예외로 트랜잭션 전체를 롤백한 뒤 `Rejected`로 돌려줍니다.
4. 잔액을 바꿉니다(조건부 UPDATE). 3단계를 통과했는데 영향 행이 0이면 정상적으로는 일어날 수 없는 상황이라 **예외로 롤백하고 Future를 실패**시킵니다. 그래서 `debit`·`credit`의 `false`는 "지갑 없음"(2단계)이나 "잔액·상한"(3단계)과 섞이지 않고, 한쪽만 바뀐 채 커밋되는 일이 없습니다.
5. 원장 한 행을 씁니다. 실패하면 잔액 변경까지 모두 롤백됩니다.

- **동시 요청:** DB 스레드 하나가 순서대로 처리하므로 같은 ID의 요청이 동시에 와도 한 번만 반영되고, 잔액 갱신이 유실되지 않습니다.
- **시각:** 거래 시각은 서비스를 호출한 순간의 시각입니다.

## EconomyServices: 구성과 시작 검사 (PR3)

경제 기능의 실행 객체는 `EconomyServices` 하나로 만듭니다. `GameCoreServices`가 GameCore 시작 때 한 번 만듭니다.

| 메서드 | 하는 일 |
|---|---|
| `EconomyServices.create(database, settings, clock, logger)` | 객체만 구성합니다. **DB 작업이나 비동기 작업을 시작하지 않습니다.** 인자가 null이면 `NullPointerException` |
| `wallets()` | `WalletService`. 항상 같은 인스턴스 |
| `loginParticipant()` | 로그인 트랜잭션에서 지갑을 보장하는 `LoginParticipant`(identity의 인터페이스). 항상 같은 인스턴스 |
| `verifyLedgerTypes()` | 시작 시 유형 검사(`LedgerTypeCheck`)를 DB 스레드에 넣고 `CompletableFuture<Void>`를 돌려줍니다 |

- `create`는 `WalletProvisioner`를 **하나만** 만들어 `WalletService`와 로그인 참여자에게 넘깁니다. 로그인 참여자만 지갑을 만들고(`ensureWallet`), `WalletService`는 읽기만 합니다(`findWallet`). Provisioner, 로그인 참여자 클래스, Repository는 패키지 밖에 공개하지 않습니다.
- `verifyLedgerTypes()`는 읽기만 합니다. 유형이 맞으면 정상 완료되고(DB에만 있는 유형은 경고 로그), Java 유형이 DB에 없거나 형태가 다르면 `IllegalStateException`, 테이블을 읽지 못하면 `DatabaseException`으로 실패합니다.
  - **결과를 기다리는 것, 시간 제한, 실패 시 시작 중단은 호출자의 책임입니다.** `GameCoreServices`가 맡습니다.
  - **DB 스레드에서 부르면 안 됩니다.** `DatabaseManager.submit` 규칙대로 그 자리에서 `IllegalStateException`이 납니다.
- 시작 시에는 이 유형 검사만 합니다. 전체 감사(`LedgerAudit`)는 시작 과정에서 실행하지 않습니다(아래 "정합성 감사").

```java
// GameCoreServices.start의 연결 순서를 줄인 것
EconomySettings settings = EconomySettings.parse(config.get(EconomySettings.STARTING_BALANCE_KEY)); // DB를 열기 전
EconomyServices economy = EconomyServices.create(database, settings, clock, logger);
awaitLedgerTypeCheck(economy.verifyLedgerTypes(), startupTimeout); // 실패·시간 초과는 시작 실패, DB를 닫음
PlayerAccountService accounts = new PlayerAccountService(database, clock, List.of(economy.loginParticipant()));
WalletService wallets = economy.wallets();
```

## 지갑 생성과 초기 지급 (PR3, D16)

**지갑과 초기 지급은 로그인에서만 만들어집니다(D16 C안, MS-63).** 이 규칙은 지갑의 생성에 관한 것입니다. 이미 지갑이 있는 플레이어는 오프라인이어도 거래할 수 있습니다.

| 상황 | 결과 |
|---|---|
| 로그인, 지갑 없음 | 지갑 생성, 초기 지급 1회 |
| 로그인, 지갑 있음 | 변화 없음 |
| 거래, 지갑 있음(온라인·오프라인 무관) | 기존 규칙대로 처리 |
| 거래, 계정은 있고 지갑 없음 | `Rejected(NO_WALLET)`, 아무것도 안 바뀜, ID 소비 안 됨 |
| 거래, 계정 없음 | `Rejected(UNKNOWN_PLAYER)`, 아무것도 안 바뀜, ID 소비 안 됨 |

한 거래의 송신자나 수신자 중 하나라도 지갑이 없으면 거래 전체를 거절합니다. 둘 다 문제이면 송신자를 먼저 판단합니다.

**계약 `WalletProvisioning`**
- `ensureWallet`: 로그인 참여자만 호출합니다. 호출자의 트랜잭션 안에서만 동작하고 트랜잭션을 열거나 끝내지 않음, 계정 없는 UUID는 `UnknownPlayer`, 기존 지갑은 `Existing`이고 다시 지급하지 않음, 새 지갑은 잔액 0으로 만들고 초기 지급이 0보다 크면 `sys:wallet-init:<uuid>` MINT 한 건을 같은 트랜잭션에 기록한 뒤 `Created`
- `findWallet`: `WalletService`가 호출합니다. 읽기만 하며 `Found`, `NoWallet`, `UnknownPlayer` 중 하나를 돌려줍니다.
- 실제 구현은 패키지 내부 `WalletProvisioner`입니다. 계정 확인은 호출자의 연결로 `players` 테이블을 읽어서 합니다(`SELECT 1 FROM players WHERE player_uuid = ?`).
- `players`에 계정이 있는 UUID에만 지갑을 만듭니다.
- `EconomyPackageStructureTest`가 `ensureWallet` 호출이 `WalletLoginParticipant`에만 있는지 검사합니다.

**설정 `economy.starting-balance-minor` (`EconomySettings`)**
- 단위는 minor($1 = 100 minor)이고, 범위는 **0 ~ 10^15 minor**입니다. 기본값은 **0**입니다.
- YAML 정수(`Integer`·`Long`)만 받습니다. 소수(`1.5`, `100.0`), 따옴표로 감싼 숫자(`'100'`), 문자열, `true`, long 범위를 넘는 수, 범위 밖의 수는 `IllegalArgumentException`으로 거부합니다. 잘못된 값을 0으로 바꾸지 않습니다.
- **키가 없으면 기본값 0**입니다. Bukkit 설정은 null 값을 저장하지 않으므로, 값을 비워 둔 경우(`starting-balance-minor:`)와 `~`도 키가 없는 것과 같이 0이 됩니다.

**초기 지급 규칙**
- **지갑을 새로 만든 그 호출에서만** 지급합니다. 기존 지갑을 만나면 지급을 다시 시도하지 않습니다.
- 초기 지급은 MINT 1건이고, Transaction ID는 `sys:wallet-init:<uuid>`, reason은 `wallet.initial`입니다.
- 초기 잔액이 **0이면 지갑만 잔액 0으로 만들고 원장은 기록하지 않습니다.**
- 양수이면 지갑 생성, 잔액 반영, MINT 기록이 **호출자의 한 트랜잭션** 안에서 함께 일어납니다. 그 트랜잭션이 어떤 이유로든 롤백되면 지갑도 초기 지급도 남지 않고, 다음 시도에서 정확히 한 번 지급됩니다.
- **설정 변경은 기존 지갑에 소급하지 않습니다.** 바뀐 값은 그 뒤 새로 만들어지는 지갑에만 적용됩니다. 예: 0에서 양수로 바꾸면, 이미 잔액 0으로 지갑이 생긴 플레이어는 받지 못합니다.
- 새로 만든 지갑인데 그 지급 ID가 원장에 이미 있으면(정상적으로는 FK 때문에 생길 수 없음) 다시 지급하지 않고 `IllegalStateException`으로 호출자의 트랜잭션 전체를 롤백합니다.

**계정 없는 UUID의 처리는 호출 경로마다 다릅니다.**

| 경로 | 결과 |
|---|---|
| `WalletService`의 거래 | `Rejected(UNKNOWN_PLAYER)`. 아무것도 바뀌지 않음 |
| 로그인 참여자 | 로그인 트랜잭션에서는 계정이 방금 기록됐어야 하므로 `IllegalStateException`. 로그인 트랜잭션 전체가 롤백됨 |

## 로그인 연동 (PR3B)

로그인 기록 시점과 이벤트 순서는 [identity.md](identity.md#로그인-처리-흐름)에 있습니다. 구성 단계(`AsyncPlayerConnectionConfigureEvent`)에서 계정, 지갑, 초기 지급을 한 트랜잭션으로 기록합니다.

- 로그인 참여자(`EconomyServices.loginParticipant()`)는 identity의 `LoginParticipant` 계약을 따릅니다. 로그인 트랜잭션의 연결로 지갑을 보장하고, 트랜잭션을 열거나 끝내지 않으며, 지갑 생성 시각은 계정에 기록된 로그인 시각입니다.
- 첫 로그인에서 지갑과 초기 지급이 생기고, 재접속에서는 기존 지갑을 그대로 씁니다.
- 지갑 쪽에서 오류가 나면(DB 오류, 계정 없음, 불변식 위반) 예외를 던지므로, 계정 기록까지 포함한 로그인 트랜잭션 전체가 롤백되고 접속은 거부됩니다(fail-closed).
- **로그인 타임아웃:** 접속 대기 시간이 지나 플레이어가 거부되어도, 이미 큐에 들어간 DB 작업은 취소되지 않고 나중에 커밋될 수 있습니다. 그러면 계정과 지갑, 초기 지급이 남습니다. 지갑과 초기 지급은 UUID 기준이라 다음 로그인에서는 기존 지갑을 그대로 쓰고 **다시 지급하지 않습니다.**
- **지갑 없는 기존 계정:** 계정이 새것인지와 상관없이, 다음 로그인에서 지갑과 초기 지급이 생깁니다. V2 배포 뒤 처음 접속하는 기존 플레이어가 여기에 해당합니다.
- **입장을 보장하지 않습니다(Policy A의 한계).** 기록 뒤의 재검사 거부, 연결 종료, 시간 초과 뒤의 커밋에서는 입장하지 못한 플레이어에게도 지갑과 지급이 남습니다. 회수하지 않고 다시 지급하지도 않습니다. 목록은 [identity.md의 알려진 한계](identity.md#알려진-한계)에 있습니다.

**D16: 결정된 정책 (C안, MS-63)**
- Justin과 Luna가 합의했습니다. 설계 Rev.4의 "오프라인 수령자 지급"을 대체합니다. 거래는 지갑을 만들지 않으므로, GC-003 때 거부되면서 계정만 남은 UUID는 거래만으로 지급받지 못합니다.
- **유지되는 것:** 로그인 처리 시점(Policy A)은 그대로입니다. 위의 한계대로, 커밋 뒤 입장하지 못해도 지갑과 지급은 남습니다.
- **별도 정책으로 남은 것:** 밴·화이트리스트 자격은 거래에서 확인하지 않습니다. 지갑이 있으면 밴된 계정도 거래 상대가 될 수 있으므로, 플레이어 거래 기능을 만들 때 정해야 합니다.
- **초기 잔액 인상은 별도 결정입니다.** 설정 변경은 소급하지 않으므로, 잔액 0으로 지갑을 받은 플레이어는 값을 올려도 받지 못합니다.

## 잔액 조회 명령: `/balance`, `/bal` (MS-62)

플레이어가 자기 지갑 잔액을 봅니다. 플레이어 이름 인자는 없고, 다른 플레이어의 잔액은 볼 수 없습니다. 내역은 아래 `/balance history`입니다. `BalanceCommand`(`gamecore.command`)가 `LifecycleEvents.COMMANDS`로 등록하며, `plugin.yml`의 `commands`는 쓰지 않습니다.

- **권한:** `gamecore.balance`, 기본값 `true`. 명령 트리와 실행 시점에 모두 검사합니다.
- **표시:** `Money.display()`를 씁니다. 100 minor = $1.00입니다. 예: `Your balance: $1,250`.
- **읽기 전용:** `WalletService.wallet(UUID)`만 부릅니다. 지갑, 초기 지급(MINT), 원장, 타임스탬프 중 어느 것도 바뀌지 않습니다.
- **대상:** `CommandSourceStack.getSender()`로 정합니다. `getExecutor()`는 쓰지 않으므로 `/execute as <다른 플레이어> run balance`도 명령을 친 사람의 잔액을 보여 줍니다. 콘솔과 커맨드 블록은 executor를 지정해도 거부합니다(`Only players can use this command.`).
- **별칭:** Paper에서 별칭은 다른 명령을 덮어쓰지 않습니다. `/bal`이 이미 있으면 WARNING을 남기고, `/balance`와 `/gamecore:bal`로 쓸 수 있습니다. 반대로 `/balance`는 같은 이름의 다른 명령을 덮어씁니다.

조회는 DB 스레드에서 이루어지고, 명령은 바로 돌아옵니다. 응답은 스케줄러로 메인 스레드에 넘겨서 보냅니다.

**진행 중 조회는 플레이어(UUID)당 1개입니다.** 앞선 조회가 끝나기 전에 다시 실행하면 DB 작업을 추가하지 않고 `Still checking your balance.`만 보여 줍니다. 그래서 반복 실행해도 로그인과 거래가 함께 쓰는 DB 대기열이 늘지 않습니다. 쿨다운은 없어서, 조회가 끝나면 바로 다시 실행할 수 있습니다. 조회가 실패하거나 응답을 보내지 못해도 제한은 풀립니다.

| 상황 | 플레이어가 보는 것 | 서버 로그 |
|---|---|---|
| 지갑 있음 | `Your balance: <금액>`(예: `$1,250`) | 없음 |
| 지갑 없음(0으로 표시하지 않음) | `You don't have a wallet yet.` | 없음 |
| DB 오류, DB 닫힘, FAILED | `Could not read your balance. Please try again in a moment.` | 원인과 UUID를 WARNING으로 |
| 앞선 조회가 아직 진행 중 | `Still checking your balance.` | 없음 |
| 조회 중 로그아웃(재접속해도 동일) | 없음 | 없음 |
| 플러그인 비활성화 | 없음. 비활성화된 뒤에는 명령도 실행되지 않음 | 없음 |
| 스케줄러가 응답을 거부(종료 중) | 없음 | 원인과 UUID를 WARNING으로 |

**로그인 세션이 끝난 요청의 결과는 버립니다.** 조회 중 로그아웃하면 같은 UUID로 다시 접속해도 이전 결과(오류 포함)를 보내지 않으며, 재접속한 뒤에는 `/balance`를 새로 실행할 수 있습니다. 요청은 자신을 보낸 `Player` 객체를 약한 참조로만 기억해 세션을 구분하고, 응답 직전과 `PlayerQuitEvent`에서 비교합니다. 그래서 이전 세션의 이벤트나 뒤늦은 결과가 새 세션의 요청을 지우지 않습니다.

**실제 서버에서 시험하지 않은 것:** 자동 테스트는 실제 Brigadier와 `WalletService`, 임시 SQLite를 쓰지만 Paper의 플러그인, 서버, 스케줄러, 발신자, 퇴장 이벤트 발생은 가짜입니다. 명령과 리스너 등록, `/execute` 아래의 실제 발신자, 비활성화 중 스케줄러의 거부, 재접속과 리스폰 중의 실제 응답은 실제 서버에서 확인해야 합니다.

### 지갑 내역: `/balance history [page]`

플레이어가 자기 원장 기록을 최신순으로 봅니다(GDD 3.1 변경 불가 원장, 6.1 지갑 확인). 자동 판매 수입이 어디서 들어왔는지, Claim 결제로 얼마가 나갔는지 플레이어가 직접 확인할 수 있습니다. 표시 형식은 `BalanceHistory`, 조회는 기존 `WalletService.history(UUID, beforeEntryId, limit)`를 씁니다.

- **한 줄 형식:** `+$121.50 Auto-Sell Terminal payout · 5m ago · balance $1,121.50`. 받은 금액은 초록 `+`, 낸 금액은 빨강 `-`입니다. `balance`는 그 기록 직후 자기 잔액(`to_balance_after` 또는 `from_balance_after`)입니다.
- **페이지:** 한 페이지 8개, 1~10페이지입니다. 범위 밖 숫자는 명령 문법 오류입니다. `page × 8 + 1`개를 읽어서 다음 페이지가 있을 때만 `Older: /balance history <n+1>`을 붙입니다. 10페이지는 81개라 한 번의 원장 조회 한도(100) 안입니다.
- **사유 이름:** `market.sell` Sold to the server, `terminal.sell` Auto-Sell Terminal payout, `claim.purchase` Claim purchase, `claim.renewal` Claim renewal, `admin.grant`·`admin.take`·`admin.reset` Added by / Removed by / Reset by an admin. 모르는 사유 코드는 코드 그대로 보여 줍니다.
- **보이는 범위:** 자기가 보내거나 받은 기록만 보이고, 송금 상대의 UUID나 이름은 표시하지 않습니다. 트랜잭션 ID도 표시하지 않습니다(관리자는 `/gcadmin tx`).
- **경과 시간:** 1분 미만 `just now`, 1시간 미만 `Nm ago`, 48시간 미만 `Nh ago`, 그 이상 `Nd ago`. 서버 시계 기준이고, 미래 시각은 `just now`로 보입니다.
- `/balance`와 같은 규칙: 읽기 전용, 발신자 기준, 플레이어만, 진행 중 조회는 `/balance`와 합쳐서 UUID당 1개(`Still checking your balance.`). 실패하면 `Could not read your wallet history. Please try again in a moment.`와 WARNING 로그입니다.

| 상황 | 플레이어가 보는 것 |
|---|---|
| 기록 없음 | `No transactions yet.` |
| 기록보다 뒤 페이지 | `No transactions on page <n>. Try /balance history.` |

## 정합성 감사 (PR3)

`new LedgerAudit(database).run()`은 `CompletableFuture<AuditReport>`를 돌려줍니다. 운영용 감사 명령은 GC-201 범위 밖이며, 나중에 관리자 명령이나 유지보수 작업에서 부르는 것을 전제로 합니다. **서버 시작 시 자동으로 실행되지 않습니다.**

검사 항목:
1. **지갑마다:** 잔액 = 받은 금액 합계 − 보낸 금액 합계(그 지갑이 나오는 모든 원장 행 기준)
2. **원장 행이 있는 지갑마다:** 가장 최근 행이 기록한 그 지갑의 잔액(`from_balance_after` 또는 `to_balance_after`) = 현재 잔액
3. **전체 통화량:** 모든 잔액의 합 = 송신자 없는 행의 금액 합(발행) − 수신자 없는 행의 금액 합(회수). 유형 이름이 아니라 행의 형태로 계산하므로, 나중에 추가될 유형도 같은 방식으로 셉니다.
4. **보고용:** 초기 지급(`MINT`, 송신자 없음, reason `wallet.initial`)의 건수와 합계, 저장된 유형 코드별 행 수. 판정에는 영향이 없습니다.

결과(`AuditReport`):

| 판정 | 뜻 |
|---|---|
| `PASS` | 모든 검사를 끝냈고 맞음 |
| `MISMATCH` | 하나 이상의 검사에서 맞지 않는 데이터가 확인됨. 다른 검사가 계산 불가여도 이쪽이 우선 |
| `UNVERIFIABLE` | 맞지 않는 것은 없지만, 합계가 long 범위를 넘어 끝내지 못한 검사가 있음 |

- 지갑별 불일치(`walletMismatches`), 최근 행 잔액 불일치(`balanceAfterMismatches`)는 **목록에 최대 100개**(`AuditReport.MAX_LISTED`)만 담고, 전체 개수는 `walletMismatchCount`·`balanceAfterMismatchCount`에 따로 둡니다. 원장 전체를 메모리에 복사하지 않습니다.
- 합계는 SQL `sum()`을 쓰지 않고 Java에서 `Math.addExact`·`Math.subtractExact`로 누적합니다. 넘치면 잘못된 숫자 대신 그 합계를 비우고 `UNVERIFIABLE`로 보고합니다.
- **DB 오류는 판정이 아니라 Future 실패입니다**(`DatabaseException`, 매니저가 닫혔거나 FAILED면 `IllegalStateException`). DB 오류가 `PASS`나 `MISMATCH`로 보고되는 일은 없습니다.
- **읽기 전용입니다.** 지갑이나 원장을 고치지 않고, 찾은 것을 보고만 합니다.
- **제한:** 원장 중간 행의 `balance_after`는 하나하나 검사하지 않습니다. 지갑마다 가장 최근 행만 현재 잔액과 비교합니다.
- **실행 비용:** 감사는 모든 지갑과 모든 원장 행을 DB 스레드의 작업 하나에서 읽습니다. 그래서 두 테이블을 같은 시점의 상태로 보지만, 데이터가 많으면 그동안 **다른 DB 작업(로그인 기록, 거래)이 뒤에서 기다립니다.** 서버가 한가할 때 실행하세요.

## 검증 범위: 동시 요청(R5), 거래 도중 종료(R7), 커밋 결과 불명확(R8)

아래는 자동 테스트로 확인한 범위입니다. 모두 임시 폴더의 SQLite 파일에서 실행합니다. 실제 Paper 서버에서 확인한 것은 [identity.md의 검증 범위](identity.md#검증-범위)에 따로 있습니다.

**동시 요청(R5, `WalletConcurrencyTest`)**
- 요청 스레드마다 같은 시작 신호를 기다렸다가 동시에 작업을 제출합니다. **실제 DB 작업은 DB 스레드 하나가 순서대로 처리**하므로, 확인한 것은 "동시에 들어온 요청을 직렬로 처리한 결과가 맞다"는 것입니다.
- 같은 UUID에 첫 요청 20개: 지갑 1개, 초기 지급 MINT 1건(`sys:wallet-init:<uuid>`), 20개 중 1개만 지갑을 만들고 19개는 기존 지갑을 받음
- 초기 잔액 0과 양수 모두 확인, 이미 있는 지갑에 대한 동시 요청(추가 지급 없음), 서로 다른 UUID 20명에 대한 동시 요청(1인당 지갑 1개, 지급 1건)
- 같은 UUID에 로그인 참여자 경로와 `WalletService` 지급을 섞은 동시 요청: 초기 지급 1건
- 모든 시나리오 끝에 `LedgerAudit` `PASS`. 테스트 클래스를 20회 반복 실행해 실패 0회
- **실제 로그인 경로(`GameCoreEconomyLoginTest`):** `GameCoreServices.start`로 시작한 서비스의 로그인 처리기에 같은 UUID로 20건을 동시에 넣어도 계정, 지갑, MINT가 각각 1개입니다. 모두 대기열에 들어간 것을 확인한 뒤 DB 스레드를 풀어 줍니다. 미완료 32건일 때 33번째가 바로 거부되는 것도 확인합니다.
- **실제 Minecraft 플레이어의 동시 로그인이나 서버 부하는 시험하지 않았습니다.**

**거래 도중 종료(R7, `WalletShutdownRecoveryTest`)**
- 실제 `WalletService`의 이체와 실제 첫 로그인을 마지막 쓰기 뒤, COMMIT 전에 멈춘 다음 `DatabaseManager.close`의 강제 닫기 경로를 탑니다. 멈춘 작업이 인터럽트를 무시하는 경우와 인터럽트에 반응하는 경우를 모두 봅니다.
- 같은 파일을 다시 열면 거래, 잔액 변경, 계정, 지갑, 지급이 남아 있지 않고 `LedgerAudit` `PASS`입니다. 멈춰 있던 작업을 풀어도 닫힌 연결로는 파일에 닿지 못합니다. 같은 ID로 재시도하면 정확히 한 번 반영됩니다.
- **한계:** JVM이 살아 있는 상태의 강제 닫기입니다. 프로세스 강제 종료나 전원 차단은 시험하지 않으므로, `-wal` 파일에서 복구하는 SQLite의 동작은 여기서 확인되지 않습니다. JDBC 호출 안에 멈춘 작업은 시간 초과 뒤에도 커밋될 수 있으며, 이것은 `DatabaseCloseTest`가 기록한 한계입니다.

**커밋 결과 불명확(R8, `database` 패키지의 `WalletCommitOutcomeTest`)**
- 연결을 감싸는 테스트용 대리 객체로 대상 거래의 COMMIT 하나만 바꿔 두 상황을 만듭니다. **통제된 장애 모사이며, 실제 디스크 오류나 전원 차단을 시험한 것은 아닙니다.**
  - **A:** COMMIT을 실제로 실행한 뒤 오류를 보고합니다. 거래는 파일에 남아 있습니다.
  - **B(모사):** COMMIT 대신 ROLLBACK을 실행한 뒤 오류를 보고합니다. SQLite가 트랜잭션을 스스로 롤백한 경우를 흉내 낸 것이고, 거래는 파일에 없습니다.
- 두 상황 모두 SQLite에 열린 트랜잭션이 없어서 매니저가 둘을 구별할 수 없습니다. 거래 Future는 `CommitOutcomeUnknownException`(원인 체인)으로 실패하고, 매니저는 FAILED가 되어 이후 요청을 거부합니다.
- 같은 파일을 새 매니저로 다시 열고(재시작) **원래 Transaction ID로** 확인합니다.
  - A: `findTransaction(id)`에 거래가 있고, 같은 요청을 다시 보내면 `AlreadyApplied`
  - B: `findTransaction(id)`가 비어 있고, 같은 요청을 다시 보내면 `Applied`, 한 번 더 보내면 `AlreadyApplied`
- 지갑이 없는 두 플레이어 사이의 첫 이체(초기 잔액 양수)에서도 확인했습니다. 지갑 2개, 초기 지급 2건, TRANSFER 1건이 한 트랜잭션이라 A에서는 모두 있고 B에서는 모두 없으며, 재시도 후에는 각각 정확히 한 번씩 있습니다.
- 모든 시나리오 끝에 `LedgerAudit` `PASS`. 재시도 절차(새 ID를 만들지 않음)는 위 "현재 상태와 배포 주의" 절을 따릅니다.
