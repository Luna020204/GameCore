# 시장: 판매량, 가격, 판매 (GC-202~)

서버가 자원을 사들이는 시장 기능의 문서입니다. 지금은 **최근 24시간 판매량 집계(GC-202)** 와 **가격 함수·적분 정산(GC-203)** 이 있습니다. 판매 처리와 `/sell`(GC-204)은 아직 없어서, 실제로 돈이 지급되는 판매는 아직 없습니다. 지갑과 원장은 [docs/economy.md](economy.md)를 봅니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `MarketResource` | 서버가 사들이는 자원. 베타는 철(`iron`), 금(`gold`), 본밀(`bone_meal`) |
| `MarketSale` | 판매 한 건의 자원 하나: 거래 ID, 자원, 원본 환산 수량, 판매 시각 |
| `MarketSupply` | 자원별 최근 24시간 판매량(V) 조회와 판매 기록 |
| `MarketSupplyRepository`, `SqliteMarketSupplyRepository` | `market_sales` 테이블 (패키지 내부) |
| `PriceCurve` | 자원 하나의 가격 함수 P(V)와 정확한 적분 Gross(V, q) |
| `MarketSettings` | `config.yml`의 `market.resources`에서 읽은 자원별 가격 곡선 |
| `PricingEngine` | 모든 판매가 쓰는 가격 계산. 곡선으로 금액을 내고 최소 단위로 내림 |
| `DecimalMath` | `BigDecimal` 자연로그 (패키지 내부) |

`EconomyServices.marketSupply()`, `EconomyServices.pricing()`으로 받습니다.

## 24시간 판매량 V (GC-202)

GDD 3.1: 자원별 서버 매입가는 **최근 24시간 동안 서버가 실제로 사들인 원본 환산 수량**으로 움직입니다.

- **세는 것:** 서버 매입이 끝난 판매만 셉니다. 수동 `/sell`과 자동 판매 터미널이 모두 여기에 기록합니다(GC-204, GC-306).
- **세지 않는 것:** 공장 생산량, 창고 재고, 플레이어끼리의 거래(`/ah`), 응축 자체
- **원본 환산:** 수량은 항상 원본 개수입니다. Tier 1 응축 아이템 1개는 576개로 셉니다. 판매 쪽(GC-204)이 환산해서 기록합니다.
- **24시간 경계:** 판매 시각이 지금보다 24시간 **미만** 전인 판매만 셉니다. 정확히 24시간 전 판매는 빠집니다.
- **시각:** UTC epoch 밀리초라서 재시작이나 시간대와 무관합니다. 기록은 DB에 남으므로 재시작 후에도 V가 그대로입니다.

### 사용법

```java
// 표시·견적용: DB 스레드에서 읽음
marketSupply.recentVolume(MarketResource.IRON)
        .thenAcceptAsync(v -> { /* 메인 스레드 */ }, task -> Bukkit.getScheduler().runTask(plugin, task));
```

판매(GC-204)는 패키지 내부 메서드 `volumeAt`과 `record`를 **지급과 같은 `inTransaction` 안에서** 부릅니다.

1. `volumeAt(connection, resource, now)`로 V를 읽음
2. V로 금액을 계산(GC-203)하고 원장에 MINT 기록
3. `record(connection, sale)`로 판매량 기록

트랜잭션은 `BEGIN IMMEDIATE`라 한 번에 하나만 실행되므로, 동시에 팔아도 두 판매가 같은 V 구간을 쓰지 않습니다(GDD 3.2). 지급이 실패하면 판매량 기록도 함께 롤백됩니다.

## 가격 함수와 정산 (GC-203)

GDD 3.1~3.2의 **검토 중인 후보 함수**를 구현했습니다. 함수 모양과 수치는 아직 승인되지 않았습니다(아래 [승인 필요](#승인-필요)).

```
P(V) = clamp(2B / (1 + V/T), L, H)
Gross(V, q) = ∫ P(x) dx  (V부터 V + q까지)
```

| 기호 | 뜻 | 단위 |
|---|---|---|
| V | 판매 직전 최근 24시간 판매량 (GC-202) | 원본 개수 |
| q | 이번 판매 수량. 응축 아이템은 576개씩 | 원본 개수 |
| B | 기준가. V = T일 때 가격, 판매가 없으면 2B | minor/개, 소수 허용 |
| T | 기준 판매량 | 원본 개수, 정수 |
| L, H | 최저가, 최고가. L > 0이라 서버는 항상 무언가를 지급 | minor/개, 소수 허용 |

- **정확한 적분:** 판매 시작 가격 × 수량으로 계산하지 않고, 1000개 단위 같은 구간 근사도 쓰지 않습니다. 곡선 아래 넓이를 그대로 계산합니다. P는 감소 함수라 구간을 최고가(H) 구간, 곡선 구간 `2BT × ln((T+V+q)/(T+V))`, 최저가(L) 구간으로 나눠 더합니다.
- **분할 판매 동치:** 중간에 다른 판매가 없으면 나눠서 팔아도 한 번에 판 것과 금액이 같습니다(테스트로 확인, 반올림 전 기준).
- **반올림:** 금액은 마지막에 한 번 **최소 단위로 내림**합니다. 서버가 없는 소수 금액을 지급하지 않기 위해서입니다. 그래서 1개씩 나눠 팔면 내림이 여러 번 일어나 한 번에 판 것보다 최대 1 minor씩 적을 수 있습니다.
- **소수 계산:** economy 패키지는 `double`·`float`을 쓰지 않으므로 `BigDecimal`(유효숫자 50자리)과 직접 구현한 자연로그를 씁니다.
- **견적은 시장을 바꾸지 않음:** `PricingEngine`은 DB를 읽지도 쓰지도 않는 순수 계산입니다. V는 호출자가 넘깁니다.
- 예: B = 150(=$1.50), T = V = q = 100,000이면 3,000만 × ln 1.5 = 12,163,953.24 minor → **121,639.53 coin**(GDD 예시와 같음).

### 설정 (`market.resources`)

```yaml
market:
  resources:
    iron:
      base-price: 150      # B
      threshold: 100000    # T
      floor-price: 15      # L
      ceiling-price: 300   # H
```

- 자원 키는 `MarketResource.code()`(`iron`, `gold`, `bone_meal`)입니다.
- **설정이 없는 자원은 서버가 사지 않습니다.** 기본 `config.yml`에는 값이 없고 주석으로 된 예시만 있어서, 운영자가 값을 넣기 전에는 아무것도 팔 수 없습니다. 승인되지 않은 수치가 그대로 배포되지 않게 하기 위해서입니다.
- 네 값 중 일부만 있으면 시작 오류입니다(오타로 판매가 조용히 꺼지지 않게).
- 가격은 minor 단위이고 소수점 6자리까지, 0보다 크고 10^15 이하입니다. T는 1 ~ 10^12 정수입니다. L ≤ H여야 합니다. 잘못된 값은 경로와 함께 시작 오류로 알려 주고 GameCore가 꺼집니다.
- YAML은 `0.1`을 2진 부동소수점으로 읽지만, 그 값의 10진 표기(`"0.1"`)를 `BigDecimal`로 씁니다.

### 승인 필요

GDD 3.1: 나머지 자원의 T, 최저·기준·최고가, 정확한 목표 함수는 **베타 구현 전에 승인받아야 합니다.** 확정된 값은 철 T = 100,000뿐이고, B = $1.50은 예시입니다. 함수가 바뀌면 `PriceCurve`만 고치면 되고, 판매(GC-204)와 터미널(GC-306)은 `PricingEngine`만 씁니다.

## `market_sales` 테이블 (V3)

| 열 | 내용 |
|---|---|
| `sale_id` | 행 번호 |
| `transaction_id` | 판매의 원장 거래 ID. `ledger_entries(transaction_id)`를 참조 |
| `resource` | `MarketResource.code()`. 영문 소문자와 밑줄, 1~32자 |
| `raw_quantity` | 원본 환산 수량, 1 ~ 10^12 |
| `sold_at` | 판매 시각, UTC epoch ms |

- **지급된 판매만 기록:** 원장 거래를 참조하므로, 같은 트랜잭션에서 MINT를 먼저 쓰지 않으면 기록이 거부됩니다.
- **판매 한 건에 자원 여러 개:** 자원마다 한 행입니다. 같은 거래 ID에 같은 자원은 한 번만 들어갑니다(`UNIQUE (transaction_id, resource)`).
- **수정 불가:** UPDATE는 트리거가 막습니다. 24시간이 지난 행은 V에 쓰이지 않으므로, 나중에 정리 작업이 DELETE로 지울 수 있게 삭제는 막지 않았습니다. 지금은 지우는 코드가 없습니다.
- **인덱스:** `(resource, sold_at)`. V 조회가 이 인덱스를 씁니다.
- 자원 코드를 늘릴 때는 `MarketResource`에 추가만 하면 되고 마이그레이션은 필요 없습니다. 이미 저장된 코드는 바꾸지 않습니다.

## 테스트

- `MarketSalesMigrationTest`: V3 적용, V2 DB 업그레이드, 원장 참조·UNIQUE·값 범위·자원 코드·UPDATE 금지
- `MarketSupplyTest`: 자원별 합계, 24시간 경계, 시간 경과, 재시작 유지, 호출자 트랜잭션 공유와 롤백, 최대 수량
- `PriceCurveTest`: GDD 예시값, 최저·최고가 클램프, 세 구간 적분, 분할 판매 동치, 판매량이 많을수록 낮은 금액, 큰 값 오버플로, 자연로그 정확도
- `MarketSettingsTest`: 설정 없음·전체·일부, YAML 소수, 잘못된 값의 오류 메시지, 내림과 상한, `EconomyServices.pricing()`
