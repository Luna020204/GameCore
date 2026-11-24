# 서버 브랜드와 화폐

## 브랜드

| 항목 | 값 |
|---|---|
| 서버 이름 | SlabByte |
| 대표 표기 | SLABBYTE |
| 서버 유형 | Minecraft Survival SMP |
| 태그라인 | SURVIVAL · ECONOMY · AUTOMATION |
| 일반 게임머니 | Dollar (`$`) |
| 프리미엄 화폐 | Bits (단수 bit, 복수 bits). 아직 구현하지 않음 |
| 스폰 월드 키 후보 | `slabbyte:spawn` |

GameCore에서 브랜드가 보이는 곳:

- **채팅 환영 (`welcome`):** **처음 접속한 플레이어에게만**, 본인 채팅에만, 테두리·`WELCOME TO SLABBYTE`·`SURVIVAL • ECONOMY • AUTOMATION`·`Your adventure begins here!`·클릭하면 실행되는 `/guide` 6줄이 약 2초에 걸쳐 한 줄씩 나타나고 채팅 기록에 그대로 남습니다. 색은 Cyan `#2EE6FF`, Mint `#5CFFB5`, Gold `#FFC94A`와 RGB 그라데이션입니다. 제목(Title), ActionBar, 파티클, 사운드는 쓰지 않습니다.
  - 서버가 보낸 채팅은 수정하거나 지울 수 없습니다(Paper는 서명된 플레이어 채팅만 삭제 가능). 그래서 색이 흐르는 효과 대신 줄 단위로 나타나는 방식이고, 각 줄은 한 번만 보냅니다. 채팅을 빈 줄로 밀어내는 방식은 다른 대화 기록을 지우므로 쓰지 않습니다.
  - 처음 접속인지는 Paper의 `Player#hasPlayedBefore()`로 판단합니다. 월드에 그 플레이어의 저장 데이터(`playerdata`)가 없을 때만 처음 접속이고, 데이터는 접속을 끊을 때 저장됩니다. 그래서 이 기능 이전부터 플레이한 사람, 재접속한 사람, 환영 도중 나갔다 다시 들어온 사람은 자동 재생되지 않습니다. GameCore DB에는 아무것도 저장하지 않습니다. 보상은 없습니다.
  - 접속 종료 시 남은 줄은 보내지 않습니다. `welcome.enabled: false`로 끌 수 있고, 켜져 있으면 아래 첫 접속 안내는 보내지 않습니다(중복 방지). `welcome.line-interval-ticks`(기본 8, 1~20)로 줄 간격을 바꿉니다. 운영자는 `/gcwelcome`으로 미리 봅니다.
- **첫 접속 안내:** 채팅 환영이 꺼져 있을 때만, `server-name`(기본 `SlabByte`) → `Welcome to SlabByte! Type /guide ...`.
- **사이드바 제목:** `sidebar.title`(기본 `<gold><bold>SLABBYTE`). 맨 아래 줄은 `SURVIVAL SMP` 그대로이고, 태그라인은 사이드바에 넣지 않습니다.
- **`/guide` 개요:** 제목 옆에 태그라인 `SURVIVAL · ECONOMY · AUTOMATION`.

운영 서버의 `plugins/GameCore/config.yml`은 기존 파일이 있으면 덮어쓰지 않습니다(`saveDefaultConfig()`). 기존 서버에서 이름과 사이드바 제목을 바꾸려면 그 파일의 `server-name`과 `sidebar.title`을 직접 고치고 재시작합니다.

## 서버 목록 MOTD

GameCore는 서버 목록의 MOTD를 관리하지 않습니다. 서버 목록에 SlabByte를 보이려면 운영 서버의 `server.properties`에서 `motd`를 따로 고쳐야 합니다(재시작 필요). 이번 변경에서는 어느 서버의 `server.properties`도 바꾸지 않았습니다.

## 스폰 하늘섬 월드 키

스폰 하늘섬 설계에서 쓰던 월드 키 `bonemeal:spawn`은 `slabbyte:spawn`으로 바꾸는 방향입니다. Paper 26에서는 `world/dimensions/slabbyte/spawn/`에 생깁니다. 스폰 월드는 아직 구현하지 않았고, 월드 파일도 만들지 않았습니다. 구현할 때 anti-xray 예외 월드(`preflight.anti-xray-exempt-worlds`)에 이 월드를 넣을지 함께 정합니다([anti-xray.md](anti-xray.md)).

## Dollar (`$`) 일반 게임머니

기존 지갑과 원장을 그대로 씁니다. 바뀐 것은 표시뿐입니다.

- 100 minor = `$1`. 잔액, 원장, 거래 ID, Claim Paper 가격, 시장 가격 계산, 경제 API, DB 스키마는 바뀌지 않았고 마이그레이션도 없습니다.
- 플레이어에게 보이는 금액은 모두 `Money.display()` 계열로 같은 형식입니다: `$1,250`, `$12.50`, `$0.01`, `-$75.50`, `+$100`. 센트가 0일 때만 `.00`을 생략하고, 센트는 반올림하지 않습니다. 원본 1개당 시세만 소수 넷째 자리까지 보입니다(`$0.0398`, `$1.25`, `$250`). 자세한 규칙은 [economy.md](economy.md)에 있습니다.
- 코드의 `Money.MINOR_PER_COIN` 같은 이름은 호환을 위해 그대로 둡니다.

## Bits 프리미엄 화폐 (향후 설계, 미구현)

Bits는 현금으로 살 프리미엄 재화입니다. **이번에는 구현하지 않았습니다.** 코드, 지갑, DB, 명령어, GUI 어디에도 Bits가 없습니다. 도입할 때의 방향만 적어 둡니다.

- Dollar 지갑과 **분리된 프리미엄 지갑**. 기존 `wallets` 테이블이나 `Money`에 Bits를 넣지 않습니다.
- 독립된 거래 내역과 **결제 검증**.
- 같은 결제의 **중복 지급 방지**(결제 ID 기준 멱등 처리).
- **환불과 결제 취소** 처리.
- 관리자 지급과 회수는 **감사 기록**을 남깁니다.
- 쓰임새는 유료 치장 아이템 등입니다.
- Dollar와 Bits 사이의 자동 환전은 두지 않습니다.
- 실제 결제 제공업체와 Minecraft 상업적 이용 지침(EULA, Commercial Usage Guidelines)은 도입 전에 따로 검토합니다.

별도 Story로 설계하고 구현합니다.
