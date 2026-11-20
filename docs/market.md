# 시장: 판매량, 가격, 판매 (GC-202~)

서버가 자원을 사들이는 시장 기능의 문서입니다. 지금은 **최근 24시간 판매량 집계(GC-202)** 만 있습니다. 가격 함수와 적분 정산(GC-203), 판매 처리와 `/sell`(GC-204)은 아직 없습니다. 지갑과 원장은 [docs/economy.md](economy.md)를 봅니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `MarketResource` | 서버가 사들이는 자원. 베타는 철(`iron`), 금(`gold`), 본밀(`bone_meal`) |
| `MarketSale` | 판매 한 건의 자원 하나: 거래 ID, 자원, 원본 환산 수량, 판매 시각 |
| `MarketSupply` | 자원별 최근 24시간 판매량(V) 조회와 판매 기록 |
| `MarketSupplyRepository`, `SqliteMarketSupplyRepository` | `market_sales` 테이블 (패키지 내부) |

`EconomyServices.marketSupply()`로 받습니다.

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
