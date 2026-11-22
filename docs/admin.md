# 관리자 도구 (GDD 6.2)

베타 테스트를 운영하는 관리자용 명령입니다. 명령은 `/gcadmin` 하나이고, 권한은 `gamecore.admin`(기본값 OP)입니다. 콘솔에서도 쓸 수 있습니다.

## 명령

| 명령 | 하는 일 |
|---|---|
| `/gcadmin status` | DB 스키마 버전, DB 상태, TPS(1분·5분·15분), 접속자 수, 자동매입 상태 |
| `/gcadmin autosell stop` | **긴급 자동매입 중단.** Auto-Sell Terminal이 새 판매를 시작하지 않음 |
| `/gcadmin autosell resume` | 자동매입 재개. 다음 판매 주기부터 다시 판매 |
| `/gcadmin autosell [status]` | 지금 상태 |
| `/gcadmin wallet grant <플레이어> <금액>` | 테스터 지갑에 지급(MINT) |
| `/gcadmin wallet take <플레이어> <금액>` | 테스터 지갑에서 회수(SINK). 잔액보다 많으면 거절 |
| `/gcadmin wallet reset <플레이어>` | 잔액 전부 회수(SINK)해 0으로 |
| `/gcadmin tx <거래 ID>` | 원장 항목 하나(유형, 금액, 사유, 보낸·받은 지갑, 시각) |
| `/gcadmin log [개수]` | 최근 관리자 이벤트(기본 10개, 최대 50개) |

- 금액은 coin 단위, 소수점 둘째 자리까지입니다(`100`, `12.50`).
- 플레이어는 이 서버에 접속한 적이 있어야 합니다(오프라인이어도 됨). 지갑은 첫 접속 때 만들어집니다.
- `tx`는 `sys:`로 시작하는 시스템 거래 ID(초기 지급)는 조회하지 않습니다.

## 실제 경제와 구분 (GDD 6.2)

GDD는 관리자가 테스트를 위해 넣은 돈을 실제 경제 거래와 구분해 기록하라고 요구합니다.

- **원장:** 거래 ID는 `admin:<UUID>`, 사유는 `admin.grant`·`admin.take`·`admin.reset`입니다. 플레이어 판매(`market.sell`, `terminal.sell`)나 Claim 결제와 섞이지 않습니다.
- **관리자 이벤트 로그:** 테이블 `admin_events`(마이그레이션 V7)에 누가(UUID, 콘솔은 비움), 무엇을(`wallet.grant`, `wallet.take`, `wallet.reset`, `autosell.stop`, `autosell.resume`), 내용, 시각을 남깁니다. 트리거로 수정·삭제를 막는 추가 전용 테이블입니다. 서버 로그에도 한 줄씩 남깁니다.
- 지갑 변경이 거절되면(잔액 부족, 지갑 없음) 이벤트를 남기지 않습니다.

## 긴급 자동매입 중단

- 중단하는 즉시 적용되고, `admin_events`의 마지막 `autosell.stop`/`autosell.resume`이 상태입니다. 그래서 **재시작해도 중단 상태가 유지**되며, 시작 로그에 경고가 남습니다.
- 이미 예약된 판매(GC-308)는 끝까지 처리합니다. 재고가 잠긴 채 남지 않게 하기 위해서입니다. 새 판매만 시작하지 않습니다.
- 수동 `/sell`은 막지 않습니다(GDD의 "자동매입" 중단).
- 이벤트 저장에 실패하면 관리자에게 실패를 알립니다. 이 경우 지금은 중단돼 있지만 재시작하면 이전 상태로 돌아갑니다.

## 아직 없는 것 (GDD 6.2 나머지)

| 항목 | 상태 |
|---|---|
| 시장 원본 판매량·가격 수식 입력값 확인 | 후속 |
| 자동판매 터미널 소유·수령·상태·입력재고 확인(관리자용) | 후속. 지금은 `/terminal info`로 서 있는 터미널을 볼 수 있음 |
| 명시적 로그를 남기는 Claim 생성·만료 시간 테스트 | `/claim admin create`는 있음. 만료 시각 조작은 후속 |
| 물리 청크 상태와 AFK 소유자 접속 기록 | 후속 |

## 테스트

- **JUnit:** `AdminAuditTest`(기록·순서·재시작 유지·수정 거부), `AdminCommandTest`(거래 ID 형식, 사유, 거절 메시지, 스위치)
- **실제 서버:** Paper 26.3에서 아래 10개 시나리오를 모두 통과했습니다.

| # | 시나리오 | 기대 결과 | 결과 |
|---|---|---|---|
| 1 | 서버 시작 | V7 `admin_events` 적용, 오류 없음 | ✅ |
| 2 | `/gcadmin status` | 스키마 7, DB ok, TPS, 접속자, Auto-sell running | ✅ |
| 3 | `/gcadmin wallet grant <나> 100` → `/balance` | 100 coin 증가, `/gcadmin log`에 `wallet.grant` | ✅ |
| 4 | `/gcadmin wallet take <나> 30`, 잔액보다 많이 take | 30 감소 / 거절 메시지, 잔액 그대로 | ✅ |
| 5 | `/gcadmin wallet reset <나>` | 잔액 0, `wallet.reset` 기록 | ✅ |
| 6 | 3번 응답의 거래 ID로 `/gcadmin tx admin:…` | 유형 MINT, 사유 `admin.grant` | ✅ |
| 7 | 터미널에 철을 넣고 `/gcadmin autosell stop` → 60초 이상 대기 | 판매되지 않음 | ✅ |
| 8 | 7번 상태로 서버 재시작 → `/gcadmin status` | 여전히 STOPPED, 시작 로그 경고 | ✅ |
| 9 | `/gcadmin autosell resume` → 다음 주기 | 판매됨 | ✅ |
| 10 | 일반 플레이어(OP 아님)로 `/gcadmin` | 명령이 보이지 않음 | ✅ |
