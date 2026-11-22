# 터미널 (GC-303~GC-306)

Auto-Sell Terminal과 그 재료를 다루는 `terminal` 패키지의 문서입니다. 지금은 2단계 제작(**Terminal Frame** GC-303, **Auto-Sell Terminal** GC-304)과 터미널 설치·27칸 재고·호퍼 입고(GC-305)까지 있습니다. **60초 판매 주기(GC-306)** 로 Registered Owner가 접속해 있는 동안 재고를 팝니다. 터미널 운영 명령에 Claim 역할을 적용합니다(GC-307). GC-308은 자동 판매 예약을 통에 저장해 재시작 시 복구합니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `TerminalItems` | 터미널 아이템 정의(`terminal_frame`, `auto_sell_terminal`)와 provider. `isTerminalItem`으로 터미널 아이템인지 판정 |
| `TerminalFrameRecipe` | Terminal Frame 레시피 모양·재료와 재료 규칙(서버 없이 테스트하는 순수 데이터) |
| `TerminalFrameCraftListener` | 레시피 격자에 커스텀 아이템이 있으면 제작을 막음 |
| `AutoSellTerminalRecipe` | Auto-Sell Terminal 레시피 재료와 재료 규칙(순수 데이터) |
| `AutoSellTerminalCraftListener` | 격자가 정상 Terminal Frame 1개와 정상 Condensed Bone Meal 1개일 때만 제작을 허용 |
| `TerminalItemGuard` | 터미널 아이템을 바닐라 방식으로 쓰지 못하게 막음 |
| `common.item.GameCoreRecipes` | GameCore 레시피인지 판정. 아이템 가드가 GameCore 레시피를 통과시킬 때 사용 |
| `TerminalBlockData` | 설치된 터미널이 통 PDC에 저장하는 값과 그 읽기·쓰기 규칙(순수 데이터) |
| `TerminalBlocks` | 통 블록에서 `TerminalBlockData`를 읽고 씀 |
| `TerminalBlockListener` | 터미널 설치와 철거 |
| `PendingPlacements` | 저장 전 강제 종료에 대비한 설치 기록의 형식과 재시작 판정(순수 데이터, GC-308) |
| `TerminalPlacementJournal` | 설치 기록을 플레이어 PDC에 두고, 저장 순서를 지키고, 재접속 때 복구 |
| `TerminalProtectionListener` | 폭발·불·엔티티·호퍼 꺼내기로부터 설치된 터미널을 지킴 |
| `TerminalSellCycle` | 60초마다 로드된 터미널의 재고를 `SellService`로 판매 |
| `TerminalStatus` | 터미널의 일시 중지 여부와 마지막 판매(통 PDC, 순수 데이터) |
| `TerminalCommand` | `/terminal info`, `recipient`, `pause`, `resume` |
| `TerminalModule` | 리스너 등록, 레시피 추가와 판매 주기 시작(`onEnable`), 레시피 제거와 판매 주기 중지(`onDisable`) |

## Terminal Frame

- **ID:** `terminal_frame`, 버전 1
- **기본 재료:** `IRON_BARS`
- **이름:** Terminal Frame
- **Lore:** Auto-Sell Terminal 재료
- **용도:** Condensed Bone Meal과 합쳐 Auto-Sell Terminal을 만드는 재료입니다.

### 레시피

작업대 3×3, 모양이 정해진 레시피입니다. 레시피 키는 `gamecore:terminal_frame`입니다.

| | | |
|---|---|---|
| 철 블록 | 레드스톤 가루 | 철 블록 |
| 호퍼 | 상자 | 호퍼 |
| 금 주괴 | 레드스톤 비교기 | 금 주괴 |

- 결과는 Terminal Frame 1개입니다. 칸마다 1개씩 소비하는 바닐라 방식 그대로이고, Shift 클릭으로 여러 개를 한 번에 만들 수 있습니다.
- Crafter(자동 제작기)로도 만들 수 있습니다.
- **재료는 바닐라 아이템만 인정합니다.** GC-004 판정이 `NotCustom`이 아닌 아이템이 격자에 하나라도 있으면 결과가 나오지 않고, 결과를 가져가려 해도 취소됩니다. 나중에 생길 Condensed Iron은 `IRON_BLOCK`이라서, 이 규칙이 없으면 일반 철 블록처럼 소비됩니다.
- 모루로 이름만 바꾼 바닐라 아이템은 바닐라로 인정합니다.
- **레시피 책:** 레시피를 해금(discover)하지 않으므로 레시피 책에는 나오지 않습니다. 직접 배치하면 만들어집니다. 서버 규칙 `doLimitedCrafting`을 켜면 만들 수 없습니다.

## Auto-Sell Terminal

- **ID:** `auto_sell_terminal`, 버전 1
- **기본 재료:** `BARREL`. 통은 27칸 인벤토리가 있고 호퍼와 연결되므로, 설치한 통을 그대로 터미널로 씁니다.
- **이름:** Auto-Sell Terminal (금색, 반짝임 효과)
- **Lore:** 자원 자동 판매 장치
- **설치:** `Valid`인 Auto-Sell Terminal만 설치할 수 있습니다([설치된 터미널](#설치된-터미널-gc-305)).

### 레시피

작업대에서 아무 칸에나 올리는 모양 없는 레시피입니다. 레시피 키는 `gamecore:auto_sell_terminal`입니다.

- Terminal Frame ×1 + Condensed Bone Meal ×1 → Auto-Sell Terminal ×1
- Condensed Bone Meal 1개는 원본 본밀 576개입니다.
- 레시피는 재료로 쇠창살 + 본밀을 받으므로, 바닐라 쇠창살과 본밀도 레시피와 맞습니다. 그래서 `AutoSellTerminalCraftListener`가 격자를 다시 확인합니다.
  - 비어 있지 않은 칸이 정확히 2개이고, 하나는 `Valid`인 Terminal Frame, 하나는 `Valid`인 Condensed Bone Meal이어야 합니다.
  - 바닐라 쇠창살·본밀, `Outdated` 등 손상된 아이템, 다른 커스텀 아이템이면 결과가 나오지 않고, 가져가려 해도 취소됩니다.
- 칸마다 1개씩 소비합니다. 한 칸의 묶음은 모두 같은 아이템이므로 Shift 클릭으로 여러 개를 만들어도 안전합니다.
- **Crafter로는 만들 수 없습니다.** Crafter는 이 레시피를 항상 취소합니다.
- 레시피 책에는 나오지 않습니다(Terminal Frame과 같음).

## 막는 행동 (`TerminalItemGuard`)

`TerminalItems.isTerminalItem`이 참인 아이템, 즉 `Valid`뿐 아니라 `Outdated`, `InvalidVersion`, `MaterialMismatch`인 Terminal Frame과 Auto-Sell Terminal을 막습니다.

| 행동 | 처리 |
|---|---|
| 블록으로 설치 | 취소. 설치된 블록에는 아이템 PDC가 남지 않아 쇠창살·통이 되기 때문. **`Valid`인 Auto-Sell Terminal만 예외**(`TerminalItems.isPlaceable`)이고, 손상된 Auto-Sell Terminal은 설치 불가 |
| 바닐라 제작(작업대, 2×2) | 격자에 있으면 결과 없음, 가져가기 취소. **GameCore 레시피는 통과** |
| Crafter 제작 | 격자에 있으면 제작 안 함(예외 없음) |
| 화로 연료 | 취소. 통은 나무라서 연료로 탐 |
| 디스펜서·드로퍼 | 허용. 아이템으로 떨어질 뿐 소비되지 않음 |

### GameCore 레시피 예외

`TerminalItemGuard`와 `CompressionItemGuard`는 작업대·2×2 제작에서 **GameCore 레시피(키 네임스페이스가 `gamecore`)는 막지 않습니다.** 그래서 Auto-Sell Terminal 레시피에 Terminal Frame과 Condensed Bone Meal을 쓸 수 있습니다.

- 대신 **모든 GameCore 레시피는 자기 재료를 직접 확인해야 합니다.** Terminal Frame 레시피는 커스텀 아이템을 모두 거부하고, Auto-Sell Terminal 레시피는 정상 Frame과 정상 Condensed Bone Meal만 받습니다.
- 새 GameCore 레시피를 추가할 때 재료 확인 리스너를 빠뜨리면, 응축 아이템이 바닐라 재료처럼 소비될 수 있습니다.
- Crafter에는 예외가 없습니다.

## 설치된 터미널 (GC-305)

GDD 4.3: 터미널마다 자체 입력 인벤토리 27칸이 있고, 호퍼로 실제 아이템이 들어오며, 주변 상자를 자동으로 찾지 않습니다. 설치 위치와 개수에는 제한이 없습니다.

### 저장 방식

- **재고:** 설치된 통의 27칸이 터미널 재고의 원본입니다. DB에 재고를 따로 두지 않습니다(GDD 7.2의 `terminal_inventory`는 DB가 원본일 때만 필요). 그래서 호퍼·비교기는 바닐라 통과 똑같이 동작하고, 아이템과 DB를 함께 고치는 일이 없습니다.
- **터미널 정보:** 통 블록의 PDC(`TileState`)에 `TerminalBlockData`로 저장합니다. 모두 문자열이고 키는 `gamecore:<필드>`입니다.

| 필드 | 값 |
|---|---|
| `terminal_format` | 저장 형식 버전, 지금은 `1`. 이 필드가 없으면 일반 통 |
| `terminal_id` | 설치마다 새로 만드는 UUID. 부쉈다가 다시 설치하면 바뀜 |
| `registered_owner` | 등록 소유자(GC-306에서 이 플레이어가 접속 중일 때만 판매). 초기값은 설치한 플레이어 |
| `payout_recipient` | 판매 대금 수령자(GC-306). 초기값은 설치한 플레이어. GDD 10.3에서 기본값이 미정이라 소유자와 같게 둠 |
| `placed_at` | 설치 시각(epoch 밀리초) |

- 필드 이름은 바꾸면 이미 설치된 터미널을 읽지 못하므로 고정입니다.
- `terminal_format`은 있는데 다른 값을 읽지 못하면 `Corrupt`입니다. 손상된 터미널도 터미널로 취급해 보호하고, 부수면 터미널로 떨어뜨리며 경고 로그를 남깁니다.
- 일반 통에는 이 PDC가 없고 플레이어가 블록 PDC를 쓸 방법이 없으므로, 통으로 터미널을 위조할 수 없습니다.
- `terminals` DB 테이블(GDD 7.2)은 판매 기록이 필요한 GC-306에서 추가합니다.

### 설치 (`TerminalBlockListener`)

- `Valid`인 Auto-Sell Terminal을 설치하면 통이 놓이고, 같은 tick에 PDC를 쓰고 창 제목을 "Auto-Sell Terminal"로 바꿉니다.
- 서버가 이벤트 뒤에 블록 엔티티를 다시 쓸 경우에 대비해, 다음 tick에 PDC가 있는지 다시 확인하고 없으면 다시 씁니다(경고 로그).
- 우클릭하면 바닐라 27칸 창이 열립니다. Claim이 아직 없으므로 지금은 누구나 열고 넣고 꺼낼 수 있습니다(GDD의 Claim 밖 터미널 규칙). 권한은 GC-103에서 붙입니다.

### 철거 (`TerminalBlockListener`)

플레이어가 부수면 다음 순서로 처리합니다(MONITOR, 다른 플러그인이 취소하지 않은 경우만).

1. 통 재고를 복사한 뒤 비웁니다.
2. 바닐라 드롭(일반 통과 재고)을 끕니다(`setDropItems(false)`).
3. 새 Auto-Sell Terminal 아이템 1개와 복사한 재고를 블록 자리에 떨어뜨립니다. 크리에이티브 모드면 터미널 아이템은 떨어지지 않고 재고만 떨어집니다(바닐라 블록과 같음).

등록 정보(소유자·수령자)는 블록과 함께 사라집니다(GDD 4.4 "등록 정보 초기화"). 새 아이템은 항상 현재 버전으로 만듭니다.

### 보호 (`TerminalProtectionListener`)

| 경로 | 처리 | 이유 |
|---|---|---|
| 호퍼·호퍼 카트가 터미널에서 꺼냄 | 취소. 넣는 것은 허용 | 27칸은 입력 재고. GDD 9.3 "호퍼 우회 불가" |
| 폭발(크리퍼, TNT, 침대·리스폰 정박기 등) | 터미널만 폭발 목록에서 빼서 부서지지 않음 | 폭발로 부서지면 PDC 없는 통이 떨어져 터미널이 사라짐. 폭발 약탈 규칙은 GC-307에서 다시 정함 |
| 불 | 타지 않음 | 같은 이유 |
| 위더 등 블록을 바꾸는 엔티티 | 취소 | 같은 이유 |
| 피스톤 | 처리 없음 | 통은 원래 피스톤으로 밀리지 않음 |

### 알려진 위험

| 위험 | 내용 | 대응 |
|---|---|---|
| R1. 저장 시점 차이 | 설치·철거 직후 강제 종료되면 플레이어 데이터(아이템)와 월드 데이터(블록)가 다른 시점에 저장돼 복제나 유실이 생길 수 있음. GC-302의 R1과 같음 | 아래 [설치·철거 강제 종료 복구](#설치철거-강제-종료-복구-gc-308-ms-85) |
| R2. 크리에이티브 복사 | 크리에이티브 모드의 Ctrl+가운데 클릭은 블록 엔티티 데이터(PDC 포함)를 아이템으로 복사함 | 범위 밖(크리에이티브는 관리자만) |
| R3. 다른 플러그인의 철거 | 이 플러그인을 거치지 않고 블록을 지우는 명령(`/setblock` 등)은 막지 않음 | 관리자 도구로 취급 |

### 설치·철거 강제 종료 복구 (GC-308, MS-85)

서버는 플레이어 데이터(인벤토리), 블록(지역 파일), 엔티티(드롭 아이템, 엔티티 파일)를 서로 다른 파일에 서로 다른 시점에 저장합니다. 설치·철거 직후 서버가 강제 종료되면 한쪽만 저장되어 터미널(본밀 576개 가치)이 사라지거나 복제될 수 있습니다.

**설치** (`PendingPlacements`, `TerminalPlacementJournal`)

1. 설치 이벤트에서 그 설치를 **플레이어 PDC** `gamecore:pending_terminal_placements`에 기록합니다(`1;terminalId;worldId;x;y;z`, 여러 개면 `|`로 연결). 플레이어 PDC는 인벤토리와 같은 파일에 함께 저장됩니다.
2. 다음 틱: 플레이어 저장(아이템 없음 + 기록) → 그 월드 `World.save(true)`(통) → 기록 삭제 → 플레이어 다시 저장.
3. 그 틱 전에 플레이어가 나가면 접속 종료 이벤트에서 같은 순서로 처리합니다(서버가 나가는 플레이어를 저장하기 전).
4. **재접속 복구:** 접속할 때 기록이 남아 있으면 강제 종료로 끊긴 설치입니다. 기록 위치에 같은 `terminal_id`의 통이 있으면 월드가 저장된 것이므로 기록만 지웁니다. 없으면 월드가 저장되지 않은 것이므로 Auto-Sell Terminal 아이템을 돌려주고(인벤토리가 가득 차면 발밑에 떨어뜨림) 경고 로그와 안내 메시지를 남깁니다. 플러그인을 다시 켤 때는 접속 중인 플레이어를 같은 방법으로 확인합니다.

| 종료 시점 | 디스크 상태 | 재시작 후 |
|---|---|---|
| 다음 틱 전 | 둘 다 설치 전 | 아이템이 인벤토리에 있고 통은 없음. 일관됨 |
| 플레이어 저장 후, 월드 저장 전 | 아이템 없음 + 기록, 통 없음 | 재접속 시 기록으로 **아이템 반환** |
| 월드 저장 후, 기록 삭제 전 | 아이템 없음 + 기록, 통 있음 | 재접속 시 통 확인, 기록만 삭제 |
| 기록 삭제 후 | 아이템 없음, 통 있음 | 일관됨 |

- 크리에이티브 모드는 아이템이 줄지 않으므로 기록하지 않습니다.
- 읽을 수 없는 기록은 돌려주지 않고 SEVERE 로그로 관리자에게 남깁니다.

**철거.** 통 제거와 드롭(새 터미널 아이템 + 재고)은 모두 월드 데이터지만 블록과 엔티티는 다른 파일입니다. 그래서 철거한 다음 틱에 `World.save(true)`로 둘을 함께 저장합니다. 그 전에 자동 저장이나 청크 언로드가 한쪽만 저장하는 시간을 1틱으로 줄입니다. 드롭을 주운 뒤의 인벤토리는 바닐라 아이템과 같은 저장 방식입니다.

**실제 서버 테스트 (MS-85).** Paper 26.3, 서바이벌.

| # | 시나리오 | 기대 결과 | 결과 |
|---|---|---|---|
| 1 | 터미널 설치 | 정상 설치, 복구 관련 경고 로그 없음 | ✅ |
| 2 | 재고를 넣고 부수기 | 터미널 1개 + 재고 전부, 중복 없음 | ✅ |
| 3 | 설치 직후 접속 종료 → 재접속 | 아이템 반환 없음, 통 그대로 | ✅ |
| 4 | 플레이어 저장 후·월드 저장 전 강제 종료 | 재접속 시 아이템 반환 | 미확인(1틱 미만이라 손으로 재현 불가, MS-84처럼 `Runtime.halt` 시험용 빌드 필요) |

**비용.** 설치·철거마다 그 월드 전체를 저장합니다(MS-84 측정: 작은 월드에서 약 9 ms). 터미널 설치·철거는 드물어서 받아들였고, 큰 월드에서의 지연은 실제 서버에서 확인해야 합니다.

## 판매 주기 (GC-306)

GDD 4.3: Registered Owner가 온라인일 때만 60초마다 판매하고, Payout Recipient에게 지급합니다. 수동 `/sell`과 같은 `SellService`, 같은 가격(`market.resources`)을 씁니다. 판매 처리 순서와 가격은 [docs/market.md](market.md)를 봅니다.

- **주기:** 서버가 켜지고 60초 뒤부터 60초(1,200틱)마다 한 번, 메인 스레드에서 돕니다.
- **대상:** 그 순간 **로드된 청크**에 있는 터미널 중 **Registered Owner가 접속 중**인 것. 청크가 언로드됐거나 소유자가 오프라인이면 팔지 않고, 나중에 몰아서 팔지도 않습니다(GDD 1장: 가상 소급 판매 없음).
- **파는 것:** 27칸에서 `/sell`과 같은 규칙으로 서버가 사는 아이템(철 주괴·금 주괴·본밀 = 1, 정상 Tier 1 응축 = 576, 가격이 설정된 자원만). 나머지는 그대로 둡니다.
- **지급:** Payout Recipient의 지갑에 MINT, reason `terminal.sell`, 거래 ID `terminal:<UUID>`. 수령자가 오프라인이어도 지갑이 있으면 지급됩니다(MS-63).
- **예약:** 원래 슬롯의 아이템을 유지한 채 거래 ID, 수령자, 판매량과 슬롯별 아이템 지문을 통 PDC에 저장합니다. 판매할 통이 있는 월드마다 주기에 한 번 `World.save(true)`로 청크 쓰기가 끝날 때까지 기다린 뒤 SQLite에 제출합니다. 큰 월드에서는 이 저장이 틱을 지연시킬 수 있습니다.
- **접근:** 예약 중인 통은 철거, 인벤토리 클릭·드래그, 호퍼 입출고를 차단합니다. 시작된 예약은 소유자 접속이나 일시 중지 상태가 바뀌어도 같은 거래 ID와 수령자로 마무리합니다.
- **복구:** 로드된 청크를 검사할 때 미완료 예약을 다시 제출합니다. 이미 지급된 거래는 기존 원장 기록을 읽습니다. 지급 성공 시 원래 슬롯 차감, 마지막 판매 기록, 예약 해제를 같은 통 스냅샷에 반영합니다. 거절되면 예약만 해제합니다. SQLite 오류 또는 재고 불일치 시 재고를 잠근 상태로 둡니다.
- **Claim 만료(GDD 4.4):** 설치할 때 그 자리의 활성 Claim을 통 PDC `terminal_claim`에 기록합니다(Claim 밖이면 `none`). Claim에 속한 터미널은 그 Claim이 활성인 동안만 새 판매를 시작하고, 만료되면 멈춥니다. 같은 땅에 새 Claim이 생겨도 옛 Claim 소속이라 다시 팔지 않으며, 부수고 다시 설치하면 새 Claim에 등록됩니다. Claim 밖 터미널은 계속 팝니다. 이 기능 전에 설치된 터미널은 첫 판매 검사 때 지금 서 있는 자리의 Claim으로 기록합니다. 이미 시작된 예약은 Claim이 만료돼도 마무리합니다. `/terminal info`는 `Stopped (its claim expired)`로 표시합니다.
- **손상된 터미널**(`Corrupt`)은 보호되지만 팔지 않습니다.
- 소유자에게 판매 알림은 보내지 않습니다. 마지막 판매 금액·시간 조회 같은 UI는 후속(GDD 4.5)입니다.

### 실제 서버 테스트 (GC-306)

Paper 26.3 build 256, 로컬 예시 가격(미승인), 서바이벌. 서버 시작 19:57:04, 판매 주기는 그 뒤 매분 4초. 결과는 DB 원장·`market_sales`와 서버 로그로 확인했습니다.

| # | 시나리오 | 결과 | 확인 |
|---|---|---|---|
| 1 | 터미널 설치 후 철 주괴 64 + 흙 5 넣기 | 20:00:04 주기에 철 주괴 64만 판매(19,155 minor, reason `terminal.sell`, 거래 ID `terminal:…`), 흙은 남음 | ✅ |
| 2 | `/balance` | 판매 금액만큼 증가(70,880 → 90,035 minor) | ✅ |
| 3 | 철 주괴를 넣고 바로 접속 종료(20:00:21) → 20:01:56 재접속 | 오프라인 동안의 20:01:04 주기에는 판매 없음, 재접속 뒤 20:02:04 주기에 판매(19,143 minor) | ✅ |
| 4 | 앞선 `/sell` 판매로 V가 올라간 상태 | 같은 64개가 19,181 → 19,155 → 19,143 minor로 계속 낮아짐(같은 `SellService`·같은 V) | ✅ |

### GC-308 강제 종료 실험 (MS-84)

Paper 26.3 build 256, Java 25, 커밋 `7a0f3f5` 기반 격리 월드에서 수행했습니다. 시험용 빌드에서 등록 소유자의 접속 판정을 참으로 고정하고 판매 간격을 40틱으로 줄였습니다. 운영 코드의 예약, 월드 저장, SQLite 지급, 차감 경로에서 다음 지점마다 한 번씩 JVM을 `Runtime.halt(77)`로 종료했습니다.

| 종료 지점 | 재시작 후 원장 건수 | 지갑 증가 (minor) | 시장 판매량 (철) |
|---|---:|---:|---:|
| 예약을 통에 쓰기 직전 | 1 | 19,193 | 64 |
| 예약을 통에 쓴 직후, 월드 저장 전 | 1 | 19,193 | 64 |
| 월드 저장 완료 후, SQLite 제출 전 | 1 | 19,193 | 64 |
| SQLite 지급 완료 후, 슬롯 차감 전 | 1 | 19,193 | 64 |
| 슬롯 차감·예약 해제 직후, 다음 월드 저장 전 | 1 | 19,193 | 64 |

각 실험은 동일한 초기 월드(터미널 1대, 철 64개, 흙 5개)에서 시작했습니다. 복구 후 SQLite 파일과 디스크의 저장 청크를 직접 확인했습니다. 다섯 경우 모두 철 슬롯은 비고 흙 5개만 남았으며 예약 키가 지워졌습니다. 별도의 미등록 수령자 실험에서는 원장과 시장 거래가 모두 0건이었고 철 64개·흙 5개를 보존했습니다.

**저장 비용.** 별도 JVM에서 플레이어 0명, 가시 거리 2, 단일 통을 매틱 변경하며 연속 80틱을 측정했습니다. 짝수 틱만 월드 저장을 호출했습니다. 아래 단위는 ms이며 p95는 nearest-rank입니다.

| 40회씩 측정 | 중앙값 | p95 | 최대 |
|---|---:|---:|---:|
| `World.save(true)` 호출 | 8.52 | 11.80 | 13.95 |
| 저장을 포함한 Paper 틱 | 9.69 | 13.30 | 14.99 |
| 저장 없이 통만 변경한 틱 | 0.90 | 1.52 | 56.03 |

운영 판매 주기는 60초입니다. 동접 플레이어가 있는 큰 월드의 저장 지연, OS·디스크 전원 장애, 일반 설치·철거 시 인벤토리와 드롭의 복구는 [MS-85 절](#설치철거-강제-종료-복구-gc-308-ms-85)에서 다룹니다.

### 위험

| 위험 | 내용 |
|---|---|
| S1. 복구 검증 | 아래 GC-308 실험에서 판매 중 강제 종료 5개 지점을 검증했습니다. 수동 판매는 별도 경로이고, 일반 설치·철거는 MS-85 절에서 다룹니다. |
| S2. 판매 중 종료 | 정상 종료 시 DB 완료 결과를 서버 스레드에서 처리합니다. 잔여 예약은 해당 청크가 다시 로드되면 처리합니다. |
| S3. 로드된 청크 전체 확인 | 60초마다 로드된 모든 청크의 통을 확인합니다. 베타 규모에서는 문제없지만, 터미널이 아주 많아지면 터미널 목록을 따로 두는 방식으로 바꿉니다 |

## `/terminal` (GDD 4.5 최소 UI)

권한 `gamecore.terminal`(기본 허용). 바라보고 있는 Auto-Sell Terminal(5블록 이내)에 적용됩니다. GDD의 제안 명령이며 아직 승인되지 않았습니다.

| 명령 | 누가 | 동작 |
|---|---|---|
| `/terminal` 또는 `/terminal info` | 누구나 | 소유자, 수령자, 상태(판매 중 / 일시 중지 / 소유자 오프라인으로 정지), 마지막 판매 금액과 시간 |
| `/terminal pause` | Claim Owner·Manager | 판매 중지. 재고는 그대로, 호퍼 입고도 계속 |
| `/terminal resume` | Claim Owner·Manager | 판매 재개 |
| `/terminal recipient <플레이어>` | Claim Owner | Payout Recipient 변경. 이 서버에 접속한 적이 있는 플레이어만 |
| `/terminal owner <플레이어>` | 활성 Claim의 Owner | Registered Owner 변경. 이후 판매에 필요한 접속 기준만 변경 |

- **저장:** 일시 중지 여부와 마지막 판매는 `TerminalStatus`로 같은 통 PDC에 `terminal_paused`, `terminal_last_sale_minor`, `terminal_last_sale_at` 키로 저장합니다. 모두 선택 값이라 GC-305 때 설치한 터미널도 "판매 중, 판매 기록 없음"으로 읽힙니다. 읽을 수 없는 값은 없는 것으로 칩니다. 수령자 변경은 `payout_recipient`, 등록 소유자 변경은 `registered_owner`를 다시 씁니다. 등록 소유자를 바꿔도 수령자, 재고, 일시 중지 및 마지막 판매 기록은 유지됩니다.
- **마지막 판매:** 판매가 끝나고 같은 터미널이 그 자리에 있으면 기록합니다. 기록에 실패해도 판매는 취소하지 않습니다.
- **권한 범위:** 표의 역할은 터미널이 설치된 활성 Claim을 기준으로 합니다. 활성 Claim 안에서는 Registered Owner나 서버 관리자여도 해당 Claim 역할이 필요합니다. 활성 Claim 밖에서는 Registered Owner와 서버 관리자(`gamecore.admin`)가 일시 중지·재개와 수령자 변경을 사용할 수 있습니다. 등록 소유자 변경은 활성 Claim 안에서만 가능합니다.
- **손상된 터미널:** "데이터가 손상돼 판매하지 않는다"고 안내합니다. 부수면 터미널 아이템과 재고가 나옵니다(GC-305).
- 이번 실험의 브랜치에서는 등록된 플레이어의 지갑만 없을 때 지갑을 생성하고 지급했습니다. 수령자 계정 자체가 없을 때에는 지급을 거절하고 예약을 해제했습니다.

## 레시피 등록과 제거

- `TerminalModule.enable()`이 `onEnable`에서 두 레시피를 추가합니다. 같은 키의 레시피가 남아 있으면 먼저 지웁니다. 추가에 실패하면 예외가 나서 플러그인 시작이 실패합니다.
- 리스너는 플러그인이 꺼질 때 서버가 해제하지만 레시피는 남으므로, `onDisable`에서 `TerminalModule.disable()`이 지웁니다. 시작 도중 실패해도 `onDisable`에서 지워지도록 `GameCore`는 모듈을 끝까지 들고 있습니다.

## 테스트

- **JUnit:** 판매 주기 판정(`TerminalSellCycleTest`), 상태 저장과 `/terminal` 표시(`TerminalStatusTest`), 아이템 정의와 판정(`TerminalItemsTest`), Terminal Frame 레시피(`TerminalFrameRecipeTest`), Auto-Sell Terminal 재료 규칙(`AutoSellTerminalRecipeTest`), GameCore 레시피 판정(`GameCoreRecipesTest`), 설치된 터미널 저장 형식(`TerminalBlockDataTest`), 설치 가능 판정(`TerminalItemsTest`)
- **실제 서버 테스트:** Paper 26.3 build 240에서 1번과 9번을 확인했습니다(콘솔에서 시작 → `stop` → 다시 시작). GC-303만 있을 때와 GC-304까지 넣은 뒤 각각 확인했습니다. 레시피 추가가 실패하면 시작이 실패하므로, 오류 없이 켜진 것이 두 레시피가 추가됐다는 뜻입니다. GC-305의 18~27번은 Paper 26.3 build 256에서 서바이벌·크리에이티브로 모두 통과했습니다. 2~8번과 10~17번은 아직 확인하지 않았습니다.

| # | 시나리오 | 기대 결과 | 결과 |
|---|---|---|---|
| 1 | 서버 시작 | 레시피 추가 오류 없이 GameCore가 켜짐 | ✅ |
| 2 | 레시피대로 배치 | 결과칸에 Terminal Frame, inspect가 `Valid` | 미확인 |
| 3 | 재료 하나를 다른 아이템으로 | 결과 없음 | 미확인 |
| 4 | Shift 클릭 (재료 2세트) | Terminal Frame 2개, 재료 2세트 소비 | 미확인 |
| 5 | 이름 바꾼 철 블록 | 정상 제작 | 미확인 |
| 6 | 철 블록 하나를 커스텀 ID가 붙은 철 블록으로 (아래 명령) | 결과 없음 | 미확인 |
| 7 | Terminal Frame 설치 시도 | 설치되지 않고 손에 남음 | 미확인 |
| 8 | Crafter로 제작 | 바닐라 재료면 제작, 커스텀 아이템이 있으면 제작 안 함 | 미확인 |
| 9 | 서버 종료 후 재시작 | 레시피 중복 오류 없이 다시 켜짐 | ✅ |
| 10 | Terminal Frame + Condensed Bone Meal | 결과칸에 Auto-Sell Terminal, inspect가 `Valid`, 재료 1개씩 소비 | 미확인 |
| 11 | 바닐라 쇠창살 + Condensed Bone Meal, Terminal Frame + 바닐라 본밀 | 결과 없음 | 미확인 |
| 12 | Frame 3개 묶음 + Condensed Bone Meal 3개 묶음 Shift 클릭 | Auto-Sell Terminal 3개, 재료 모두 소비 | 미확인 |
| 13 | Frame + Condensed Bone Meal + 다른 아이템 1개 | 결과 없음 | 미확인 |
| 14 | ~~Auto-Sell Terminal 설치 시도~~ | GC-305에서 18번으로 바뀜 | — |
| 15 | Auto-Sell Terminal을 화로 연료 칸에 | 타지 않음 | 미확인 |
| 16 | Crafter에 Frame + Condensed Bone Meal | 제작 안 함 | 미확인 |
| 17 | 기존 응축 보호(GC-301): Condensed Bone Meal 9개로 뼈 블록 | 여전히 결과 없음 | 미확인 |
| 18 | Auto-Sell Terminal 설치 | 통이 놓이고, 우클릭하면 "Auto-Sell Terminal" 제목의 27칸 창 | ✅ |
| 19 | 손상된 Auto-Sell Terminal 설치 (아래 명령) | 설치되지 않고 손에 남음 | ✅ |
| 20 | 일반 통 설치 | 바닐라 통 그대로(제목 "Barrel"), 21~25번 보호 없음 | ✅ |
| 21 | 호퍼로 터미널 위·옆에서 넣기 | 터미널 재고로 들어감 | ✅ |
| 22 | 터미널 아래에 호퍼, 호퍼 카트 | 꺼내지지 않음 | ✅ |
| 23 | 재고 일부를 넣고 서바이벌로 부수기 | Auto-Sell Terminal 1개(inspect `Valid`) + 재고 전부, 일반 통·재고 중복 없음 | ✅ |
| 24 | 23번 아이템으로 다시 설치 | 새 터미널, 재고 비어 있음 | ✅ |
| 25 | 터미널 옆에서 TNT·크리퍼 폭발 | 터미널은 남고 주변 블록만 부서짐 | ✅ |
| 26 | 재고를 넣은 채 서버 재시작 | 터미널 제목·재고 그대로, 다시 부수면 23번과 같음 | ✅ |
| 27 | 크리에이티브로 부수기 | 터미널 아이템 없음, 재고만 떨어짐 | ✅ |

6번에 쓸 철 블록은 OP가 PDC를 직접 써서 만듭니다. 판정은 `Unregistered`(커스텀 아이템)입니다.

```
/give @s iron_block[custom_data={PublicBukkitValues:{"gamecore:item_id":"condensed_iron","gamecore:item_version":1}}]
```

19번에 쓸 손상된 Auto-Sell Terminal(버전 0이라 판정 `InvalidVersion`)도 OP가 PDC를 직접 써서 만듭니다.

```
/give @s barrel[custom_data={PublicBukkitValues:{"gamecore:item_id":"auto_sell_terminal","gamecore:item_version":0}}]
```
