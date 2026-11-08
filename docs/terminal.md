# 터미널 (GC-303)

Auto-Sell Terminal과 그 재료를 다루는 `terminal` 패키지의 문서입니다. 지금은 첫 단계인 **Terminal Frame** 제작(GC-303)만 있습니다. Auto-Sell Terminal 제작(GC-304), 27칸 재고와 호퍼(GC-305), 판매 주기(GC-306)는 아직 없습니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `TerminalItems` | 터미널 아이템 정의(`terminal_frame`)와 provider. `isTerminalItem`으로 터미널 아이템인지 판정 |
| `TerminalFrameRecipe` | Terminal Frame 레시피 모양·재료와 재료 규칙(서버 없이 테스트하는 순수 데이터) |
| `TerminalFrameCraftListener` | 레시피 격자에 커스텀 아이템이 있으면 제작을 막음 |
| `TerminalItemGuard` | Terminal Frame을 바닐라 방식으로 쓰지 못하게 막음 |
| `TerminalModule` | 리스너 등록, 레시피 추가(`onEnable`)와 제거(`onDisable`) |

## Terminal Frame

- **ID:** `terminal_frame`, 버전 1
- **기본 재료:** `IRON_BARS`
- **이름:** Terminal Frame
- **Lore:** Auto-Sell Terminal 재료
- **용도:** Condensed Bone Meal과 합쳐 Auto-Sell Terminal을 만드는 재료입니다(GC-304, 아직 없음).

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

### 막는 행동 (`TerminalItemGuard`)

`TerminalItems.isTerminalItem`이 참인 아이템, 즉 `Valid`뿐 아니라 `Outdated`, `InvalidVersion`, `MaterialMismatch`인 Terminal Frame도 막습니다.

| 행동 | 처리 |
|---|---|
| 블록으로 설치 | 취소. 설치된 블록에는 PDC가 남지 않아 쇠창살이 되기 때문 |
| 바닐라 제작(작업대, 2×2, Crafter) | 격자에 있으면 결과 없음, 가져가기 취소 |
| 디스펜서·드로퍼 | 허용. 쇠창살은 아이템으로 떨어질 뿐 소비되지 않음 |

- **나중에 바꿔야 할 곳:** Auto-Sell Terminal 레시피(GC-304)는 Terminal Frame과 Condensed Bone Meal을 재료로 씁니다. 그때 `TerminalItemGuard`와 `CompressionItemGuard`의 제작 차단에 그 레시피 예외를 추가해야 합니다.

## 레시피 등록과 제거

- `TerminalModule.enable()`이 `onEnable`에서 레시피를 추가합니다. 같은 키의 레시피가 남아 있으면 먼저 지웁니다. 추가에 실패하면 예외가 나서 플러그인 시작이 실패합니다.
- 리스너는 플러그인이 꺼질 때 서버가 해제하지만 레시피는 남으므로, `onDisable`에서 `TerminalModule.disable()`이 지웁니다. 시작 도중 실패해도 `onDisable`에서 지워지도록 `GameCore`는 모듈을 끝까지 들고 있습니다.

## 테스트

- **JUnit:** 아이템 정의와 판정(`TerminalItemsTest`), 레시피 모양·재료·재료 규칙(`TerminalFrameRecipeTest`)
- **실제 서버 테스트:** Paper 26.3 build 240에서 1번과 9번을 확인했습니다(콘솔에서 시작 → `stop` → 다시 시작). 레시피 추가가 실패하면 시작이 실패하므로, 두 번 모두 오류 없이 켜진 것이 레시피가 추가됐다는 뜻입니다. 2~8번은 플레이어가 직접 해야 해서 아직 확인하지 않았습니다.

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

6번에 쓸 철 블록은 OP가 PDC를 직접 써서 만듭니다. 판정은 `Unregistered`(커스텀 아이템)입니다.

```
/give @s iron_block[custom_data={PublicBukkitValues:{"gamecore:item_id":"condensed_iron","gamecore:item_version":1}}]
```
