# 응축 (GC-301)

원본 자원을 묶어 하나의 응축 아이템으로 만드는 시스템의 기반입니다. 코드는 `com.ourserver.gamecore.compression`에 있습니다.

GC-301은 데이터 구조, 아이템 등록, 응축 아이템 보호까지입니다. **작업대에서 실제로 응축 아이템을 만드는 기능은 GC-302**, 판매 정산은 지갑·판매 기능(GC-201 이후)에서 다룹니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `CompressionTier` | Tier 1·2·3과 원본 환산량 |
| `CompressionResource` | 응축할 수 있는 자원 11종, 원본 재료, 최대 Tier |
| `CompressionVariant` | 자원 × Tier 한 조합. `ENABLED`가 서버에서 실제로 쓰는 조합 목록 |
| `CompressionItems` | 활성화된 조합의 커스텀 아이템 정의와 `CustomItemProvider` |
| `CompressionRegistry` | 응축 아이템 ID나 판정 결과로부터 (자원, Tier) 조회 |
| `CompressionItemGuard` | 응축 아이템이 바닐라 방식으로 소비되지 않게 막는 리스너 |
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
