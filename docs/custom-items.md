# 커스텀 아이템 (GC-004)

GameCore의 모든 커스텀 아이템(응축 자원, Terminal Frame, Auto-Sell Terminal, 산업 장치, 전설 장비 등)이 함께 쓰는 식별 시스템입니다. 코드는 `com.ourserver.gamecore.common.item`에 있습니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `CustomItemDefinition` | 아이템 정의. 식별에 쓰는 `id`, `baseMaterial`, `version`과 보이기만 하는 `appearance` |
| `CustomItemAppearance` | 생성 시 적용하는 이름(`item_name`)과 Lore. 식별에는 쓰지 않음 |
| `CustomItemRegistry` | 정의를 모아 동결한 읽기 전용 레지스트리. 중복 ID 등록을 거부 |
| `CustomItemProvider` | 기능 모듈이 자기 아이템 정의를 등록하는 인터페이스 |
| `CustomItemFactory` | 정의대로 `ItemStack`을 만들고, PDC를 쓰고, 생성 직후 다시 판정해 `Valid`인지 확인 |
| `CustomItemIdentifier` | PDC 기록(`apply`)과 판정(`identify`) |
| `CustomItemIdentification` | 판정 결과 7가지 |
| `CustomItems` | 위 서비스를 묶은 객체. `GameCore#customItems()`로 얻음 |

## ID 명명 규칙

- 형식: `[a-z][a-z0-9_]{0,63}`. 영문 소문자로 시작하고, 소문자·숫자·밑줄만 쓰며, 최대 64자입니다.
- 이름은 `<종류>_<자원>`처럼 영어 snake_case로 짓습니다. 예: `condensed_iron`, `condensed_bone_meal`, `terminal_frame`, `auto_sell_terminal`
- PDC에는 `gamecore:item_id`(문자열)와 `gamecore:item_version`(정수) 두 키로 저장됩니다. 키의 네임스페이스는 플러그인 이름에서 나옵니다. 그래서 ID 자체에는 `gamecore:`를 붙이지 않습니다.
- **한 번 배포한 ID는 바꾸지 않고, 다른 아이템에 재사용하지 않습니다.** ID를 바꾸면 이미 지급된 아이템이 모두 `Unregistered`가 됩니다. 아이템을 없앨 때도 ID는 비워 둡니다.
- `test_` 접두사는 개발용 테스트 아이템 전용입니다. 정식 아이템에 쓰지 않습니다.

## 버전 관리

- 새 아이템은 버전 1로 시작합니다.
- **아이템에 저장된 데이터의 의미가 바뀔 때만** 버전을 올립니다. 예: 같은 ID의 원본 환산량이나 동작 규칙이 바뀌어 예전 아이템과 구분해야 할 때
- 이름·Lore만 바꿀 때는 버전을 올리지 않습니다. 이미 지급된 아이템은 예전 이름·Lore를 그대로 가지고 있으며, 판정 결과는 그대로 `Valid`입니다.
- 판정 규칙:
  - 저장 버전 = 현재 버전 → `Valid`
  - 1 ≤ 저장 버전 < 현재 버전 → `Outdated`. 받아들일지, 거절할지, 새 버전으로 바꿀지는 **사용하는 모듈이 정합니다**
  - 버전 없음, 1 미만, 현재 버전보다 높음 → `InvalidVersion`. 항상 거절합니다
- 버전을 낮추지 않습니다.

## 등록 시점과 동결

모든 등록은 `GameCore#onEnable` 안에서 다음 순서로 한 번만 일어납니다.

1. **수집:** `GameCore`가 정해진 순서로 각 모듈의 `CustomItemProvider`를 호출합니다. 모듈 사이에 ID가 겹치면 예외가 나서 플러그인 시작이 실패합니다.
2. **동결:** 레지스트리를 한 번 만들고, 그 뒤로는 등록할 수 없습니다.
3. **연결:** `CustomItemIdentifier`와 `CustomItemFactory`를 만들어 `CustomItems`로 묶습니다.
4. **사용:** 명령어, 리스너, 기능 모듈이 생성자로 `CustomItems`를 받습니다.

static 필드나 싱글턴은 쓰지 않습니다. `CustomItems`는 `GameCore`가 하나만 들고 있고, 플러그인이 꺼지면 버립니다.

## 새 커스텀 아이템 등록하기

1. 모듈 안에 정의를 상수로 둡니다.

   ```java
   public static final CustomItemDefinition CONDENSED_IRON = new CustomItemDefinition(
           "condensed_iron", Material.IRON_BLOCK, 1,
           CustomItemAppearance.of(
                   Component.text("Condensed Iron", NamedTextColor.WHITE),
                   Component.text("Iron Ingot 576개", NamedTextColor.GRAY)
                           .decoration(TextDecoration.ITALIC, false)));
   ```

2. 모듈의 정의를 등록하는 provider를 만듭니다.

   ```java
   public static void registerItems(CustomItemRegistry.Builder builder) {
       builder.register(CONDENSED_IRON);
   }
   ```

3. `GameCore#onEnable`의 provider 목록에 추가합니다.

   ```java
   itemProviders.add(CompressionItems::registerItems);
   ```

4. 정의를 확인하는 JUnit 테스트를 추가합니다. 예: ID, 재료, 버전, 다른 아이템과 ID가 겹치지 않는지

## Compression·Terminal에서 사용하기

모듈은 생성자로 `CustomItems`를 받습니다.

```java
public final class CompressionModule {
    private final CustomItems items;

    public CompressionModule(CustomItems items) {
        this.items = items;
    }

    // 제작 결과물
    ItemStack craftResult() {
        return items.factory().create(CompressionItems.CONDENSED_IRON);
    }

    // 판매·제작 재료 검사
    boolean isCondensedIron(ItemStack stack) {
        return items.identifier().identify(stack) instanceof CustomItemIdentification.Valid valid
                && valid.definition() == CompressionItems.CONDENSED_IRON;
    }
}
```

주의할 점:

- **커스텀 아이템인지는 반드시 `identify()`로 판단합니다.** 표시 이름이나 `getType()`만으로 판단하지 않습니다. `getType() == IRON_BLOCK`이면 일반 철 블록도 통과합니다.
- 반대로 일반 자원을 셀 때는 `identify()`가 `NotCustom`인 아이템만 원본으로 셉니다. 그렇지 않으면 커스텀 아이템이 같은 재료의 일반 아이템으로 계산됩니다.
- `ItemStack` 생성과 판정은 메인 스레드에서 합니다. 비동기 작업에는 판정 결과(ID, 개수)만 넘깁니다.
- `Outdated`를 어떻게 처리할지는 모듈마다 정하고, 모듈 문서에 적습니다.

## 보장 범위

[README의 식별 범위](../README.md#식별-범위)를 참고합니다. 요약하면 이렇습니다.

- 모루 이름 변경 같은 일반적인 위조는 막습니다.
- OP, 크리에이티브 모드, 다른 플러그인이 쓴 PDC 값과, 정상 아이템을 복제한 것은 구분하지 않습니다.

## 개발용 테스트 명령어

`/gamecore item give|inspect`와 `test_custom_item`은 [README](../README.md#커스텀-아이템-테스트-명령어-개발용)를 참고합니다. 정식 게임 명령어가 아닙니다.
