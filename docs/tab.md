# TAB 대시보드

TAB 키를 누르면 보이는 플레이어 목록의 위(Header)와 아래(Footer)에 SlabByte 로고와 보는 사람 본인의 정보, 서버 정보를 보여 줍니다. 가운데의 실제 플레이어 목록(스킨, 이름, 기본 Ping 막대)은 Minecraft 그대로입니다.

```
✦ SLABBYTE ✦              ← 굵게, Cyan → Mint → Gold 그라데이션, 별은 Gold
SURVIVAL • ECONOMY         ← Mint, 점은 Gold
━━━━━━━━━━━━━━━━━━━━━━
      (실제 플레이어 목록)
━━━━━━━━━━━━━━━━━━━━━━
YOUR PROFILE               ← Gold
Player: Byeolan
Balance: $12,500           ← Mint, Money.display()
Claims: 2

SERVER INFO                ← Cyan
Online: 24/100
Ping: 32 ms                ← 100 ms 미만 Mint, 250 ms 미만 Gold, 그 이상 빨강
World: Survival
━━━━━━━━━━━━━━━━━━━━━━
```

- 클라이언트가 각 줄을 가운데 정렬하므로 공백으로 맞추지 않습니다. 가장 긴 줄은 구분선(22자)이라 목록이 필요 이상으로 넓어지지 않습니다.
- 태그라인은 TAB에서만 `SURVIVAL • ECONOMY`입니다. 서버 전체 태그라인(`SURVIVAL · ECONOMY · AUTOMATION`, `/guide`)은 그대로입니다.

## 값과 갱신

| 항목 | 출처 |
|---|---|
| Player | 보는 사람의 이름 |
| Balance | `WalletService.wallet(UUID)`를 DB 스레드에서 읽음(지갑을 만들지 않음). 사이드바와 같은 `SidebarSessions` 방식: 플레이어당 동시에 한 번만 읽고, 결과는 메인 스레드에서 반영. 아직 모르거나 지갑이 없거나 읽기 실패면 `-`(실패는 로그 WARNING 한 번) |
| Claims | 메모리의 `ClaimIndex`에서 본인 소유의 활성 Claim 수 |
| Online | `Server#getOnlinePlayers().size()` / `Server#getMaxPlayers()` |
| Ping | 보는 사람의 `Player#getPing()` |
| World | 서버의 첫 월드는 `Survival`, 네더 `Nether`, 엔드 `The End`, 그 밖의 월드는 이름을 단어로(`sky_spawn` → `Sky Spawn`) |

- 접속하면 바로(잔액은 `-`) 보이고, 잔액을 읽는 즉시 다시 그립니다.
- `tab.refresh-interval-ticks`(기본 80틱 = 4초, 20~1200)마다 모든 대시보드를 다시 그리고 잔액을 다시 읽습니다.
- 누가 접속하거나 나가면 모든 사람의 Online 수를, 월드를 옮기면 그 사람의 World를 바로 갱신합니다.
- **바뀐 내용이 없으면 패킷을 보내지 않습니다.** 플레이어마다 마지막으로 보낸 Footer와 비교합니다.
- 나가면 그 플레이어의 정보와 진행 중인 잔액 조회 결과를 버립니다. 플러그인이 꺼지면 타이머를 멈추고 GameCore가 보낸 Header/Footer를 지웁니다.

## 호환성

- **Player list header/footer만 씁니다.** Scoreboard를 만들거나 바꾸지 않으므로 사이드바(플레이어별 Scoreboard), Scoreboard Team, 이름표, 목록 이름(`playerListName`), Claim 경계, 채팅 환영에 영향이 없습니다.
- Header/Footer는 클라이언트에 하나뿐인 자리입니다. TAB, 다른 목록 플러그인처럼 Header/Footer를 쓰는 플러그인을 같이 쓰면 마지막에 보낸 쪽이 보입니다. 그럴 때는 `tab.enabled: false`로 GameCore가 Header/Footer를 전혀 보내지 않게 합니다.
- 패킷 라이브러리(ProtocolLib 등)는 쓰지 않습니다.

## 설정

```yaml
tab:
  enabled: true                # false면 등록도, 전송도 하지 않음
  refresh-interval-ticks: 80   # 20~1200
```

키가 없으면 기본값을 쓰고, 잘못된 값(예: `"yes"`, `19`, `4.5`)이면 다른 설정과 같이 시작 시 오류로 알려 줍니다.

## 이번에 하지 않은 것

Engineer Rank, Redstone Score, Automation Level, Premium Bits, 레벨·경험치, 새 DB 테이블, 가짜 플레이어 목록, 강제 열 배치.
