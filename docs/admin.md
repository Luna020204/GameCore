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
| `/gcadmin market` | 자원별 24시간 판매량 V, 가격 곡선 입력값(T·B·L·H), 지금 가격 |
| `/gcadmin terminal` | 바라보는 터미널(6칸 이내)의 ID, 위치, 설치 시각, 등록 소유자(접속 여부), 수령자, 일시 중지, 예약 판매, 소속 Claim(활성·만료), 마지막 판매, 재고 |
| `/gcadmin claim expire-in <초>` | **테스트용.** 서 있는 활성 Claim의 만료 시각을 지금부터 `<초>` 뒤로 옮김(1초~30일) |
| `/gcadmin log [개수]` | 최근 관리자 이벤트(기본 10개, 최대 50개) |

- 금액은 달러 단위, 소수점 둘째 자리까지이고 `$`와 쉼표 없이 칩니다(`100`, `12.50`). 결과 메시지는 `$1,250`, `$12.50` 형식으로 보여 줍니다. `/gcadmin log`의 감사 기록은 기존 기록과 같은 `1250.00` 형식으로 남깁니다.
- 플레이어는 이 서버에 접속한 적이 있어야 합니다(오프라인이어도 됨). 지갑은 첫 접속 때 만들어집니다.
- `tx`는 `sys:`로 시작하는 시스템 거래 ID(초기 지급)는 조회하지 않습니다.

## 실제 경제와 구분 (GDD 6.2)

GDD는 관리자가 테스트를 위해 넣은 돈을 실제 경제 거래와 구분해 기록하라고 요구합니다.

- **원장:** 거래 ID는 `admin:<UUID>`, 사유는 `admin.grant`·`admin.take`·`admin.reset`입니다. 플레이어 판매(`market.sell`, `terminal.sell`)나 Claim 결제와 섞이지 않습니다.
- **관리자 이벤트 로그:** 테이블 `admin_events`(마이그레이션 V7)에 누가(UUID, 콘솔은 비움), 무엇을(`wallet.grant`, `wallet.take`, `wallet.reset`, `autosell.stop`, `autosell.resume`, `claim.expiry`), 내용, 시각을 남깁니다. 트리거로 수정·삭제를 막는 추가 전용 테이블입니다. 서버 로그에도 한 줄씩 남깁니다.
- 지갑 변경이 거절되면(잔액 부족, 지갑 없음) 이벤트를 남기지 않습니다.

## 긴급 자동매입 중단

- 중단하는 즉시 적용되고, `admin_events`의 마지막 `autosell.stop`/`autosell.resume`이 상태입니다. 그래서 **재시작해도 중단 상태가 유지**되며, 시작 로그에 경고가 남습니다.
- 이미 예약된 판매(GC-308)는 끝까지 처리합니다. 재고가 잠긴 채 남지 않게 하기 위해서입니다. 새 판매만 시작하지 않습니다.
- 수동 `/sell`은 막지 않습니다(GDD의 "자동매입" 중단).
- 이벤트 저장에 실패하면 관리자에게 실패를 알립니다. 이 경우 지금은 중단돼 있지만 재시작하면 이전 상태로 돌아갑니다.

## 시장·터미널 확인

- `market`의 가격은 원본 1개당 달러입니다(소수 넷째 자리까지, 예: `$1.50`, `$0.0123`, `$250`). 설정 파일 `market.resources`의 값(minor 단위)을 100으로 나눈 값입니다. V는 `/sell`과 터미널이 실제로 판 원본 환산 수량의 최근 24시간 합계이고, 화면 표시용이라 시장을 바꾸지 않습니다. 플레이어용 `/market`에는 V와 곡선을 보이지 않습니다(GDD 3.3).
- `terminal`은 읽기만 합니다. 손상된 터미널은 손상 이유를 보여 줍니다.

## Claim 만료 시험 (GDD 9.1 "가속 만료")

- `claim expire-in <초>`는 서 있는 **활성** Claim의 만료 시각을 지금부터 `<초>` 뒤로 옮깁니다. 앞당기거나 늦출 수 있지만, 과거로는 옮길 수 없습니다.
- 그 뒤에는 실제 Claim과 똑같이 동작합니다. 24시간 전 경고, 만료 순간 보호 해제, 만료 후 30분 재Claim 잠금(이전 소유자 포함), 소속 터미널 판매 중지가 모두 새 시각을 따릅니다.
- 요금은 받지도 돌려주지도 않습니다. `admin_events`에 `claim.expiry`(Claim ID, 소유자, 이전·새 만료 시각)로 남기고 서버 로그에 경고를 남깁니다. **실제 플레이어의 Claim에는 쓰지 마세요.**

## 아직 없는 것 (GDD 6.2 나머지)

| 항목 | 상태 |
|---|---|
| 물리 청크 상태와 AFK 소유자 접속 기록 | 후속 |
| 시장 판매 수식 입력값을 관리자가 바꾸는 기능 | 범위 밖(설정 파일 수정 후 재시작) |

## 테스트

- **JUnit:** `AdminAuditTest`(기록·순서·재시작 유지·수정 거부), `AdminCommandTest`(거래 ID 형식, 사유, 거절 메시지, 스위치, 가격 표시), `ClaimExpiryTest`(관리자 만료 이동 뒤 보호 해제와 잠금, 과거 시각·비활성 Claim 거부)
- **실제 서버:** Paper 26.3에서 1~10번은 MS-87 때 통과로 기록했지만, 2026-11-22 봇 테스트(Mineflayer, 로컬 테스트 서버)에서 3번 `wallet grant`·`take`가 지갑은 바꾼 뒤 "That did not work"로 끝나고 `admin_events`에 기록되지 않는 버그가 드러났습니다(DB 스레드에서 감사 기록을 다시 제출함, MS-102). 13번 `claim expire-in`도 같은 원인이었습니다. 고친 뒤 같은 봇 테스트에서 3번과 11~15번이 모두 통과했습니다.

| # | 시나리오 | 기대 결과 | 결과 |
|---|---|---|---|
| 1 | 서버 시작 | V7 `admin_events` 적용, 오류 없음 | ✅ |
| 2 | `/gcadmin status` | 스키마 7, DB ok, TPS, 접속자, Auto-sell running | ✅ |
| 3 | `/gcadmin wallet grant <나> 100` → `/balance` | 100 coin 증가, `/gcadmin log`에 `wallet.grant` | ✅ (MS-102 수정 후, 봇) |
| 4 | `/gcadmin wallet take <나> 30`, 잔액보다 많이 take | 30 감소 / 거절 메시지, 잔액 그대로 | ✅ |
| 5 | `/gcadmin wallet reset <나>` | 잔액 0, `wallet.reset` 기록 | ✅ |
| 6 | 3번 응답의 거래 ID로 `/gcadmin tx admin:…` | 유형 MINT, 사유 `admin.grant` | ✅ |
| 7 | 터미널에 철을 넣고 `/gcadmin autosell stop` → 60초 이상 대기 | 판매되지 않음 | ✅ |
| 8 | 7번 상태로 서버 재시작 → `/gcadmin status` | 여전히 STOPPED, 시작 로그 경고 | ✅ |
| 9 | `/gcadmin autosell resume` → 다음 주기 | 판매됨 | ✅ |
| 10 | 일반 플레이어(OP 아님)로 `/gcadmin` | 명령이 보이지 않음 | ✅ |
| 11 | `/gcadmin market` | iron·gold·bone_meal의 V, T·B·L·H, 지금 가격. `/sell` 후 다시 보면 V 증가·가격 하락 | ✅ (봇: V 0 → 64) |
| 12 | 재고를 넣은 터미널을 보며 `/gcadmin terminal` | 소유자(online), 수령자, 재고 목록, Claim 상태 | ✅ (봇) |
| 13 | 내 Claim 안에서 `/gcadmin claim expire-in 120` | 응답과 `/gcadmin log`에 `claim.expiry`, 24시간 이내라 만료 경고 | ✅ (봇) |
| 14 | 13번 후 2분 대기 | 보호 해제(다른 계정이 블록 부술 수 있음), 30분 재Claim 잠금 | ✅ (봇) |
| 15 | Claim 밖에서 `/gcadmin claim expire-in 60` | "not standing in an active claim" | ✅ (봇) |
