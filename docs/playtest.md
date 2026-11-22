# 플레이테스트 지표 (GDD 9.5)

`playtest` 패키지의 문서입니다. 베타 플레이테스트에서 **각 플레이어가 처음 접속한 뒤 플레이 루프의 각 단계에 처음 도달하기까지 걸린 시간**을 기록하고 보여 줍니다(GDD 9.5 "첫 Claim 생성까지 소요시간, T1 Bone Meal 최초 제작 시간, 첫 AutoSell 성공시간").

## 단계

모든 시간은 그 플레이어의 첫 접속(`players.first_seen_at`)부터 잽니다. 단계마다 **가장 이른 한 번**만 셉니다.

| 단계 | 표시 | 어디서 읽나 |
|---|---|---|
| 첫 Claim | `claim` | `claims`에서 소유자로 가장 이른 `created_at` (구매·스타터·관리자 생성 모두) |
| 첫 Condensed Bone Meal 제작 | `condensed bone meal` | 기록 (`playtest_milestones`) |
| 첫 Auto-Sell Terminal 제작 | `terminal crafted` | 기록 |
| 첫 터미널 설치 | `terminal placed` | 기록 |
| 첫 `/sell` 수입 | `/sell` | 원장에서 받는 사람, reason `market.sell` |
| 첫 자동 판매 수입 | `auto-sale` | 원장에서 받는 사람(Payout Recipient), reason `terminal.sell` |
| 첫 Claim 갱신 | `renewal` | 원장에서 내는 사람, reason `claim.renewal` |

- 다른 테이블에 이미 있는 단계는 따로 저장하지 않고 보고서를 만들 때 읽습니다.
- 기록하는 세 단계는 `PlaytestListener`가 MONITOR 단계에서 취소되지 않은 제작(`CraftItemEvent`)과 설치(`BlockPlaceEvent`)만 봅니다. **정상 커스텀 아이템**(`Valid`)만 셉니다. 위조·구버전 아이템은 세지 않습니다.
- 관리자 지급(`admin.*`)은 어떤 단계에도 들어가지 않습니다.
- 자동 판매는 등록 소유자가 아니라 **돈을 받은 사람** 기준입니다.

## `playtest_milestones` 테이블 (V8)

| 열 | 내용 |
|---|---|
| `player_uuid` | 플레이어 (`players` 참조) |
| `milestone` | `condensed_bone_meal`, `terminal_crafted`, `terminal_placed` |
| `reached_at` | 처음 도달한 UTC epoch 밀리초 |

기본 키가 (플레이어, 단계)이고 `INSERT OR IGNORE`라서 처음 시각만 남습니다. 서버가 실행되는 동안 같은 플레이어·단계는 한 번만 DB에 씁니다. 쓰기에 실패하면 경고 로그만 남기고 다음에 다시 시도합니다. 게임 동작에는 영향이 없습니다.

## 명령어

OP(`gamecore.admin`) 전용입니다.

- `/playtest report`: 첫 접속 순으로 최대 15명을 채팅에 보여 줍니다. 예: `Alice joined 11-21 22:13 UTC: claim +4m condensed bone meal +38m ... renewal -`. 도달하지 않은 단계는 `-`입니다.
- `/playtest csv`: 모든 플레이어를 `plugins/GameCore/playtest/report-<UTC 시각>.csv`에 저장합니다. 열은 `player_uuid`, `name`, `first_join_utc`(ISO-8601), 그리고 단계마다 `<단계>_min`(첫 접속 후 분, 내림, 미도달은 빈칸)입니다. 이름은 따옴표로 감싸고, `=`·`+`·`-`·`@`로 시작하면 앞에 `'`를 붙여 스프레드시트가 수식으로 읽지 않게 합니다.

DB 읽기는 DB 스레드, 파일 쓰기는 비동기 작업에서 하고, 답은 메인 스레드에서 보냅니다.

## 한계

- 첫 접속은 GameCore가 계정을 처음 기록한 시각입니다. 이 기능 전부터 있던 계정도 그 시각부터 잽니다.
- 이 기능 전에 한 제작·설치는 기록이 없습니다(Claim·판매·갱신은 기존 데이터로 나옵니다).
- 테스트용 아이템 지급으로 단계를 건너뛰면 그 시간이 짧게 나옵니다. QA 세션 데이터는 따로 구분해 해석해야 합니다.

## 테스트

- `PlaytestLogTest`(실제 SQLite): 처음 시각 유지, 다른 테이블에서 가장 이른 행 사용, 관리자 지급 제외, 아무 단계도 없는 플레이어도 첫 접속 순으로 표시, 재시작 후 유지
- `PlaytestReportFormatTest`: 경과 시간 표기, CSV 열과 분 단위, 따옴표·수식 방지, 채팅 줄과 15명 제한
- 실제 Paper 서버에서는 아직 확인하지 않았습니다.
