# 게임 머니: 지갑과 거래 원장 (GC-201)

GameCore의 게임 머니는 플레이어 지갑(`wallets`)과 바꿀 수 없는 거래 원장(`ledger_entries`)으로 관리합니다. 모든 잔액 변경은 `WalletService`를 거치며, 지갑 갱신과 원장 기록이 한 트랜잭션에서 함께 이루어집니다.

> **작성 중.** 지금은 공통 타입과 계약(PR0)만 있습니다. 스키마, 서비스, 로그인 연동, 감사는 이후 PR에서 채웁니다. 각 절에 담당 PR을 표시했습니다.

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

## 스키마와 마이그레이션 (PR1에서 작성)

## WalletService 사용법 (PR2에서 작성)

## 지갑 생성과 초기 지급 (PR1·PR3에서 작성)

- 초기 잔액 설정 `economy.starting-balance-minor`, 기본값 0
- 0이면 지갑만 만들고 원장은 기록하지 않음. 설정 변경은 기존 지갑에 소급하지 않음
- `players`에 계정이 있는 UUID에만 지갑을 만듦

## 정합성 감사 (PR3에서 작성)

- `LedgerAudit` API와 테스트만 있습니다. 운영용 명령은 GC-201 범위 밖입니다.
