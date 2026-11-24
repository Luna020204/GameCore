# Anti-Xray (MS-109)

광물 위치를 X-Ray 클라이언트·리소스팩으로 보는 것을 막기 위해 **Paper 26.3 내장 Anti-Xray**를 씁니다. GameCore는 이 설정을 **읽기만** 하고(`/gccheck` 경고), Paper 설정 파일을 쓰거나 바꾸지 않습니다. 실제 적용은 운영자가 Paper 설정 파일을 고치고 서버를 재시작해서 합니다.

공식 문서: <https://docs.papermc.io/paper/anti-xray>, <https://docs.papermc.io/paper/reference/world-configuration> (`anticheat.anti-xray`).

> **운영 서버의 현재 설정은 확인되지 않았습니다.** 2026-11-22 기준 이 PC의 `run/`과 격리 테스트 서버들은 모두 Paper 기본값(`enabled: false`, `engine-mode: 1`)이었고, 운영 서버 파일은 이 저장소와 이 PC에 없습니다. 운영에 적용하기 전에 반드시 운영 서버의 실제 파일을 먼저 확인하고 백업하세요.

## 권장 설정

| 월드 | 설정 | 파일 |
|---|---|---|
| 오버월드 (`world`) | `enabled: true`, `engine-mode: 2`, `max-block-height: 64`, 숨길 광물: 구리·다이아·금·철·청금석·레드스톤(심층암 포함) + 원석 블록 + `air` | `config/paper-world-defaults.yml`의 `anticheat.anti-xray` 블록 교체 ← [paper-world-defaults.anti-xray.yml](anti-xray/paper-world-defaults.anti-xray.yml) |
| 네더 (`world_nether`) | `enabled: true`, `engine-mode: 2`, `max-block-height: 128`(고대 잔해는 y 119까지 생성), 숨길 블록: 고대 잔해·네더 금광석·석영 등 | `world/dimensions/minecraft/the_nether/paper-world.yml`에 추가 ← [the_nether.paper-world.anti-xray.yml](anti-xray/the_nether.paper-world.anti-xray.yml) |
| 엔드 (`world_the_end`) | `enabled: false` (숨길 광물이 없음) | `world/dimensions/minecraft/the_end/paper-world.yml`에 추가 ← [the_end.paper-world.anti-xray.yml](anti-xray/the_end.paper-world.anti-xray.yml) |
| 스폰 하늘섬 등 광물 없는 월드 | `enabled: false` 권장, GameCore `config.yml`의 `preflight.anti-xray-exempt-worlds`에 월드 이름 추가 | 그 월드의 `paper-world.yml` |

세 YAML 파일은 Paper 공식 문서의 engine-mode 2 권장 예시를 그대로 옮긴 것이고, `PaperAntiXrayConfigTest`가 이 파일들로 `/gccheck` 경고가 없는지 확인합니다.

### 두 목록의 의미 (engine-mode 2·3)

- `hidden-blocks`: **숨길 진짜 블록이자, 가짜로 보여 줄 블록의 후보**입니다. 클라이언트에는 `hidden-blocks`와 `replacement-blocks` 자리가 모두 `hidden-blocks` 중 무작위 블록으로 보입니다. 같은 블록을 여러 번 적으면 그 블록이 가짜로 나올 확률이 올라갑니다. 상자·스포너 같은 타일 엔티티는 넣을 수 없습니다.
- `replacement-blocks`: **가짜 블록으로 덮일 평범한 블록**(돌·심층암·흙 등)입니다. 가짜(미끼) 목록이 아닙니다. 타일 엔티티도 넣을 수 있고, 공기 종류는 무시됩니다. engine-mode 1에서는 쓰이지 않습니다.
- `chest`: 타일 엔티티라 engine-mode 2에서는 `hidden-blocks`에 넣을 수 없어서 공식 예시는 `replacement-blocks`에 둡니다. 묻힌 보물 상자를 가짜 블록 사이에 숨기려는 것인데, 공식 설명대로 `max-block-height`를 올려야 효과가 있습니다. 지하 던전 상자는 주변이 공기라 어느 모드로도 숨길 수 없습니다.
- `air`: `hidden-blocks`에 넣으면 공기에 닿은 광물(동굴 벽)까지 가려집니다. engine-mode 1에서는 무시됩니다.

### engine-mode 선택

| 모드 | 동작 | 장점 | 단점 |
|---|---|---|---|
| 1 | `hidden-blocks`를 돌(y 0 아래는 심층암)·네더랙·엔드스톤으로 바꿔 보냄 | 특히 클라이언트 부담이 가장 적음 | **고체 블록에 완전히 둘러싸인 광물만 숨김(동굴에 드러난 광물은 보임)** |
| **2 (권장)** | `hidden-blocks`·`replacement-blocks` 자리를 모두 `hidden-blocks` 중 무작위 블록으로 보냄 | X-Ray로 진짜 광물을 찾기 어려움 | 청크 데이터가 덜 압축되어 접속·이동 시 대역폭 증가 |
| 3 | 2와 같지만 청크의 층마다 같은 블록을 씀 | 문서상 접속 시 네트워크 부하 약 1/2, 청크 압축에 유리 | 2보다 무작위성이 낮음 |

MS-109는 engine-mode 2로 정했습니다. 대역폭이 문제가 되면 같은 목록으로 `engine-mode: 3`만 바꾸면 됩니다(`/gccheck`는 2·3 모두 정상으로 봄).

## 월드별 적용 방식 (Paper 26.3)

- `config/paper-world-defaults.yml`: 모든 월드의 기본값.
- `world/dimensions/<namespace>/<key>/paper-world.yml`: 그 월드만의 덮어쓰기. Paper가 월드마다 만들고, 처음에는 `_version`만 있습니다. **여기 적은 키가 기본값보다 우선**하고, 없는 키는 기본값을 씁니다. 값 `default`도 기본값을 뜻합니다.
- Paper 26은 모든 차원을 메인 월드 폴더 아래에 둡니다: 오버월드 `world/dimensions/minecraft/overworld/`, 네더 `.../the_nether/`, 엔드 `.../the_end/`. 다른 플러그인이 만든 월드(스폰 하늘섬 등)도 `world/dimensions/<namespace>/<key>/`에 생깁니다. 스폰 하늘섬 월드 키 후보는 `slabbyte:spawn`(→ `world/dimensions/slabbyte/spawn/`)입니다([branding.md](branding.md)).
- 변경은 **재시작해야** 적용됩니다. `/reload`는 쓰지 마세요.
- 들여쓰기는 공백만(탭 금지).

## 성능과 부작용

- **클라이언트 FPS:** `hidden-blocks`의 `air`는 동굴 벽에 드러난 광물도 숨기지만, Paper 문서는 FPS 저하 가능성을 경고합니다(가이드 본문은 "일부 플레이어", 권장 설정 주석은 "모든 플레이어"라고 씀). 불만이 나오면 두 파일에서 `- air` 줄만 지우고 재시작합니다(동굴에 드러난 광물은 다시 보이게 됨).
- **대역폭:** engine-mode 2는 청크 패킷 압축률이 떨어져 접속·이동 시 전송량이 늘어납니다. 서버 CPU 비용 수치는 Paper 문서에 없으므로 격리 서버와 운영 서버에서 spark로 직접 비교합니다.
- **가짜 광물이 보이는 경우:** 블록을 부수거나 근처 블록이 바뀌면 `update-radius`(2블록) 안의 실제 블록이 다시 전송되어, 벽 속 블록 모양이 바뀌어 보일 수 있습니다. 관전자 모드로 벽 속에 들어가면 가짜 광물이 보이는데, 이것이 정상 동작입니다. 일반 플레이에서 드러난 면에 가짜 광물이 계속 보이면 설정 오류입니다.
- **높이 제한:** 오버월드 `max-block-height: 64`(공식 권장) 위의 광물(산의 철·석탄·구리·에메랄드)은 숨기지 않습니다. 올리면 보호 범위와 함께 비용도 늘어납니다. Paper는 이 값을 16의 배수로 내림합니다(`/gccheck`도 내림한 값으로 봄).
- **우회 방법(문서):** 시야 범위 확장, 시드 역산(월드 시드로 광물 위치 계산), 동굴에 드러난 광물(`air`로 완화). 시야 범위 확장은 Paper에 포함되지 않은 안티치트 플러그인이 필요합니다(MS-110). 시드 역산은 Paper 월드 설정의 `feature-seeds`와 `spigot.yml`의 구조물 시드 설정을 함께 쓰거나 월드마다 다른 시드를 쓰면 일부 완화되지만, 문서도 완전한 해결책이 아니라고 합니다. 시드 설정은 MS-109 범위 밖이라 바꾸지 않았습니다.
- **경제 영향:** Anti-Xray는 클라이언트에 보내는 블록 정보만 바꾸고 실제 월드·채굴 결과는 바꾸지 않습니다. 철·금 매입(`/sell`, 터미널)에는 영향이 없습니다.

## `/gccheck` 점검 (`anti-xray` 항목)

서버 시작 직후와 `/gccheck` 실행 때 월드마다 Paper 설정 파일을 읽어 판단합니다. 파일을 읽기만 하며, 재시작 전에 파일을 고쳤다면 파일 내용(다음 시작 때 적용될 값)을 보여 줍니다.

| 상황 | 결과 |
|---|---|
| 오버월드·네더에서 `enabled: false` | WARN |
| `engine-mode: 1` (동굴 옆 광물 노출) 또는 1·2·3이 아닌 값 | WARN |
| 오버월드 `hidden-blocks`에 구리·다이아·금·철·청금석·레드스톤(심층암 포함) 중 빠진 것 | WARN, 빠진 블록 이름 표시 |
| 네더 `hidden-blocks`에 `ancient_debris`, `nether_gold_ore`, `nether_quartz_ore` 중 빠진 것 | WARN |
| `max-block-height`(16 배수 내림)가 오버월드 64, 네더 128 미만 | WARN |
| `update-radius: 0` (테스트 전용) | WARN |
| `use-permission: true` (OP와 `paper.antixray.bypass` 보유자는 실제 광물이 보임) | WARN |
| 엔드 | 항상 OK (켜짐·꺼짐 표시만) |
| `preflight.anti-xray-exempt-worlds`에 있는 월드 | 항상 OK, `exempt` 표시 |
| 설정 파일을 찾지 못하거나 YAML·값 형식 오류 | WARN, 수동 확인 요청 |
| `preflight.anti-xray-exempt-worlds`가 이름 목록이 아님 | WARN, 예외 월드 없이 점검 |

설정 파일 위치: `config/paper-world-defaults.yml`(서버 폴더 기준, `--paper-settings-directory`로 옮겼다면 찾지 못해 WARN), 월드별 `world/dimensions/<namespace>/<key>/paper-world.yml`.

## 격리 서버에서 먼저 시험하기

기존 `run/`과 `GameCore-paper-it-*` 서버의 설정은 덮어쓰지 않습니다. 새 폴더를 씁니다.

1. 새 폴더(예: `GameCore-paper-it-xray`)에 Paper 26.3-205 jar, `eula.txt`, `server.properties`(포트를 다른 서버와 겹치지 않게), GameCore jar만 복사합니다. **월드·SQLite DB·플레이어 데이터는 복사하지 않습니다.**
2. 한 번 시작했다가 멈춰서 Paper가 `config/`와 `world/dimensions/.../paper-world.yml`을 만들게 합니다. `/gccheck`에 오버월드·네더 `anti-xray is off` WARN이 나오는지 봅니다.
3. 위 세 파일 내용을 각 위치에 넣습니다(기본값 파일은 `anticheat.anti-xray` 블록만 교체).
4. 다시 시작해 로그와 `/gccheck`의 `anti-xray` 항목이 모두 `ok`인지 확인합니다.
5. 관전자 모드로 땅속을 보며 가짜 광물이 섞여 보이는지, 서바이벌로 동굴·채굴 시 이상한 블록이 드러난 면에 남지 않는지 봅니다.
6. spark(`/spark profiler`, `/spark tps`)로 꺼짐·켜짐 상태의 TPS·MSPT와 네트워크를 비교합니다.

## 운영 서버 적용 절차 (별도 승인 후)

1. **현재 운영 설정 확인:** 운영 서버의 `config/paper-world-defaults.yml`의 `anticheat.anti-xray` 블록과 각 월드 `paper-world.yml`에 anti-xray 덮어쓰기가 있는지 확인합니다. 스폰 하늘섬 같은 추가 월드가 있으면 그 월드 이름과 폴더를 확인합니다.
2. **백업:** 서버를 멈춘 뒤 아래 파일을 날짜를 붙여 다른 폴더에 복사합니다.
   - `config/paper-world-defaults.yml`
   - `world/dimensions/minecraft/overworld/paper-world.yml`
   - `world/dimensions/minecraft/the_nether/paper-world.yml`
   - `world/dimensions/minecraft/the_end/paper-world.yml`
   - 추가 월드의 `paper-world.yml`
3. **적용:** 기본값 파일의 `anticheat.anti-xray` 블록만 교체하고, 네더·엔드 파일에 블록을 추가합니다. 광물 없는 추가 월드는 `enabled: false`로 두고 GameCore `config.yml`의 `preflight.anti-xray-exempt-worlds`에 이름을 넣습니다.
4. **시작·확인:** 서버 로그에 YAML 오류가 없는지, `/gccheck`의 `anti-xray` 항목이 모두 `ok`인지 확인합니다.
5. **관찰:** 첫 며칠은 spark로 TPS·MSPT를 보고, FPS 저하 불만을 모읍니다(필요하면 `- air` 제거).

### 롤백

- 빠른 끄기: 서버를 멈추고 기본값 파일과 네더 파일의 `enabled: true`를 `false`로 바꾼 뒤 시작합니다.
- 완전 되돌리기: 서버를 멈추고 백업한 파일들을 원래 자리에 그대로 복사한 뒤 시작합니다.
- 어느 경우든 월드 데이터는 바뀌지 않았으므로 월드 복구는 필요 없습니다.
