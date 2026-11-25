# Claim (GC-101~)

플레이어가 땅을 빌려 보호하는 Claim 기능의 문서입니다. 지금은 **직사각형 Claim의 저장과 조회(GC-101)** , **개수·면적 한도(GC-102)**, **역할과 블록 보호(GC-103)**, **요금과 갱신(GC-104)**, **스타터 Claim(GC-105)**, **만료 경고·30분 잠금(GC-106)** 이 있습니다. 터미널 운영 명령의 Claim 권한은 [터미널 문서](terminal.md#terminal-gdd-45-최소-ui)를 참고하세요. 터미널 약탈 규칙(GC-307)은 남아 있습니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `ClaimArea` | 한 월드 XZ 평면의 직사각형, 전체 높이. 면적과 겹침 판정(순수 데이터) |
| `Claim` | 저장된 Claim: ID, 소유자, 영역, 생성·만료 시각 |
| `ClaimRepository`, `SqliteClaimRepository` | `claims` 테이블 (패키지 내부) |
| `ClaimService` | 생성(겹침 검사), 좌표의 활성 Claim 조회, 소유자의 Claim 목록 |
| `ClaimCommand` | `/claim pos1`, `pos2`, `info`, `show`, `border`, `list`, `trust`, `untrust`, `admin create` |
| `ClaimBorders`, `ClaimBorderStore`, `ClaimBorderSettings` | `/claim border on\|off`: 주변 Claim 경계 상시 표시, `player_settings`(V10)에 저장, `claims.border` 설정 (MS-107) |
| `ClaimOutline` | 선택 영역·Claim 경계를 그 플레이어에게만 파티클로 10초 동안 표시 |
| `ClaimRole`, `ActiveClaim` | 역할(Owner/Manager/Member/Visitor)과 Claim+멤버 스냅샷 |
| `ClaimIndex` | 메모리 Claim 색인. 블록 이벤트가 DB를 기다리지 않게 함 |
| `ClaimAction`, `ClaimPolicies` | GC-003 권한 서비스용 행동과 정책 |
| `ClaimProtectionListener` | 블록·컨테이너 보호와 우회 차단 |
| `ClaimPricing` | 기간별 요금 계산 |
| `economy.WalletService.sinkWith`, `PaidWork` | 요금 차감과 다른 모듈의 DB 작업을 한 트랜잭션으로 |

`GameCoreServices.claims()`로 받습니다.

## 영역 규칙 (GDD 2.3)

- XZ 두 모서리로 정한 직사각형이고 높이는 전체(Y 제한 없음)입니다. 두 모서리 모두 안에 들어갑니다.
- **면적 = (|x2 − x1| + 1) × (|z2 − z1| + 1).** 블록 하나는 1입니다. 모서리 순서와 음수 좌표는 상관없습니다.
- 좌표는 ±30,000,000(월드 경계) 안이어야 합니다.
- 두 Claim이 블록 기둥 하나라도 같이 쓰면 겹칩니다. 모서리만 닿아도 겹치고, 바로 옆은 겹치지 않습니다. 다른 월드끼리는 겹치지 않습니다.

## 활성과 만료

- Claim은 생성 시각부터 만료 시각 **직전까지** 활성입니다. **만료되는 순간 활성이 끝납니다**(GDD 2.5: 유예 없음).
- 시각은 UTC epoch 밀리초라서 재시작과 시간대에 영향을 받지 않습니다.
- 만료된 Claim은 지우지 않고 남깁니다. 아래 30분 잠금에 그 자리 정보가 필요하기 때문입니다.

### 만료 경고와 30분 잠금 (GC-106, GDD 2.5)

- **경고:** 만료 24시간 전부터, 접속 중인 소유자에게 "Your claim at X, Z expires in …"을 보냅니다. 접속할 때와 5분마다 확인하고, Claim·만료 시각마다 서버 실행 중 한 번만 보냅니다. 갱신해서 만료 시각이 바뀌면 나중에 다시 경고합니다.
- **만료 순간:** 보호가 즉시 끝납니다(유예 없음). 만료 1밀리초 전까지 보호되고, 만료 시각부터는 누구나 블록을 부수고 상자를 열 수 있습니다.
- **30분 잠금:** 만료된 Claim의 땅에 **블록 기둥 하나라도 겹치는** 새 Claim은 만료 후 30분 동안 **누구도**(이전 소유자 포함) 만들 수 없습니다(`LOCKED_OUT`). 구매·스타터·관리자 생성 모두 해당하고, 거절된 스타터 신청은 쿠폰을 쓰지 않습니다. 이 30분 동안 약탈은 막지 않습니다. 30분이 지나면 누구나 신청할 수 있습니다.
- 시각은 UTC라서 재시작해도 잠금이 그대로 유지됩니다.
- **터미널:** 만료된 Claim에 설치된 Auto-Sell Terminal은 판매를 멈추고, 같은 땅의 새 Claim으로는 다시 켜지지 않습니다(GDD 4.4, [터미널 문서](terminal.md#판매-주기-gc-306)).

## 생성 (`ClaimService.create`)

`BEGIN IMMEDIATE` 트랜잭션 하나에서:

1. 소유자 계정이 있는지 확인 → 없으면 `UNKNOWN_PLAYER`
2. 소유자의 활성 Claim 한도 확인(GC-102) → `TOO_MANY_CLAIMS`, `TOO_MUCH_AREA`
3. 지금 활성인 Claim과 겹치는지 확인 → 겹치면 `OVERLAP`(같은 소유자여도)
4. 30분 안에 만료된 Claim과 겹치는지 확인(GC-106) → `LOCKED_OUT`
5. 저장

한 번에 한 트랜잭션만 실행되므로 동시에 같은 땅을 신청해도 하나만 생깁니다(10건 동시 신청 테스트로 확인). 기간은 0보다 길고 30일 이하여야 합니다(`INVALID_DURATION`). 거절되면 아무것도 저장되지 않습니다.

## 한도 (GC-102, GDD 2.3)

| 한도 | 값 | 거절 |
|---|---|---|
| 한 계정의 활성 Claim 수 | 최대 3개 | 4번째는 `TOO_MANY_CLAIMS` |
| 한 계정의 활성 Claim 합산 면적 | 최대 32,768블록²(새 Claim 포함) | 넘으면 `TOO_MUCH_AREA`. 정확히 32,768은 허용 |

- 만료된 Claim은 한도에서 빠집니다. 만료되는 순간부터 다시 만들 수 있습니다.
- 스타터 Claim(GC-105)도 이 한도에 포함됩니다(GDD 설계 방향).
- 한도 검사는 생성과 같은 트랜잭션이라, 같은 사람이 동시에 여러 개를 신청해도 3개에서 멈춥니다(8건 동시 신청 테스트).

## 요금과 갱신 (GC-104, GDD 2.4)

GDD의 확정 초기 테스트 요금입니다.

```
가격 = ceil(면적 × 0.20 × 일수 × 배율)   (달러, 올림)
```

| 기간 | 할인 | 배율 | 1,024블록² | 32,768블록² |
|---|---|---|---|---|
| 3일 | 0% | 1.00 | $615 | $19,661 |
| 7일 | 10% | 0.90 | $1,291 | $41,288 |
| 30일 | 25% | 0.75 | $4,608 | $147,456 |

- 정수로만 계산합니다(`0.20 × 배율 = 퍼센트 ÷ 500`). 기간은 3·7·30일 중 하나입니다.
- 위 요금은 이제 **갱신에만** 씁니다. 새 땅은 Claim Paper로 만들고 임대료가 없습니다(아래 "Claim Paper"). `ClaimService.buy`(reason `claim.purchase`)는 남아 있지만 플레이어 명령에서는 쓰지 않습니다.
- **갱신(`/claim renew <일수>`):** 서 있는 Claim을 **현재 만료 시각부터** 연장합니다(지금부터가 아님). 소유자만, 활성 Claim만 갱신할 수 있습니다. 만료 시각 변경과 차감(reason `claim.renewal`)이 한 트랜잭션이고, 그 사이 만료됐으면 거절합니다. 갱신에는 기간 상한이 없습니다.
- 갱신과 Claim Paper 구매(reason `claim.paper`)는 Money Sink라서 돈이 경제에서 빠집니다(GDD 3.4).

### `WalletService.sinkWith` (economy)

다른 모듈의 DB 작업과 결제를 한 트랜잭션으로 묶기 위해 economy에 추가한 공개 메서드입니다. 작업을 먼저 실행하고(던지면 아무것도 차감하지 않음), 그다음 `sink`와 같은 규칙으로 차감합니다. 지갑이 거절하면 작업까지 롤백하고 `PaidWork.Refused`, 성공하면 `PaidWork.Paid(값, 원장 기록)`입니다. 이미 쓰인 거래 ID는 거절합니다.

## 스타터 Claim (GC-105, GDD 2.3)

- 계정마다 **한 번**, 무료로 **최대 1,024블록², 7일** Claim을 만들 수 있습니다. 처음 접속할 때 받는 Starter Claim Voucher가 이 권리이고, 무료 Claim Paper처럼 씁니다. 바우처가 있으면 Claim Paper보다 먼저 쓰입니다.
- 일반 Claim 규칙(계정, 한도 3개·32,768, 겹침)을 그대로 따릅니다. 스타터 Claim도 한도에 포함됩니다.
- 쿠폰 사용 기록(`starter_vouchers`, V6)은 Claim 저장과 **같은 트랜잭션**입니다. Claim이 거절되면 쿠폰은 그대로 남습니다.
- 사용 기록은 플레이어 UUID가 기본 키라서, 동시에 여러 번 신청해도 한 번만 성공합니다. Claim이 만료돼도 쿠폰은 다시 생기지 않습니다.
- 스타터 Claim이 끝나면 `/claim renew`로 연장하거나 Claim Paper로 새 땅을 만듭니다.

## Claim Paper

- 종이 한 장 = **최대 32×32(1,024블록²) 땅을 처음 7일**. 그 뒤에는 `/claim renew`로 임대료를 내고 연장합니다. `/claim paper`에서 가격을 보고 `/claim paper buy`로 삽니다(기본 $1,500, `claim-paper.price-minor`). 새 땅이 연장보다 싸지 않도록 32×32 7일 연장비($1,291)보다 비싸게 둡니다.
- 우클릭하면 `/claim here` 테두리가 따라다니고, **[Claim here]**를 누르면 그 자리가 바로 Claim됩니다. pos1/pos2로 고른 영역은 `/claim confirm`(또는 종이 우클릭)으로 Claim합니다.
- 종이는 Claim을 저장하기 **전에** 가져가고, 규칙에 걸려 거절되거나 DB 오류가 나면 돌려줍니다. 그래서 그 사이에 버려서 두 번 쓸 수 없습니다.
- 연장은 종이 없이 달러만 냅니다(위 갱신 요금). 종이는 조합 재료로 쓸 수 없습니다.

## 역할과 보호 (GC-103)

### 역할

| 역할 | 누구 | 짓기·부수기(`claim.build`) | 컨테이너 열기(`claim.open_container`) | 문·버튼 등 사용(`claim.use_block`) |
|---|---|---|---|---|
| Owner | Claim 소유자 | ✅ | ✅ | ✅ |
| Manager | 소유자가 지정 | ✅ | ✅ | ✅ |
| Member | 소유자가 지정 | ❌ | ✅ (터미널 재고 포함) | ✅ |
| Visitor | 그 밖의 모든 사람 | ❌ | ❌ | ❌ |

- GDD 2.6이 정한 것은 터미널 권한(설치·운영은 Owner/Manager, Member는 재고 인출 가능)입니다. 일반 블록 권한은 이를 바탕으로 정한 **제안**입니다.
- 역할은 **소유자만** `/claim trust <플레이어> manager|member`, `/claim untrust <플레이어>`로 바꿉니다(서 있는 Claim에 적용). Manager는 역할을 바꿀 수 없습니다.
- 관리자 우회는 없습니다(GC-003 규칙). 만료된 Claim과 Claim이 없는 땅은 누구에게나 열려 있습니다.

### 막는 것

| 종류 | 처리 |
|---|---|
| 블록 부수기·놓기, 양동이 붓기·뜨기, 부싯돌로 불 붙이기 | `claim.build` 확인 |
| 상자·통·화로·터미널 등 인벤토리가 있는 블록 열기 | `claim.open_container` 확인 |
| 문·다락문·울타리 문·버튼·레버·침대·모루·중계기 등 사용, 압력판·농지 밟기 | `claim.use_block` 확인 |
| 피스톤 | 피스톤과 다른 Claim(또는 Claim 밖)으로·에서 블록을 밀고 당기면 취소 |
| 폭발(TNT, 크리퍼 등) | Claim 안 블록만 폭발 목록에서 뺌 |
| 호퍼·호퍼 카트 | Claim 밖에서 Claim 안 컨테이너의 아이템을 꺼내면 취소 |
| 물·용암 흐름 | Claim 밖에서 안으로 흘러 들어오면 취소 |
| 불 | Claim 안에서 번지기·타기·자연 발화 취소 |
| 디스펜서 (P0-C1) | 디스펜서 바로 앞 블록이 디스펜서와 다른 Claim이면 발사 취소(양동이로 물·용암·가루눈 붓기와 뜨기, 셜커 상자·호박·머리 설치, 부싯돌, 가위, 밀랍). 같은 Claim 안, Claim 밖, Claim에서 밖으로 향한 디스펜서는 그대로. 드로퍼는 아이템만 옮기므로 그대로 |
| 뼛가루·나무 성장 (P0-C1) | 플레이어가 뼛가루를 쓰면 `claim.build`가 있는 블록만 바뀜. 디스펜서나 자연 성장은 시작 블록과 같은 Claim이나 Claim 밖 블록만 바뀌고, 다른 Claim으로 번지는 잔디·꽃·나무 부분은 빠짐 |
| 표지판 (P0-C2) | 밀랍 칠하지 않은 표지판 우클릭(글씨 편집, 염색, 발광 먹물, 밀랍)은 `claim.build` 확인. 편집 창 열기(`PlayerOpenSignEvent`)와 글씨 저장(`SignChangeEvent`)도 같은 확인. 밀랍 칠한 표지판은 바뀔 수 없으므로 누구나 클릭해 명령을 실행할 수 있음(명령 자체의 권한·경제 확인은 그대로). 글씨 읽기는 제한 없음 |
| 도구·수확 (P0-C4) | `claim.build` 확인: 도끼로 껍질 벗기기·구리 산화 제거·밀랍 제거, 삽으로 길 만들기·모닥불 끄기, 괭이로 경작, 밀랍으로 구리 코팅, 붓질, 물병으로 진흙 만들기, 부싯돌로 TNT 점화, 플레이어의 화살·투척 물약이 바꾸는 블록(`EntityChangeBlockEvent`의 플레이어), 호박·벌집 가위질(`PlayerShearBlockEvent`), 벌집에 유리병, 스포너에 생성 알, 늘어지는·뒤틀린 덩굴과 켈프 끝 가위질, 드래곤 알 클릭. 드래곤 알은 Claim 밖으로 순간이동하지 못함. 달콤한 열매·발광 열매 따기(`PlayerHarvestBlockEvent`, 발광 열매 덩굴 끝 가위질 포함), 레드스톤 가루 모양 바꾸기, 양초 끄기, 모닥불에 음식 올리기는 레버처럼 `claim.use_block`(Member 허용). 상자 열기·문 사용·명령 표지판 클릭은 손에 든 도구와 관계없이 그대로 |
| 농지 밟기 (서버 전체) | Claim 규칙이 아닌 서버 전체 규칙(`world.FarmlandTrampleListener`): Claim 안팎 모두, 플레이어도 몹도 농지를 밟아 흙으로 바꾸지 못함. Paper 26.3 `FarmBlock#fallOn`의 `EntityChangeBlockEvent`(농지→흙)만 LOWEST에서 취소하므로 Claim 보호보다 먼저 처리되고 거부 메시지도 없음. 물이 없어 마르는 것과 위에 블록을 놓아 흙이 되는 것(`BlockFadeEvent`), 농지 부수기, 괭이 경작, 심기·수확은 바닐라 그대로 |
| 몹의 블록 변경 (P0-C3) | Claim 안에서 위더(맞았을 때 주변 블록 파괴), 엔더맨(블록 집기·내려놓기), 약탈수, 좀벌레의 블록 변경과 모든 몹의 문 부수기(`EntityBreakDoorEvent`) 취소. 주민 농사, 양·벌·여우·토끼·거북, 떨어지는 블록, 번개는 그대로. 위더 해골과 위더 소환 폭발은 위 "폭발" 규칙으로 처리 |

- **PvP는 막지 않습니다**(GDD 2.2).
- 활성 Claim의 액자·그림 등 벽에 걸리는 엔티티, 갑옷 거치대, 동물에 대한 플레이어 공격과 상호작용에는 `claim.build` 권한이 필요합니다. 공격자가 쏜 발사체에도 같은 권한을 확인합니다.
- 액자·그림 설치 시 엔티티와 부착 블록 위치를 모두 확인합니다. 갑옷 거치대는 설치 위치를 확인합니다.
- 확인할 인게임 시나리오: 방문자가 Claim 밖에서 활로 안쪽 액자나 동물을 공격, 안쪽에서 액자 회전과 거치대 장비 교체 시도, 경계를 가로질러 액자 설치 시도. Owner·Manager와 만료된 Claim에서도 같은 조작을 비교합니다.
- 거부되면 "This land is claimed. You can't do that here."를 보냅니다(2초에 한 번).

### 메모리 색인

- 블록 이벤트는 메인 스레드에서 매우 자주 일어나므로 DB를 기다리지 않습니다. GC-003 규칙대로 정책도 DB를 읽지 않습니다.
- 서버가 시작할 때 활성 Claim과 멤버를 모두 `ClaimIndex`에 올리고, 플레이어가 접속하기 전에 끝날 때까지 기다립니다(`database.startup-timeout-seconds`). 실패하면 GameCore가 꺼집니다.
- Claim 생성과 역할 변경은 DB에 커밋된 뒤 색인에 반영됩니다.
- 색인은 청크 단위로 찾아서, 블록 하나를 확인할 때 그 청크에 걸친 Claim만 봅니다. 만료된 Claim은 재시작 전까지 색인에 남지만 조회되지 않습니다.

## `/claim` (권한 `gamecore.claim`, 기본 허용)

Claim 선택·생성 UI는 GDD에서 아직 정해지지 않았습니다(10.3). 지금 명령은 임시 안입니다.

| 명령 | 동작 |
|---|---|
| `/claim pos1`, `/claim pos2` | 서 있는 블록을 모서리 1·2로 표시. 둘 다 같은 월드에 있으면 크기와 면적을 보여 주고, **선택 영역 경계를 노란 파티클로 10초 동안** 보여 줌. 접속을 끊으면 지워짐 |
| `/claim show` | 서 있는 땅의 활성 Claim 경계를 10초 동안 파티클로 보여 줌. 역할이 있으면 초록, 없으면 빨강. 경계 위치만 보이고 소유자·만료 시각은 보이지 않음 |
| `/claim border on\|off` | **기본 off.** 켜면 주변(`claims.border.radius`, 기본 48블록) 활성 Claim 경계를 계속 파티클로 보여 줌(`period-ticks`, 기본 10틱마다). 역할이 있으면 초록, 없으면 빨강, 가까운 순 최대 8개. 선택은 `player_settings`(V10)에 저장되어 재접속·재시작 뒤에도 유지. 인자 없이 `/claim border`는 현재 상태 |
| `/claim` 또는 `/claim info` | 서 있는 땅의 활성 Claim. 소유자·Manager·Member·관리자(`gamecore.admin`)에게는 소유자, 영역, 면적, 만료 시각 UTC, 내 역할, 멤버를 보여 줍니다. **그 밖의 플레이어에게는 "보호 중"이라는 사실만** 보여 줍니다(GDD 1.3: 만료 시각을 알면 약탈 시점을 잴 수 있음) |
| `/claim list` | 내 활성 Claim 목록. 번호와 [Teleport] 버튼이 붙음 |
| `/claim tp [번호]` | 내 Claim 가운데의 안전한 곳으로 이동. `/home`과 쿨타임(60초)·전투 후 15초 제한을 같이 씀. Claim이 하나면 번호 생략 가능 |
| `/claim trust <플레이어> manager\|member` | 소유자만. 서 있는 Claim에서 역할 부여·변경 |
| `/claim untrust <플레이어>` | 소유자만. 역할 제거 |
| `/claim here [변]` | 정사각형 테두리(기본 32×32, 최대 32)가 나를 따라다님. `/claim place`(채팅 버튼)로 서 있는 자리를 Claim |
| `/claim confirm` | 선택 영역(최대 1,024블록²)을 7일 동안 Claim. 바우처, 없으면 Claim Paper 1장 사용 |
| `/claim paper` | Claim Paper 가격 확인. `buy`를 붙이면 구매 |
| `/claim renew <3\|7\|30>` | 서 있는 Claim 갱신 가격 확인. `confirm`을 붙이면 결제하고 연장 |
| `/claim admin create <소유자> <일수>` | 관리자(`gamecore.admin`)만. pos1/pos2로 고른 영역에 크기 제한 없이 Claim 생성(1~30일, 종이·요금 없음). 스폰처럼 정사각형이 아니거나 큰 땅용 |

플레이어는 Starter Claim Voucher(무료, 한 번)나 Claim Paper로 Claim을 만듭니다.

## `claims` 테이블 (V4)

| 열 | 내용 |
|---|---|
| `claim_id` | UUID |
| `owner_uuid` | 소유자, `players` 참조 |
| `world_uuid` | 월드 UUID |
| `min_x`, `min_z`, `max_x`, `max_z` | 정수, min ≤ max, ±30,000,000 안 |
| `created_at`, `expires_at` | UTC epoch ms, 만료 > 생성 |

- 인덱스: `(world_uuid, min_x, max_x)`(겹침·좌표 조회), `owner_uuid`(목록)
### `claim_members` 테이블 (V5)

| 열 | 내용 |
|---|---|
| `claim_id` | `claims` 참조 |
| `player_uuid` | `players` 참조 |
| `role` | `manager` 또는 `member` (소유자는 저장하지 않음) |
| `added_at` | UTC epoch ms |

- 기본 키 `(claim_id, player_uuid)`라서 한 사람은 한 Claim에 역할 하나입니다. 역할을 바꾸면 덮어쓰고, 제거하면 행을 지웁니다.

- 겹침은 DB 제약이 아니라 서비스의 트랜잭션이 막습니다. 활성 여부가 시각에 따라 바뀌어서 정적인 제약으로 표현할 수 없기 때문입니다.

## 테스트

- `ClaimAreaTest`: 1×1 면적, 모서리 역순·음수, 정확한 직사각형(1,024, 32,768), 모서리·경계 포함, 겹침 경계, 월드 경계, 활성 구간
- `ClaimServiceTest`: 한도(4번째 거부, 합산 32,768 경계, 혼자서 32,768 초과, 만료 후 다시 가능, 동시 신청 3개에서 멈춤), 생성 후 영역 전체에서 조회, 겹침 거부(같은 소유자 포함), 만료 순간 보호 종료, 거절 시 저장 없음, 재시작 유지·최신순 목록, 동시 신청 하나만 성공
- `ClaimsMigrationTest`: V3 DB에 V4·V5 적용, 테이블 제약
- `ClaimExpiryTest`: 만료 1밀리초 전까지 보호, 30분 동안 누구도(이전 소유자 포함) 못 만듦, 겹치기만 해도 잠금·옆은 허용, 스타터도 잠금되고 쿠폰 유지, 30분 뒤 허용, 재시작 후 잠금 유지, 24시간 경고 경계
- `ClaimStarterTest`: 무료·7일·1,024블록², 1,024 초과 거부와 쿠폰 유지, 만료 후에도 한 번뿐, 거절된 스타터 Claim은 쿠폰 유지, 한도 포함, 동시 사용 하나만 성공
- `ClaimPurchaseTest`: GDD 가격 예시, 구매 시 차감과 생성이 함께, 잔액 부족 시 아무것도 안 바뀜, 규칙 거절 시 차감 없음, 현재 만료 시각부터 갱신, 소유자만·활성만 갱신
- `ClaimProtectionTest`: 역할별 판정(GC-003 실제 레지스트리), Claim 밖·만료 Claim 허용, 거부 이유, 다른 대상 타입 거부, 행동 ID, 색인(청크 경계·음수 좌표·다른 월드·만료·교체·재로드)
- `ClaimServiceTest` 추가: 생성 즉시 색인 반영, 소유자만 역할 변경과 색인 갱신, 재시작 후 멤버 포함 색인 재구성, 만료 Claim은 색인에 안 올림
- `ClaimOutlineTest`: 블록 바깥 모서리에 블록마다 한 점, 1블록 Claim의 네 모서리, 큰 Claim은 점 400개 이하로 줄이고 모서리 유지, 플레이어에게서 96블록 넘게 떨어진 변은 그리지 않음
- `ClaimIndexNearTest`: 반경 안 활성 Claim만 가까운 순·한 번씩, 여러 청크에 걸친 Claim, 만료·다른 월드 제외, 음수 청크 경계, 역할별 색
- `ClaimBorderStoreTest`: 선택 전 off, 마지막 선택 유지, 재시작 유지, 계정 없는 플레이어 거부, 0·1 외 값 거부
- `ClaimBorderSettingsTest`: 기본값, 범위·정수 검증
