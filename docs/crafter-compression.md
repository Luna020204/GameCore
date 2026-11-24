# Crafter Compression Mode (GC-301)

Compression Mode를 켠 Crafter는 **Condensed Bone Meal(Tier 1) 전용 압축기**가 됩니다. 9칸 모두에 일반 본밀이 정확히 64개씩(576개) 모이면 레드스톤 신호 한 번에 Condensed Bone Meal 1개를 만듭니다. 모드를 켜지 않은 Crafter는 바닐라 그대로입니다.

- 기능 플래그: `config.yml`의 `compression.crafter.enabled`, **기본값 `false`**. 꺼져 있으면 리스너도 `/crafter` 명령어도 등록하지 않습니다. 이전에 모드를 켠 Crafter도 그동안은 바닐라대로 제작합니다.
- Tier 2/3은 구현하지 않았습니다. 결과 아이템은 기존 `CustomItemFactory`로 만듭니다.
- DB 변경은 없습니다. 모드는 Crafter 블록의 PDC에 저장됩니다.

## Crafter Control 메뉴

기능이 켜져 있으면 Crafter를 **그냥 우클릭**했을 때 27칸짜리 `Crafter Control` 메뉴가 열립니다(설명은 영어).

| 칸 | 아이템 | 하는 일 |
|---|---|---|
| 11 | 라임 염료 `Compression: ON` / 회색 염료 `Compression: OFF` | 좌·우클릭으로 켜고 끕니다. 바로 다시 그려지고, 같은 Crafter를 보는 다른 플레이어의 메뉴도 갱신됩니다. |
| 13 | 책 `Compression Status`(미확인 제작이면 방벽) | 모드, `본밀 n / 576`, 준비 상태와 막힌 이유, Claim 상태, 출력 위치, 미확인 제작 경고 |
| 15 | Crafter `Open Crafter` | 그 블록의 **진짜 바닐라 Crafter 창**을 엽니다. |

- **Open Crafter:** 살아 있는 블록의 인벤토리로 `openInventory`를 호출합니다. Paper 26.3-205에서 이 호출은 `player.openMenu(blockEntity)`이고, 바닐라 `CrafterBlock#useWithoutItem`과 같은 경로입니다(바이트코드 확인). 가상 인벤토리가 아니라 실제 `CrafterMenu`이므로 칸 잠금, 호퍼, 레드스톤, 블록 잠금(lock) 확인이 모두 바닐라 그대로입니다. 메뉴는 클릭 다음 tick에 닫히고 열립니다.
- **기존 플레이 보호:** Shift+우클릭은 바닐라 그대로입니다(블록 설치, 맨손이면 Crafter 열기). 메뉴를 연 클릭의 반대 손 동작은 막습니다. 바닐라도 Crafter를 열면 다른 손으로 아무것도 하지 않기 때문입니다.
- **Claim 보호:** 메뉴 리스너는 HIGH에서 돌고, Claim 보호(LOW)가 막은 클릭은 건드리지 않습니다. 방문자는 메뉴도 Crafter도 열 수 없고, Member는 메뉴와 Crafter는 열 수 있지만 모드는 바꿀 수 없습니다. Open Crafter는 누를 때 Claim 보호와 같은 `PermissionService`의 `OPEN_CONTAINER` 판정을 다시 합니다.
- **권한:** 모드 변경은 누를 때마다 블록의 최신 PDC와 Claim 역할을 다시 읽습니다(Owner·Manager·`gamecore.admin`만). 미확인 제작 표식이 있으면 메뉴에서도 거부합니다.
- **아이템 보호:** 메뉴가 위쪽 인벤토리인 동안 모든 클릭(Shift, 숫자키, 더블클릭, 버리기, 아래쪽 내 인벤토리 포함)과 드래그를 LOWEST에서 취소하고 HIGHEST에서 다시 취소합니다. 동작은 버튼 칸의 일반 좌·우클릭뿐입니다.
- **파괴·언로드:** Crafter가 부서지거나 폭발하면, 또는 청크가 언로드되면 메뉴를 닫습니다. 0.5초마다 열린 메뉴를 다시 그리며, Crafter가 없어졌거나 6블록보다 멀면 닫습니다. 플러그인이 꺼질 때도 모두 닫습니다.
- 기능 플래그가 꺼져 있으면 메뉴도 없습니다(Crafter 우클릭은 바닐라).

## 명령어

명령어는 관리자와 디버깅용 보조 수단으로 남아 있습니다.

바라보는 Crafter(6블록 이내)에 적용합니다. 권한 노드 `gamecore.crafter`(기본 true)가 필요합니다.

| 명령어 | 하는 일 |
|---|---|
| `/crafter compress on` | 모드를 켭니다. Crafter가 활성 Claim 안에 있어야 하고, 그 Claim ID에 묶입니다. |
| `/crafter compress off` | 모드를 끕니다. |
| `/crafter compress status` | 모드, 본밀 개수(`n / 576`과 칸별 개수), 출력 위치를 보여 줍니다. 미확인 제작이 있으면 제작 ID(8자)와 표식 내용도 보여 줍니다. |
| `/crafter compress resolve <제작ID> delivered\|refund` | **`gamecore.admin` 전용.** 미확인 제작을 관리자가 직접 정리합니다(아래). |

미확인 제작 표식이 있는 동안에는 `on`과 `off` 모두 거부됩니다. 정상적인 모드 변경으로 오류 기록이 사라지지 않게 하기 위해서입니다.

세 명령어의 권한은 그 Crafter 위치의 활성 Claim에서 `ClaimIndex.at(...)`과 `ActiveClaim.roleOf(...)`로 판정합니다.

| 역할 | 사용 |
|---|---|
| Claim Owner | 허용 |
| Claim Manager | 허용 |
| Claim Member | 거부 |
| 외부 플레이어(Visitor) | 거부 |
| `gamecore.admin` | 허용 |

Claim 밖 Crafter는 관리자만 볼 수 있고, 켜는 것은 관리자도 할 수 없습니다(모드는 Claim에 묶이므로).

## 동작

| Crafter 상태 | 레드스톤 신호 |
|---|---|
| 모드 꺼짐 | 바닐라. GameCore는 이벤트를 건드리지 않습니다. |
| 모드 켜짐, 576개 미만 | 제작 취소. 재료를 하나도 쓰지 않고 뼈 블록도 나오지 않습니다. |
| 모드 켜짐, 9×64 일반 본밀 | 제작 취소 후 다음 tick에 GameCore가 Condensed Bone Meal 1개를 만듭니다. |
| 모드 켜짐, Claim 만료/다른 Claim | 제작 취소(대기). 새 소유자가 다시 켜야 합니다. |
| 모드 켜짐, 미확인 제작 표식 있음 | 제작 취소(대기). `off` 후 다시 `on` 해야 합니다. |

모드를 켠 Crafter는 다른 레시피도 만들지 않습니다(전용 압축기). 커스텀 아이템과 응축 아이템은 576개에 포함되지 않고, 모루로 이름만 바꾼 바닐라 본밀은 포함됩니다(`CondensedRecipe`와 같은 판정).

### 이벤트 순서

1. `CompressionItemGuard` (LOW): 격자에 응축 아이템이 있으면 취소합니다(기존 동작 그대로).
2. `CrafterCompressionListener#onCraft` (**HIGH**, `ignoreCancelled`): 모드가 있으면 `setCancelled(true)`만 합니다. 결과나 재료는 바꾸지 않습니다. 격자가 576이면 MONITOR용으로 기록합니다.
3. `CrafterCompressionListener#onCraftMonitor` (**MONITOR**): 이벤트를 **읽기만** 합니다. HIGH에서 준비됨으로 기록됐고 아직 취소 상태이면 다음 tick 작업을 예약합니다. 그 사이 다른 플러그인이 취소를 풀었다면 바닐라 제작이 일어나고 GameCore는 아무것도 만들지 않습니다.
4. 다음 tick: 청크 로드, 블록이 Crafter인지, 모드, Claim(켤 때 묶인 Claim이 지금도 그 자리에서 활성인지), 미확인 표식, 9칸 내용, 출력 공간을 **모두 다시 확인**한 뒤에만 제작합니다.

같은 Crafter는 한 번에 하나만 예약됩니다. 다음 tick 전에 레드스톤 클록이 여러 번 신호를 줘도 제작은 한 번이고, 제작 후에는 격자가 비어 있으므로 다음 신호는 대기합니다.

### 출력

Crafter가 바라보는 면(방향의 앞부분, 예: `NORTH_UP` → 북쪽)으로 내보냅니다.

- 상자(갇힌 상자 포함), 통, 셜커 상자, 호퍼, 드로퍼: 그 안에 넣습니다. **가득 차 있으면 제작하지 않고 재료를 그대로 둡니다.** 바닐라는 넘치는 결과를 바닥에 떨어뜨리지만, 576개짜리 아이템이 사라질 위험을 피하려고 다르게 했습니다.
- 그 밖의 컨테이너(화로, 양조기, 디스펜서, 다른 Crafter 등)나 아직 로드되지 않은 청크: 제작하지 않고 대기합니다.
- 컨테이너가 아닌 블록: 바닐라처럼 그 자리에 아이템으로 떨어뜨립니다.
- 엔티티 컨테이너(호퍼 카트 등)에는 넣지 않습니다. 그 자리에 떨어뜨립니다.

## 복제·손실 방지 (`CrafterCompressionCraft`)

결과가 도착했는지는 **출력의 Condensed Bone Meal 개수를 제작 전후로 세어** 판단합니다. 지급 호출이 정상 반환했는지는 기준이 아닙니다.

1. 격자가 9×64가 아니면 아무것도 하지 않습니다(`NOT_READY`).
2. 출력에 공간이 없으면 아무것도 하지 않습니다(`OUTPUT_FULL`).
3. 출력 개수 `before`를 셉니다. 실패하면 아무것도 하지 않습니다(`NOT_STARTED`).
4. 격자를 비우고 **미확인 제작 표식**(PDC `gamecore:crafter_compression_pending`)을 쓰는 일을 **블록 상태 사본 하나의 `update` 한 번**으로 합니다. 둘은 같이 바뀌거나 같이 안 바뀝니다.
5. 결과 1개를 지급합니다. 예외가 나도 계속 진행합니다.
6. 출력 개수 `after`를 다시 셉니다.
   - `after == before + 1`: **제작 완료.** 지급 중 예외가 났어도(일부 성공 후 예외) 격자를 되돌리지 않습니다. 표식을 지웁니다.
   - `after == before`: 도착하지 않았으므로 격자가 **아직 비어 있을 때만** 576개를 되돌리고 표식을 지웁니다(`RESTORED`).
   - 그 밖(개수를 읽을 수 없음, 2개 이상 늘어남, 되돌리기 실패): **되돌리지 않고 표식을 남깁니다**(`UNCONFIRMED`, SEVERE 로그). 잃어버린 제작은 수동으로 보상할 수 있지만, 복제된 아이템은 찾아낼 수 없기 때문입니다.

### 블록 쓰기 (Paper 26.3-205 확인)

격자 비우기·되돌리기·표식 제거는 모두 `block.getState()` 사본을 고친 뒤 `update(false, false)` 한 번으로 씁니다. Paper 26.3-205 서버 jar의 바이트코드로 확인한 동작은 다음과 같습니다.

- `CraftBlockState.update(false, …)`: 블록 종류가 바뀌었으면 아무것도 쓰지 않고 `false`.
- `CraftBlockEntityState.update`: 사본 블록 엔티티를 `saveWithFullMetadata`로 저장한 NBT를 live 블록 엔티티에 `loadWithComponents`로 한 번에 적용하고 `setChanged()`로 청크를 저장 대상으로 표시합니다.
- `BlockEntity.loadAdditional`: PDC를 `clear()`한 뒤 `PublicBukkitValues`를 다시 읽습니다. 사본에서 지운 키는 live에서도 지워집니다.
- `CrafterBlockEntity.loadAdditional`: `items`를 빈 목록으로 새로 만든 뒤 읽으므로 비운 칸은 live에서도 비고, 비활성 칸·triggered·crafting ticks도 사본 그대로 다시 읽습니다.

그래서 인벤토리와 PDC는 한 번의 load로 함께 바뀝니다. 다만 `update`는 블록 엔티티가 없을 때도 `true`를 돌려주므로, 매번 live Crafter를 다시 읽어 실제로 반영됐는지 확인합니다. 비우기 직전에는 사본에 576개가 그대로 있는지, 표식이 없는지도 다시 확인합니다.

### 충돌(크래시)에 대해

이 과정은 메인 스레드에서 한 번에 실행되지만, 그것만으로 **크래시까지 원자적이라고 가정하지 않습니다.** 출력 상자가 다른 청크에 있거나 두 청크 저장 사이에 서버가 죽으면 저장된 상태가 어긋날 수 있습니다. 그래서 격자를 비우는 순간 표식을 같은 저장 단위(Crafter 블록 엔티티)에 남깁니다.

- 청크가 로드될 때(그리고 기능 시작 시 이미 로드된 청크) 표식이 남은 Crafter를 WARNING으로 기록합니다. 표식에는 제작 ID, 시각, 출력 위치, 제작 전 출력 개수가 들어 있습니다.
- 표식이 있는 Crafter는 압축하지 않고, **자동으로 다시 시도하지도 않습니다.** 재료가 다시 채워지고 레드스톤 신호가 계속 와도 대기합니다.
- `/crafter compress on`/`off`로는 표식을 지울 수 없습니다(Owner·Manager·관리자 모두).
- 관리자가 `status`로 제작 ID와 출력 위치를 확인하고 출력을 직접 본 뒤 정리합니다.
  - `resolve <ID> delivered`: Condensed Bone Meal이 출력에 있음 → 표식만 지웁니다.
  - `resolve <ID> refund`: 없음 → 비어 있는 격자에 본밀 9×64를 되돌리고 표식을 지웁니다(한 번의 `update`). 격자가 비어 있지 않으면 거부합니다.
  - ID는 표식의 제작 ID 앞 8자 이상이어야 하고, 그 사이 표식이 바뀌었으면 거부합니다. 손상된 표식은 `damaged`로 지정합니다. 정리 내용은 WARNING 로그로 남습니다.
- 정리한 뒤 모드는 그대로 켜져 있어 다음 신호부터 다시 압축합니다.
- **표식이 있는 Crafter는 없앨 수 없습니다** (`CrafterPendingGuard`). 표식이 보상 근거의 유일한 기록이기 때문입니다.
  - 플레이어 파괴(`BlockBreakEvent`)는 관리자 포함 누구든 취소되고 안내 메시지가 나옵니다.
  - 폭발(`EntityExplodeEvent`, `BlockExplodeEvent`)은 그 Crafter만 폭발 목록에서 빼고, 나머지 블록은 그대로 부서집니다.
  - 위더 등의 블록 변경(`EntityChangeBlockEvent`)도 막습니다.
  - LOW에서 먼저 막고 HIGHEST에서 다시 막습니다. `resolve` 뒤에는 정상적으로 부서집니다.
  - 표식이 없는 Crafter(모드 켜짐 포함)는 건드리지 않습니다. `/setblock` 같은 관리자 명령은 막지 않습니다.

예약된 제작 자체는 메모리에만 있습니다. 재시작, 청크 언로드, 플러그인 비활성화 때 사라지지만 격자는 그때까지 비워지지 않았으므로 재료는 그대로 남고, 다음 신호에 제작됩니다.

## 테스트

자동 테스트(서버 없이):

- `CrafterCompressionCraftTest`: 정상 제작, 63개/빈칸/커스텀/다른 재료, 가득 찬 출력, 지급 전 예외(복구), **지급 성공 후 예외(복제 없음)**, 조용히 사라진 결과(복구), 지급 후 개수 확인 불가(되돌리지 않음), 2개 증가, 지급 중 격자 재충전(덮어쓰지 않음), 되돌리기 예외, 비우기 실패/예외, 표식 제거 실패. 모든 경우에 "격자 본밀 + 576×출력" ≤ 576, 결과가 확정된 경우에는 = 576을 확인합니다.
- `CrafterCompressionScenarioTest`: 실제 판정·대기열·제작 코드로 레드스톤 반복 신호, 호퍼가 한 개씩 고르게 채우며 매번 신호, 가득 찬 상자, 신호와 다음 tick 사이 청크 언로드·재시작, 크래시 후 표식, 다른 플러그인의 취소 해제, 다음 tick 재검증(모드 꺼짐, Claim 만료, 다른 Claim, 재료 변경).
- `CrafterOutputTest`: 실제 출력 코드(`CrafterBlocks.store`, `drop`)로 상자 삽입, 기존 스택에 들어간 뒤 예외, 삽입 전 예외, 가득 찬 상자, 바닥 드롭 성공·스폰 취소(복구)·드롭 예외(재시도·복구 없음).
- `CrafterCompressionTest`: 기능 플래그(기본 false, 배포 config도 false), 판정표, Claim 바인딩, 명령어 권한(Owner·Manager·관리자 허용, Member·외부 거부, 실제 `ActiveClaim.roleOf`로 Manager 추가·삭제 포함), Crafter 방향 12가지, PDC 저장/재로드 읽기, 손상된 값, HIGH 취소와 MONITOR 읽기 전용, 리스너 우선순위.

실제 서버에서 확인할 것(자동 테스트로는 확인하지 못함):

- `compression.crafter.enabled: true`로 켜고 `/crafter compress on|off|status`, 소유자가 아닌 플레이어 거부.
- 호퍼로 공급하며 레드스톤 클록: 576개 전에는 뼈 블록이 나오지 않고 재료가 줄지 않는지, 576개에서 Condensed Bone Meal 1개.
- 상자 가득 참, 상자 없음(바닥 드롭), 화로 앞(대기), 큰 상자.
- 청크 언로드/재로드와 서버 재시작 뒤 모드 유지(`status`), 일반 Crafter의 바닐라 동작.
- 블록 상태 `update`가 Crafter의 인벤토리와 PDC를 한 번에 반영하는지.
