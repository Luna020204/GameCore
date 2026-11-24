# 오른쪽 사이드바 (MS-108)

접속한 플레이어 화면 오른쪽에 GameCore 전용 스코어보드 사이드바를 보여 줍니다.

```
SLABBYTE

Balance: $1,250
Claims: 2

SURVIVAL SMP
```

## 동작

- **잔액:** `WalletService.wallet(UUID)`로 읽습니다. `/balance`가 쓰는 것과 같은 조회이고, 지갑을 만들거나 초기 지급을 하지 않습니다. 금액 표기도 `/balance`와 같은 `Money.display()`(`$1,250`)입니다.
- **Claim 수:** 메모리의 `ClaimIndex.ofOwner(UUID)`에서 지금 활성인(생성됨, 아직 만료 전) Claim만 셉니다. DB를 읽지 않습니다. 플레이어가 소유한 Claim만 세고, Manager·Member로 참여한 Claim은 세지 않습니다.
- **`-` 표시:** 지갑이 없을 때, DB 조회가 실패했을 때, 접속 직후 첫 조회가 끝나기 전. 조회가 실패하면 예전 값을 남기지 않고 `-`로 바꿉니다. 실패는 로그인 한 번에 한 번(성공 뒤 다시 실패하면 다시 한 번) WARNING으로 남습니다.
- **갱신:** 접속할 때 한 번, 그 뒤 `sidebar.refresh-seconds`(기본 4초)마다. 플레이어마다 DB 조회는 한 번에 하나만 돌고, 이전 조회가 끝나지 않았으면 그 주기는 건너뜁니다. 그래서 DB가 느려도 대기열에 쌓이는 사이드바 작업은 접속자 수를 넘지 않습니다.
- **스레드:** DB 조회는 GameCore DB 스레드에서, 결과 반영과 모든 스코어보드 호출은 메인 스레드에서 합니다. 값이 바뀐 줄만 다시 보냅니다.
- **로그인 세션:** 조회 결과는 그 조회를 시작한 로그인에만 반영됩니다. 나갔다가 다시 들어오면 이전 조회 결과는 버립니다. 플레이어 객체는 저장하지 않고 UUID만 씁니다. 나갈 때 그 플레이어의 사이드바 정보를 모두 지웁니다.
- **종료:** 플러그인이 꺼질 때 사이드바를 보고 있는 플레이어에게 서버 기본(main) 스코어보드를 돌려줍니다.
- `/balance`와 경제 거래 코드는 바꾸지 않았습니다. `ClaimExpiryNotifier.timeLeft`만 사이드바가 같은 시간 표기를 쓰도록 `public`이 되었습니다.

## 설정 (`config.yml`의 `sidebar`)

| 키 | 기본값 | 범위 | 뜻 |
|---|---|---|---|
| `sidebar.enabled` | `true` | true/false | 사이드바 사용 여부 |
| `sidebar.refresh-seconds` | `4` | 정수 1~60 | 갱신 간격 |
| `sidebar.title` | `<gold><bold>SLABBYTE` | MiniMessage | 제목 |
| `sidebar.footer` | `<gray>SURVIVAL SMP` | MiniMessage, `""`이면 숨김 | 맨 아래 줄 |
| `sidebar.show.balance` | `true` | true/false | `Balance` 줄 |
| `sidebar.show.claims` | `true` | true/false | `Claims` 줄 |
| `sidebar.show.claim-expiry` | `false` | true/false | `Expires` 줄: 가장 먼저 만료되는 활성 Claim까지 남은 시간(예: `5 hours`), 없으면 `-` |

값의 형식이 틀리거나 범위를 벗어나면 다른 설정과 같이 GameCore가 시작하지 않고 키 이름을 로그에 남깁니다. 설정은 재시작해야 적용됩니다.

**주의: 사이드바 설정 하나가 틀려도 경제·Claim을 포함한 GameCore 전체가 꺼집니다.** 지금 GameCore의 모든 설정(`market`, `home`, `rtp`, `performance` 등)이 같은 방식(잘못된 값이면 시작하지 않음)이라 그에 맞췄습니다. 격리 서버에서 `refresh-seconds: 0`으로 확인한 로그: `GameCore failed to start and will be disabled ... sidebar.refresh-seconds must be between 1 and 60, got: 0`. 사이드바만 끄고 경고하도록 바꾸려면 이 정책의 예외가 되므로 따로 결정이 필요합니다.

**PR #65(MS-109 Anti-Xray)와의 병합:** 두 브랜치 모두 `config.yml` 끝(`home:` 다음)에 새 절을 붙여서 텍스트 충돌이 납니다. 병합할 때는 `preflight:`(MS-109)와 `sidebar:`(MS-108) **두 절을 모두 남겨야** 합니다. 어느 한쪽이 빠지면 그 기능은 기본값으로 동작하지만, 설정 파일에서 바꿀 수 있다는 안내가 사라집니다.

## 다른 플러그인 스코어보드와의 관계

Minecraft는 플레이어마다 스코어보드를 하나만 보여 줍니다. 사이드바를 따로 보여 주려면 플레이어에게 새 스코어보드를 주어야 해서 아래 영향이 있습니다.

- **다른 플러그인이 먼저 스코어보드를 준 경우:** 접속할 때 플레이어의 스코어보드가 서버 기본(main)이 아니면 GameCore는 사이드바를 만들지 않습니다(로그에 한 번 INFO). 그 플러그인의 화면을 덮지 않습니다.
- **다른 플러그인이 나중에 스코어보드를 바꾼 경우:** 다음 갱신 때 GameCore의 스코어보드가 아니면 그 로그인 동안 사이드바를 그만 갱신합니다. 되찾아 오지 않습니다.
- **main 스코어보드의 팀·목록 점수:** 사이드바를 보는 플레이어는 main 스코어보드 대신 GameCore 스코어보드를 보므로, `/team`이나 다른 플러그인이 main 스코어보드에 만든 팀 색·이름표 숨김·탭 목록 점수가 그 플레이어 화면에는 보이지 않습니다. 지금 GameCore와 이 저장소의 테스트 서버에는 main 스코어보드를 쓰는 기능이 없습니다. 운영 서버에 TAB, 이름표, 팀 플러그인이 있다면 적용 전에 확인해야 하고, 충돌하면 `sidebar.enabled: false`로 끌 수 있습니다.
- **TAB 같은 패킷 기반 플러그인:** 이런 플러그인은 Bukkit 스코어보드 대신 패킷을 직접 보내는 경우가 많아서, GameCore가 "다른 플러그인의 스코어보드"로 알아보지 못합니다. 사이드바 표시 자리를 서로 차지하거나, GameCore가 스코어보드를 바꾸는 순간 그 플러그인이 보낸 팀·이름표 정보가 클라이언트에서 지워질 수 있습니다. 실제로는 확인하지 않았습니다. 운영 서버에 그런 플러그인이 있으면 격리 서버에서 같이 시험하거나 `sidebar.enabled: false`로 둡니다.
- **종료 때 정리:** 플러그인이 꺼질 때는 지금 GameCore 스코어보드를 보고 있는 플레이어만 main 스코어보드로 돌려놓습니다. 다른 플러그인이 바꾼 스코어보드는 건드리지 않습니다.
- GrimAC(MS-110)는 스코어보드를 쓰지 않습니다.

## Jira MS-108과의 차이

- Jira에는 "가장 가까운 만료 시각"이 있지만 이번 요청의 디자인(제목, Balance, Claims, 하단 문구)에는 없습니다. `sidebar.show.claim-expiry`로 구현해 두었고 기본값은 꺼짐입니다. 기본으로 켤지는 결정이 필요합니다.
- Jira에는 제목·하단 문구가 없습니다(이번 요청에서 추가).

## 격리 서버 시험 계획 (모두 NOT TESTED)

새 폴더(예: `GameCore-paper-it-sidebar`)에 Paper 26.3-205, 이 브랜치로 빌드한 GameCore만 넣고, 기존 서버와 겹치지 않는 포트, `server-ip=127.0.0.1`을 씁니다. 기존 월드·DB·플레이어 데이터는 복사하지 않습니다. 플레이어 A(OP), B(일반) 두 계정을 씁니다.

| # | 시나리오 | 절차 | 기대 결과 |
|---|---|---|---|
| 1 | 첫 접속 | A가 처음 접속 | 오른쪽에 SLABBYTE / Balance / Claims / SURVIVAL SMP, 점수 숫자 없음. 4초 안에 Balance가 `$0`(기본 초기 지급 0) |
| 2 | 잔액 변경 반영 | `/gcadmin wallet grant A 100` | 4초 안에 Balance가 `$100`, `/balance`와 같은 값 |
| 3 | 판매 반영 | 가격 설정 뒤 `/sell hand` | 4초 안에 늘어난 잔액 |
| 4 | Claim 수 | Starter Voucher로 Claim 생성, `/claim admin create A 1` | Claims가 1, 2로 늘어남. B의 Claim에 A가 member여도 A의 수는 그대로 |
| 5 | Claim 만료 | `/gcadmin claim expire-in 10` 뒤 대기 | 만료 후 다음 갱신에 Claims가 줄어듦 |
| 6 | 지갑 없음 | 콘솔에서 지갑 행이 없는 계정을 만들 수 없으므로, DB 사본에서 지갑을 지운 별도 시험 서버로 확인 | Balance `-`, 지갑이 새로 생기지 않음 |
| 7 | DB 오류 | 서버 실행 중 DB 파일 잠금 등으로 조회 실패를 유도(가능할 때만) | Balance `-`, WARNING 한 번 |
| 8 | 재접속 | 나갔다가 바로 다시 접속 | 사이드바 다시 보임, 이전 값 섞이지 않음 |
| 9 | 끄기 | `sidebar.enabled: false` 후 재시작 | 사이드바 없음, 로그에 꺼짐 INFO |
| 10 | 표시 항목 | `show.balance: false`, `show.claim-expiry: true`, `footer: ""` | Balance 줄 없음, Expires 줄 있음, 하단 문구 없음 |
| 11 | 갱신 주기 | `refresh-seconds: 1`과 `60` | 변경 반영 간격이 바뀜. `0`이나 `61`이면 GameCore가 시작하지 않고 키 이름을 로그에 남김 |
| 12 | 부하 | 두 계정으로 접속해 `/gcperf`, `spark tps` | 사이드바 전후 틱 시간 차이가 없음 |
| 13 | 다른 스코어보드 | `/scoreboard objectives setdisplay sidebar`로 main 스코어보드에 목표를 표시 | 사이드바를 보는 플레이어에게는 main 표시가 안 보임(위 "main 스코어보드" 항목), 다른 플레이어에게는 보임 |
| 14 | 플러그인 종료 | 서버 `stop` | 오류 없이 종료 |
