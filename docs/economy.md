# 게임 머니: 지갑과 거래 원장 (GC-201)

GameCore의 게임 머니는 플레이어 지갑(`wallets`)과 바꿀 수 없는 거래 원장(`ledger_entries`)으로 관리합니다. 모든 잔액 변경은 `WalletService`를 거치며, 지갑 갱신과 원장 기록이 한 트랜잭션에서 함께 이루어집니다.

> **작성 중.** 지금은 공통 타입과 계약(PR0), 스키마와 Repository(PR1)까지 있습니다. 서비스, 로그인 연동, 감사는 이후 PR에서 채웁니다. 각 절에 담당 PR을 표시했습니다.

## 현재 상태와 배포 주의 (PR1 기준)

- **들어 있는 것:** 공통 타입(PR0), V2 마이그레이션의 테이블 3개와 패키지 내부 Repository(PR1)
- **아직 없는 것:** `WalletService`(지급, 차감, 이체), 지갑 생성과 초기 지급(`WalletProvisioner`), 로그인 연동, 시작 시 유형 일치 검사 연결, 감사. 그래서 서버에서 지갑이나 원장 행이 만들어지는 경로는 아직 없습니다.
- **⚠️ PR1이 병합된 뒤 서버를 시작하면 V2가 자동으로 적용됩니다.** `Migrations.all()`에 V2가 들어 있어서, GameCore가 시작하면서 마이그레이션을 실행할 때 `ledger_entry_types`, `wallets`, `ledger_entries`를 만듭니다. 로그에 `Database ready at schema version 2`가 남습니다.
  - **스키마 변경은 되돌릴 수 없습니다.** 마이그레이션은 앞으로만 진행하고, V2가 적용된 DB를 이전 버전 GameCore로 열면 시작을 거부합니다.
  - **배포 전에 DB를 백업하세요.** 서버를 정상 종료한 뒤 `plugins/GameCore/`의 `.db` 파일과, 있다면 `-wal`·`-shm` 파일까지 함께 복사합니다([README](../README.md)의 백업 절차와 같음).
- **기존 DB:** V1(`players`)까지 적용된 DB는 V2만 추가로 적용됩니다. **기존 `players` 데이터는 그대로 유지**되고, 지갑은 미리 만들지 않습니다. V2가 중간에 실패하면 전부 롤백되어 V1 상태로 남고, 원인을 해결한 뒤 다음 시작 때 다시 적용됩니다.

## 화폐 단위와 상한

- 금액은 `Money`이고 **최소 단위(minor)의 정수**로 저장합니다. **1 coin = 100 minor**(소수 둘째 자리)입니다. `float`·`double`은 쓰지 않습니다.
- 금액과 지갑 잔액은 **0 ~ 10^15 minor**(10조 coin)입니다. 이 범위를 벗어나는 `Money`는 만들 수 없습니다.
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

**새 거래 유형 추가:** 새 마이그레이션에서 `INSERT INTO ledger_entry_types …` 한 줄로 추가합니다. 테이블을 다시 만들 필요가 없습니다. 같은 PR에 `LedgerEntryType` 상수, 서비스 메서드, 감사 규칙 검토, 테스트를 함께 넣습니다(위 "거래 유형" 절). 시작할 때는 `LedgerTypeCheck`가 Java 유형이 모두 DB에 같은 형태로 있는지 확인하고, 아니면 시작을 중단합니다. DB에만 있는 유형은 경고만 남깁니다(이 검사를 시작 과정에 연결하는 것은 PR3).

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

## WalletService 사용법 (PR2에서 작성)

## 지갑 생성과 초기 지급 (PR1·PR3에서 작성)

- 초기 잔액 설정 `economy.starting-balance-minor`, 기본값 0
- 0이면 지갑만 만들고 원장은 기록하지 않음. 설정 변경은 기존 지갑에 소급하지 않음
- `players`에 계정이 있는 UUID에만 지갑을 만듦

## 정합성 감사 (PR3에서 작성)

- `LedgerAudit` API와 테스트만 있습니다. 운영용 명령은 GC-201 범위 밖입니다.
