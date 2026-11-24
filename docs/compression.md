# 응축 (GC-301, GC-302)

원본 자원을 묶어 하나의 응축 아이템으로 만드는 시스템입니다. 코드는 `com.ourserver.gamecore.compression`에 있습니다.

GC-301은 데이터 구조, 아이템 등록, 응축 아이템 보호까지입니다. GC-302는 작업대에서 Condensed Bone Meal을 만드는 기능입니다([작업대 제작](#작업대-제작-gc-302)). 판매 정산은 지갑·판매 기능(GC-201 이후)에서 다룹니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `CompressionTier` | Tier 1·2·3과 원본 환산량 |
| `CompressionResource` | 응축할 수 있는 자원 11종, 원본 재료, 최대 Tier |
| `CompressionVariant` | 자원 × Tier 한 조합. `ENABLED`가 서버에서 실제로 쓰는 조합 목록 |
| `CompressionItems` | 활성화된 조합의 커스텀 아이템 정의와 `CustomItemProvider` |
| `CompressionRegistry` | 응축 아이템 ID나 판정 결과로부터 (자원, Tier) 조회 |
| `CompressionItemGuard` | 응축 아이템이 바닐라 방식으로 소비되지 않게 막는 리스너 |
| `CondensedRecipe`, `MatrixSlot` | 작업대 9칸이 응축 레시피와 맞는지 판정하는 순수 로직 (GC-302) |
| `CondensedCraft` | 다시 판정 → 공간 확인 → 9칸 비우기 → 지급 → 실패 시 되돌리기 순서로 제작 한 번을 실행 (GC-302) |
| `CompressionCraftListener` | 결과 미리보기, 결과 칸 클릭 취소, 다음 tick 제작 예약 (GC-302) |
| `CompressionModule` | 위 리스너를 서버에 등록 |

## Tier와 원본 환산량

| Tier | 재료 | 원본 환산량 | 활성화 |
|---|---|---|---|
| Tier 1 | 원본 576개 | 576 | ✅ |
| Tier 2 | Tier 1 576개 | 331,776 | ❌ |
| Tier 3 | Tier 2 4개 + 보스 재료 | 1,327,104 + 보스 재료 | ❌ |

- 환산량은 숫자로 적지 않고 "재료 개수 × 아래 Tier의 환산량"으로 계산합니다(`CompressionTier.rawAmount()`). 보스 재료는 원본 환산량에 들어가지 않습니다.
- 역응축(응축 아이템을 원본으로 되돌리기)은 없습니다.
- 이번 베타에서 활성화된 Tier는 1뿐입니다.

## 자원 11종

| 최대 Tier | 자원 | 원본 재료 (`Material`) |
|---|---|---|
| 3 | 철, 금, 에메랄드 | `IRON_INGOT`, `GOLD_INGOT`, `EMERALD` |
| 2 | 슬라임볼, 레드스톤, 구리 | `SLIME_BALL`, `REDSTONE`, `COPPER_INGOT` |
| 1 | 본밀, 켈프, 대나무, 선인장, 조약돌 | `BONE_MEAL`, `KELP`, `BAMBOO`, `CACTUS`, `COBBLESTONE` |

- 최대 Tier를 넘는 조합(예: 본밀 Tier 2)은 `CompressionVariant`를 만들 때 거부됩니다.
- 구리는 주괴, 켈프는 말리지 않은 켈프, 레드스톤은 가루로 정했습니다. GDD에 아이템 이름만 있어서 정한 값이며, 판매 정산 기준이 되므로 기획이 바뀌면 함께 고칩니다.

## 활성화된 조합

`CompressionVariant.ENABLED`에 있는 조합만 커스텀 아이템으로 등록되고 서버에 존재합니다. 첫 베타는 하나입니다.

| 조합 | 아이템 ID | 기본 재료 | 버전 | 외형 |
|---|---|---|---|---|
| 본밀 × Tier 1 | `condensed_bone_meal` | `BONE_MEAL` | 1 | 이름 "Condensed Bone Meal", Lore "원본 본밀 576개", 반짝임 효과 |

다른 자원이나 Tier를 켤 때는 `ENABLED`에 조합을 추가하고, `CompressionItems`에 그 아이템 정의를 추가합니다. `ENABLED`에 있는데 정의가 없으면 플러그인 시작 시 예외가 납니다.

## 아이템 ID 규칙

- Tier 1: `condensed_<자원>`. 자원 이름은 `CompressionResource`의 영어 이름을 소문자로 바꾼 것입니다(예: `condensed_bone_meal`, `condensed_iron`).
- **Tier 2·3의 ID 규칙은 아직 정하지 않았습니다.** `CompressionItems.idFor()`는 Tier 2·3을 요청하면 예외를 냅니다. 정할 때는 한 번 배포한 ID는 바꿀 수 없다는 점(`docs/custom-items.md`)을 고려합니다.
- 공통 규칙(형식, PDC 키, 버전 관리)은 [docs/custom-items.md](custom-items.md)를 따릅니다.

## 응축 아이템 판정

`CompressionRegistry.isCondensedItem()`은 GC-004의 판정 결과로 응축 아이템인지 정합니다. 아이템의 이름이나 Lore는 보지 않습니다.

| 판정 결과 | 응축 아이템으로 봄 | 이유 |
|---|---|---|
| `Valid` | ✅ | 정상 아이템 |
| `Outdated`, `InvalidVersion`, `MaterialMismatch` | ✅ | 손상됐거나 예전 버전이어도 원본 576개의 가치가 걸려 있어 바닐라 아이템처럼 소비되면 안 됨 |
| `NotCustom`, `Malformed`, `Unregistered` | ❌ | GameCore가 만든 응축 아이템이 아님 |
| 다른 모듈의 `Valid` (예: `test_custom_item`) | ❌ | 응축 아이템이 아님 |

조회는 정의 객체가 아니라 **ID**로 합니다. PDC에 저장되는 것이 ID이기 때문입니다.

## 금지 행동

Condensed Bone Meal은 기본 재료가 `BONE_MEAL`이라, 막지 않으면 본밀 1개처럼 쓰여 576개의 가치가 사라집니다. `CompressionItemGuard`는 **응축 아이템만** 아래 행동을 막고, 바닐라 아이템과 다른 커스텀 아이템은 건드리지 않습니다.

| 막는 행동 | 이벤트 | 처리 |
|---|---|---|
| 비료로 사용 | `PlayerInteractEvent` | 주 손·보조 손의 아이템 사용만 거부(`setUseItemInHand(DENY)`). 들고 있어도 상자 열기 같은 블록 상호작용은 됨 |
| 디스펜서 발사 | `BlockDispenseEvent` | 디스펜서만 취소하고 아이템은 디스펜서에 남음. 드로퍼는 아이템을 옮기기만 하므로 허용 |
| 바닐라 제작 재료 | `PrepareItemCraftEvent` | 작업대와 인벤토리 2×2 모두. 재료에 응축 아이템이 있으면 결과 칸을 비움(뼈 블록, 흰색 염료 등) |
| (보조) 제작 확정 | `CraftItemEvent` | 결과가 그래도 나왔다면 가져가기를 취소 |
| Crafter | `CrafterCraftEvent` | 이벤트에 재료 목록이 없어 Crafter 블록의 인벤토리를 읽고, 응축 아이템이 있으면 취소 |

- **`BlockFertilizeEvent`는 쓰지 않습니다.** 어떤 아이템으로 비료를 줬는지 알려 주지 않아서 응축 아이템인지 판단할 수 없습니다. `PlayerInteractEvent`에서 사용 자체를 막고, 실제 서버에서 아이템 개수가 줄지 않는 것을 확인했습니다.
- 크리에이티브 모드와 OP 명령어로 만든 아이템은 GC-004와 같이 보호 범위 밖입니다.
- **GameCore 레시피 예외:** 작업대·2×2 제작 차단은 GameCore 레시피(키 네임스페이스 `gamecore`)를 통과시킵니다. Auto-Sell Terminal 레시피(GC-304)가 Condensed Bone Meal을 재료로 쓰기 때문입니다. 그 대신 GameCore 레시피는 자기 재료를 직접 확인합니다. Crafter에는 예외가 없습니다. 자세한 내용은 [docs/terminal.md](terminal.md#gamecore-레시피-예외)에 있습니다.

## 작업대 제작 (GC-302)

### 레시피

작업대 3×3의 **9칸 모두에 바닐라 본밀이 정확히 64개씩(576개)** 있으면 Condensed Bone Meal 1개가 나옵니다.

- 칸당 개수는 Tier 1 투입량을 9로 나눈 값입니다(`CompressionTier.TIER_1.inputAmount() / 9`).
- 이 조합에서만 바닐라 뼈 블록 레시피보다 응축이 우선합니다. 그 밖의 배치(한 칸이라도 63개 이하, 빈 칸, 다른 재료, 인벤토리 2×2)는 바닐라 결과가 그대로 나옵니다. 9×63으로 Shift 클릭하면 바닐라대로 뼈 블록 63개가 만들어집니다.
- 재료는 GC-004 판정이 `NotCustom`인 바닐라 본밀만 인정합니다. 모루로 이름만 바꾼 바닐라 본밀은 원본으로 인정하고, 응축 아이템이나 다른 커스텀 아이템은 손상된 것까지 모두 인정하지 않습니다.
- 레시피 책에는 나오지 않습니다. 일반 Crafter(자동 제작기)는 응축 아이템을 재료로 쓰는 것만 막고(위 금지 행동), 9×64 본밀은 바닐라대로 뼈 블록을 만듭니다. Compression Mode를 켠 Crafter만 응축합니다(GC-301, [docs/crafter-compression.md](crafter-compression.md), 기본 꺼짐).

### 제작 흐름

1. **미리보기** (`PrepareItemCraftEvent`, HIGH): 9칸이 레시피와 맞으면 결과 칸을 Condensed Bone Meal로 바꿉니다. 금지 행동 리스너(LOW)는 재료에 응축 아이템이 있을 때만 결과를 비우고, 그때는 이 레시피가 맞지 않으므로 둘이 부딪히지 않습니다.
2. **클릭** (`CraftItemEvent`): 결과가 Condensed Bone Meal이면 이벤트를 **항상 취소**합니다. 바닐라에 맡기면 칸마다 64개가 아니라 1개씩만 가져가기 때문입니다. 지원하는 클릭이면 다음 tick 작업을 예약합니다.
3. **다음 tick 작업** (메인 스레드에서 한 번에, `CondensedCraft`)
   1. 플레이어가 접속해 있고 같은 작업대 창이 열려 있는지 확인합니다. 플레이어는 UUID로 다시 찾습니다.
   2. 9칸을 다시 판정합니다. 맞지 않으면 아무것도 하지 않습니다.
   3. 결과를 놓을 자리가 있는지 확인합니다.
   4. 9칸의 원래 내용을 복사해 두고 비웁니다.
   5. 결과를 지급합니다. 실패하거나 예외가 나면 9칸을 원래대로 되돌립니다.
   6. 결과 칸을 다시 계산하고 `updateInventory()`로 클라이언트 화면을 맞춥니다.

다음 tick으로 미루는 이유는 두 가지입니다. 취소된 클릭 안에서 인벤토리를 바꾸면 클라이언트 화면이 서버와 어긋날 수 있고, 그 사이에 창을 닫거나 다시 클릭한 경우를 다시 확인한 뒤 실행하기 위해서입니다.

### 클릭 방식

| 클릭 | 처리 |
|---|---|
| 왼쪽·오른쪽 클릭 | 커서가 비었거나, 같은 Condensed Bone Meal이 64개 미만일 때만 제작해 커서로 줌 |
| Shift + 왼쪽·오른쪽 클릭 | 인벤토리 저장 칸(갑옷·보조 손 제외)에 빈 칸이나 덜 찬 같은 아이템 칸이 있을 때만 제작 |
| 숫자 키, F, Q·Ctrl+Q, 가운데 클릭, 더블 클릭 | 취소만 하고 제작하지 않음. 재료 그대로 |
| 연타, 같은 tick의 중복 클릭 | 작업이 여러 번 예약되지만, 두 번째부터는 다시 판정할 때 9칸이 비어 있어 아무것도 하지 않음 |
| 예약 직후 창 닫기·접속 종료 | 작업을 중단함. 재료는 바닐라 동작대로 플레이어에게 돌아감 |

- 자리가 없으면 재료를 소비하지 않고, 결과를 바닥에 떨어뜨리지 않습니다.
- 칸당 최대 64개이고 정확히 64개를 요구하므로, 한 번 채우면 1회만 만들 수 있습니다.
- **보조 방어:** `InventoryClickEvent`에서도 결과 칸에 Condensed Bone Meal이 떠 있으면 모든 클릭을 취소합니다(아래 R4). 실제 제작은 `CraftItemEvent` 처리에서만 하므로, 제작 이벤트가 오지 않는 클릭이 있어도 제작이 안 될 뿐 복제·유실은 생기지 않습니다.
- 크리에이티브 모드의 가운데 클릭 복사는 막지 않습니다(OP·크리에이티브는 보호 범위 밖).

### 위험 (R1~R4)

이 기능은 한 tick 안에서 메모리상으로만 처리하고 DB를 쓰지 않습니다. 서버가 강제 종료될 때의 **완전한 원자성은 보장하지 않지만, 이 플러그인의 처리가 새로운 복제·유실 경로를 만들지는 않습니다.** 아래는 바닐라에도 있는 위험입니다.

| 위험 | 내용 | 수준 | 대응 |
|---|---|---|---|
| R1. 저장 시점 차이로 인한 복제 | 플레이어 데이터와 월드(상자) 데이터는 다른 시점에 다른 파일로 저장됩니다. 한쪽만 저장된 상태에서 서버가 꺼지면 복제나 유실이 생길 수 있고, 플러그인이 막을 수 없습니다 | 중간 | 정기 백업, 강제 종료를 운영 사고로 관리, GC-308(Crash Recovery)에서 다시 다룸 |
| R2. 마지막 저장 이후 진행 손실 | 강제 종료하면 마지막 자동 저장 이후의 제작이 재료와 결과 모두 되돌아갑니다. 수량은 맞습니다 | 낮음 | 문서화 |
| R3. 작업대 안 재료 유실 | 작업대 칸은 저장되지 않습니다. 재료를 칸에 올려 둔 채 서버가 꺼지면 재료가 사라질 수 있습니다. 바닐라와 같습니다 | 낮음 | 문서화 |
| R4. 이벤트 동작 차이 | 결과 칸의 모든 클릭 방식에서 `CraftItemEvent`가 발생하는지는 서버 구현에 따라 다릅니다 | 중간 | `InventoryClickEvent` 보조 방어, 서버 테스트로 확인 |

## GameCore 연결

응축은 DB, 플레이어 권한, 경제 기능을 쓰지 않습니다(GC-002·GC-003·GC-201과 독립). `GameCore#onEnable`에는 두 줄만 있습니다.

```java
itemProviders.add(CompressionItems::registerItems);   // 레지스트리를 동결하기 전
...
new CompressionModule(this, customItems).enable();     // 동결한 뒤, 기능 모듈 연결 위치
```

DB 시작이 실패하면 GameCore 전체가 비활성화되므로 응축도 함께 꺼집니다.

## 테스트

- **JUnit:** Tier 환산량, 자원 11종과 최대 Tier, 활성화 목록, 아이템 정의와 외형, provider 등록, `CompressionRegistry` 판정, 금지 행동의 판단 로직(디스펜서·드로퍼 구분 포함)
- **실제 서버:** 이벤트 처리는 `ItemStack`이 필요해 JUnit으로 확인할 수 없습니다. 위 금지 행동 5가지와 바닐라 본밀·다른 커스텀 아이템이 정상 동작하는지를 서버에서 확인했습니다(MS-54).
  - 콘솔로 확인할 수 있는 것(디스펜서, 드로퍼, Crafter)은 `item replace`로 PDC를 넣은 본밀을 블록에 넣어 테스트 명령어 없이 확인할 수 있습니다.
  - 플레이어 조작(우클릭, 작업대)은 `debug.item-test-commands`를 켜고 `/gamecore item give condensed_bone_meal`로 받은 아이템으로 확인합니다.
- **GC-302 JUnit:** 9칸 판정과 불일치 이유(`CondensedRecipeTest`), 제작 순서·되돌리기·연타·커서 공간(`CondensedCraftTest`), 클릭 분류와 결과 판정(`CompressionCraftListenerTest`)
- **GC-302 실제 서버 (MS-60):** 서바이벌 모드에서 확인합니다. 본밀은 `/give @s bone_meal 576`, 결과 판정은 들고 `/gamecore item inspect`로 확인합니다. 13개 시나리오를 모두 통과했습니다(Paper 26.3 build 240).

| # | 시나리오 | 예상 결과 | 결과 |
|---|---|---|---|
| 1 | 9×64 배치 | 결과 칸에 Condensed Bone Meal | ✅ |
| 2 | 왼쪽 클릭으로 가져감 | 9칸 비고 커서에 1개, `Valid` | ✅ |
| 3 | Shift 클릭 | 인벤토리로 들어감 | ✅ |
| 4 | Shift 클릭, 인벤토리 가득 참 | 재료 그대로, 떨어뜨리지 않음 | ✅ |
| 5 | 커서에 다른 아이템 / 숫자 키 / F / Q·Ctrl+Q / 가운데 클릭 / 더블 클릭 | 재료 그대로 | ✅ |
| 6 | 한 칸 63개 | 바닐라 뼈 블록 | ✅ |
| 7 | 9×63 Shift 클릭 | 바닐라 뼈 블록 63개 | ✅ |
| 8 | 모루로 이름 바꾼 바닐라 본밀 | 원본으로 인정 | ✅ |
| 9 | 흰색 염료 제작 | 바닐라 그대로 | ✅ |
| 10 | 연타 | 복제 없음 | ✅ |
| 11 | 클릭 직후 창 닫기·접속 종료 | 수량 일치 | ✅ |
| 12 | 제작 직후 강제 종료 후 재시작 | 이 플러그인이 만든 복제·유실 없음(R1~R3 범위) | ✅ |
| 13 | 재료를 올려 둔 채 작업대 닫기 | 재료 반환 | ✅ |
