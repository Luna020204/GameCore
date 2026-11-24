# GameCore

우리 Minecraft 서버 **SlabByte**(Survival SMP, `SURVIVAL · ECONOMY · AUTOMATION`)의 핵심 게임 시스템(Claim, 경제, 응축, 자동 판매 터미널 등)을 담은 Paper 플러그인입니다. 브랜드와 화폐 정책은 [docs/branding.md](docs/branding.md)에 있습니다.

## 요구 사항

| 항목 | 버전 |
|---|---|
| Minecraft / Paper | 26.3 (`paper-api`는 `build.gradle.kts`에 고정) |
| Java | 25 (Gradle Toolchain이 지정) |
| Gradle | 저장소의 Wrapper(`gradlew`, `gradlew.bat`) 사용. 전역 설치된 `gradle`은 쓰지 않습니다. |

Gradle을 실행하려면 `JAVA_HOME`이 JDK 17 이상을 가리켜야 합니다. 팀은 JDK 25를 사용합니다.

## 설치

1. 저장소를 클론합니다.

   ```bash
   git clone https://github.com/Luna020204/GameCore.git
   ```

2. IntelliJ IDEA에서 **File → Open**으로 `build.gradle.kts`를 열고 **Open as Project**를 선택해 Gradle 프로젝트로 가져옵니다. `.idea/`는 커밋하지 않으므로 각자 Gradle에서 가져옵니다.
3. **Settings → Build, Execution, Deployment → Build Tools → Gradle**에서 Gradle JVM을 JDK 25로 맞춥니다.

## 빌드와 테스트

저장소 루트에서 실행합니다. Windows PowerShell이나 cmd에서는 `./gradlew` 대신 `.\gradlew.bat`을 씁니다.

```bash
./gradlew clean build
```

빌드 결과물은 `build/libs/GameCore-<version>.jar`입니다. `build`는 테스트도 함께 실행합니다.

테스트만 실행하려면:

```bash
./gradlew test
```

테스트는 JUnit 5로 작성하고 `src/test/java`에 둡니다. 결과 리포트는 `build/reports/tests/test/index.html`에서 볼 수 있습니다.

## 로컬 테스트 서버

```bash
./gradlew runServer
```

`run/` 폴더에 Paper 26.3 서버를 받아 플러그인을 넣은 채로 실행합니다. `run/`은 Git에 올라가지 않습니다.

처음 실행하면 Minecraft EULA에 동의하지 않아 서버가 멈춥니다. [EULA](https://aka.ms/MinecraftEULA)를 읽고 동의한다면 `run/eula.txt`의 `eula=false`를 `eula=true`로 직접 바꾼 뒤 다시 실행합니다.

정상적으로 로딩되면 서버 로그에 다음 줄이 나옵니다.

```
[GameCore] GameCore <version> enabled
```

서버 콘솔에 `stop`을 입력하면 종료되고, `[GameCore] GameCore disabled`가 출력됩니다.

## 커스텀 아이템 테스트 명령어 (개발용)

커스텀 아이템 식별(GC-004)을 실제 서버에서 확인하기 위한 **개발·QA 전용** 관리자 명령어입니다. 플레이어용 게임 명령어가 아니며, 정식 명령어는 각 기능 티켓에서 따로 만듭니다.

ID 명명 규칙, 버전 관리, 새 아이템 등록 방법, 다른 모듈에서 쓰는 방법은 [docs/custom-items.md](docs/custom-items.md)에 정리되어 있습니다.

| 명령어 | 동작 |
|---|---|
| `/gamecore item give <id>` | 등록된 커스텀 아이템 1개를 실행한 플레이어에게 지급합니다. 인벤토리가 가득 차면 아무것도 지급하지 않습니다(바닥에 떨어뜨리지 않음). |
| `/gamecore item inspect` | 주 손에 든 아이템의 판정 결과, 재료, PDC 원본 값을 보여 줍니다. 표시 이름도 보여 주지만 판정에는 쓰지 않습니다. |

사용 조건:

- `config.yml`의 `debug.item-test-commands`가 `true`여야 합니다. **기본값은 `false`이며, 운영 서버에서는 반드시 `false`로 둡니다.** 꺼져 있으면 명령어와 테스트 아이템 `test_custom_item`(STICK, 버전 2)이 아예 등록되지 않습니다.
- 실행자에게 `gamecore.admin` 권한이 있어야 합니다. 기본값은 OP입니다.
- **설정을 바꾼 뒤에는 서버를 재시작해야 적용됩니다.** `/reload`는 쓰지 않습니다.

로컬 테스트 서버에서는 `run/plugins/GameCore/config.yml`을 수정합니다. 이 파일은 서버를 처음 실행할 때 만들어집니다. 켜져 있으면 서버 시작 로그에 경고가 출력됩니다.

### 식별 범위

커스텀 아이템은 PDC(PersistentDataContainer)에 저장된 **ID, 재료, 버전**으로만 판정합니다. 표시 이름과 Lore는 판정에 쓰지 않습니다.

| 판정 | 의미 |
|---|---|
| `NotCustom` | PDC에 GameCore 아이템 ID가 없음(바닐라 아이템, 이름만 바꾼 아이템 포함) |
| `Valid` | 등록된 ID, 재료 일치, 현재 버전 |
| `Outdated` | 등록된 ID, 재료 일치, 예전 버전 |
| `Malformed` | ID 형식이 틀렸거나 문자열이 아님 |
| `Unregistered` | 형식은 맞지만 등록되지 않은 ID |
| `MaterialMismatch` | 등록된 ID인데 재료가 다름 |
| `InvalidVersion` | 버전이 없거나, 1 미만이거나, 현재 버전보다 높음 |

**보장하는 것:** 서바이벌 플레이어는 PDC를 수정할 수 없으므로, 모루로 이름을 바꾸거나 일반 제작으로 만든 아이템은 커스텀 아이템으로 판정되지 않습니다.

**보장하지 않는 것:** PDC 식별은 암호학적 위조 방지가 아닙니다. PDC 값에는 서명이 없으므로 OP의 `/give`, 크리에이티브 모드, 다른 플러그인, NBT 편집 도구로 올바른 값을 쓰면 `Valid`로 판정됩니다. 정상 아이템을 복제한 아이템도 원본과 구분하지 않습니다. 따라서 OP·크리에이티브 권한과 서버 접근 관리가 전제 조건입니다.

## 응축 (Compression)

원본 자원 576개를 응축 아이템 1개(Tier 1)로 묶는 시스템입니다. 첫 베타에서 활성화된 응축 아이템은 **Condensed Bone Meal**(`condensed_bone_meal`) 하나입니다. 작업대 3×3의 9칸 모두에 바닐라 본밀을 64개씩(576개) 놓으면 결과 칸에 Condensed Bone Meal이 나옵니다. 클릭, Shift 클릭으로 가져갈 수 있고, 놓을 자리가 없으면 재료를 소비하지 않습니다. 레시피 책에는 나오지 않고 Crafter로는 만들 수 없습니다.

응축 아이템은 바닐라 방식으로 소비되지 않습니다. 비료로 쓸 수 없고, 디스펜서에서 발사되지 않으며, 뼈 블록·흰색 염료 같은 바닐라 제작이나 Crafter의 재료로도 쓰이지 않습니다. 바닐라 본밀과, 이름만 "Condensed Bone Meal"로 바꾼 본밀은 평소대로 동작합니다.

Tier 규칙, 자원 11종, ID 규칙, 막는 행동과 그 판정 기준, 작업대 제작 방법과 클릭 방식, 강제 종료 위험(R1~R4)은 [docs/compression.md](docs/compression.md)에 정리되어 있습니다.

## 터미널 (Terminal)

Auto-Sell Terminal과 그 재료입니다. 지금은 2단계 제작까지 있습니다. **Terminal Frame**(`terminal_frame`, GC-303)을 만든 뒤, Condensed Bone Meal과 합쳐 **Auto-Sell Terminal**(`auto_sell_terminal`, GC-304)을 만듭니다. Auto-Sell Terminal은 설치할 수 있고(GC-305), 설치한 통의 27칸에 호퍼로 재고를 모읍니다. 자동 판매(GC-306)는 아직 없습니다.

1단계: 작업대에 아래처럼 배치하면 Terminal Frame 1개가 나옵니다. 재료는 바닐라 아이템만 인정하고, 모루로 이름만 바꾼 아이템은 바닐라로 칩니다.

| | | |
|---|---|---|
| 철 블록 | 레드스톤 가루 | 철 블록 |
| 호퍼 | 상자 | 호퍼 |
| 금 주괴 | 레드스톤 비교기 | 금 주괴 |

2단계: Terminal Frame 1개와 Condensed Bone Meal 1개를 작업대 아무 칸에나 올리면 Auto-Sell Terminal 1개가 나옵니다. 바닐라 쇠창살이나 본밀로는 만들어지지 않고, Crafter로도 만들 수 없습니다.

설치된 터미널은 부수면 Auto-Sell Terminal 아이템과 재고가 그대로 떨어지고, 폭발·불로는 부서지지 않으며, 호퍼로 꺼낼 수 없습니다. Terminal Frame은 설치되지 않습니다. 두 아이템 모두 바닐라 제작 재료나 화로 연료로 쓰이지 않습니다. 레시피 책에는 나오지 않습니다. 자세한 규칙과 서버 테스트 목록은 [docs/terminal.md](docs/terminal.md)에 있습니다.

**터미널 census (GDD 6.2):** 5분마다 로드된 청크의 터미널을 세어 서버 로그에 한 줄, `plugins/GameCore/census/terminals-<UTC 날짜>.csv`에 한 행을 남깁니다. 판매 주기가 지금 그 터미널을 어떻게 처리할지에 따라 `ready`(다음 주기에 판매), `owner_offline`, `paused`, `claim_blocked`(Claim 만료), `stopped`(긴급 중단), `reserved`(예약된 판매 처리 중)로 나눕니다. 같은 행에 접속자·AFK 접속자(5분 이상 입력 없음), `ready`인데 소유자가 AFK인 터미널, 로드된 청크·강제 로드 청크·터미널이 있는 청크 수도 남깁니다. 언로드된 청크의 터미널은 서버가 볼 수 없고 판매하지도 않으므로 세지 않습니다. 읽기만 하며, 파일 쓰기는 메인 스레드 밖에서 합니다.

## 데이터베이스

GameCore는 서버 데이터를 SQLite 파일 하나에 저장합니다. SQLite 드라이버(`sqlite-jdbc`)는 Paper 서버에 이미 들어 있으므로 플러그인 JAR에 포함하지 않습니다. 테스트에서만 같은 버전을 `testRuntimeOnly`로 받습니다.

이 절은 서버 운영에 필요한 내용입니다. DB를 사용하는 코드를 작성할 때의 규칙(스레드, 트랜잭션, SQL 제한, Repository, 마이그레이션 작성법)은 [docs/database.md](docs/database.md)에 있습니다.

### 파일 위치

기본값은 `plugins/GameCore/gamecore.db`입니다. 위치는 `plugins/GameCore/config.yml`에서 바꿀 수 있지만, 플러그인 폴더 안의 상대 경로만 허용합니다. 절대 경로, `..`, 플러그인 폴더 밖을 가리키는 심볼릭 링크는 설정 오류로 처리됩니다.

DB는 WAL 모드로 열립니다. 서버가 켜져 있는 동안에는 같은 폴더에 `gamecore.db-wal`, `gamecore.db-shm` 파일이 함께 생깁니다. 정상 종료하면 WAL 내용이 본 파일에 반영되고 이 두 파일은 사라질 수 있습니다. 서버가 비정상 종료되면 남아 있으며, 다음 시작 때 SQLite가 이 파일로 복구합니다. **`-wal`, `-shm` 파일을 직접 지우지 마세요.**

### 설정 (`config.yml`)

| 키 | 기본값 | 허용 범위 | 설명 |
|---|---|---|---|
| `database.file` | `gamecore.db` | 플러그인 폴더 안의 상대 경로 | DB 파일 |
| `database.startup-timeout-seconds` | `30` | 정수 1~300 | DB 열기와 마이그레이션 전체에 주는 시간 |
| `database.shutdown-timeout-seconds` | `10` | 정수 1~60 | 종료 시 남은 DB 작업을 끝내고 파일을 닫는 시간 |
| `database.backup.interval-minutes` | `60` | 정수 0~1440 | 정기 백업 간격(분). 0이면 끔 |
| `database.backup.keep` | `24` | 정수 1~1000 | 남길 정기 백업 개수 |

값이 없거나, 정수가 아니거나, 범위를 벗어나면 GameCore는 `Invalid settings in config.yml: ...` 오류를 남기고 비활성화됩니다. 이 경우 DB 파일은 열지 않습니다.

### 시작과 종료

- 서버가 GameCore를 켤 때 DB를 열고 마이그레이션을 적용합니다. 이 과정 전체가 `startup-timeout-seconds` 안에 끝나지 않거나 실패하면, DB를 닫고 GameCore를 비활성화합니다. 데이터 없이 반쯤 켜진 상태로 동작하지 않습니다.
- 서버를 끌 때 남은 DB 작업을 순서대로 끝낸 뒤 연결을 닫습니다(`Closed SQLite database ...` 로그). `shutdown-timeout-seconds` 안에 끝나지 않으면 연결을 강제로 닫고, 확인되지 않으면 SEVERE 로그를 남깁니다. 이미 SQLite 안에서 실행 중인 작업은 중단되지 않으며 나중에 끝날 수 있습니다.
- DB 작업 중 JVM 오류(예: `OutOfMemoryError`)가 나거나 연결 상태를 확인할 수 없으면 DB는 FAILED 상태가 되어 모든 작업을 거부합니다. 로그에 `GameCore database is now FAILED`가 남으며, 서버를 다시 시작해야 합니다.

### 마이그레이션 (운영자가 볼 로그)

- 시작할 때 필요한 스키마 변경이 자동으로 적용되고, 적용된 버전은 DB의 `schema_version` 테이블에 기록됩니다. 정상이면 `Database ready at schema version N`이 출력됩니다.
- 마이그레이션이 실패하거나 DB 상태가 예상과 다르면(다운그레이드, 버전 기록 없이 테이블만 있는 DB 등) DB를 바꾸지 않고 GameCore를 비활성화합니다. 실패한 마이그레이션은 버전 기록과 함께 롤백되며, 다음 시작 때 다시 시도합니다.
- **이전 버전의 플러그인으로 되돌리면** DB 버전이 더 높아 시작을 거부합니다. 플러그인을 되돌릴 때는 그 전에 만든 백업으로 DB도 함께 되돌립니다.
- 마이그레이션 작성 규칙은 [docs/database.md](docs/database.md#마이그레이션)를 봅니다.

### 백업

GameCore가 `plugins/GameCore/backups/`에 자동으로 사본을 만듭니다(서버가 켜져 있어도 안전).

- **정기:** 60분마다 `gamecore-<UTC 시각>.db`. 최신 24개만 남습니다.
- **마이그레이션 전:** 플러그인 업데이트로 DB 스키마가 바뀌기 직전 `premigration-v<버전>-<UTC 시각>.db`. 자동으로 지우지 않습니다.
- **지금 하나:** OP가 `/gcbackup`.

사본은 만든 직후 무결성 검사(`quick_check`)를 통과한 것만 남습니다. 서버 밖에도 보관하려면 이 폴더의 파일을 복사하면 됩니다. 자세한 내용은 [docs/database.md](docs/database.md#백업과-복구-gdd-101-103)를 봅니다.

서버를 끈 상태에서 직접 복사할 수도 있습니다:

1. 서버 콘솔에서 `stop`으로 **정상 종료**합니다. 로그에 `Closed SQLite database ...`가 있는지 확인합니다.
2. `plugins/GameCore/` 폴더에서 `gamecore.db`와, 남아 있다면 `gamecore.db-wal`, `gamecore.db-shm`을 **함께** 복사합니다. 정상 종료 후에는 `.db` 파일만 있는 경우가 많습니다.
3. 백업 파일 이름에 날짜를 붙여 서버 밖에 보관합니다.

서버가 켜져 있는 동안 파일만 복사하면 일관되지 않은 백업이 될 수 있으므로, 이 방법은 서버를 멈춘 상태에서만 사용합니다.

### 복구

1. 서버를 정상 종료합니다.
2. 현재 `gamecore.db`, `gamecore.db-wal`, `gamecore.db-shm`을 다른 폴더로 옮겨 보관합니다(지우지 않습니다).
3. 백업한 파일을 모두 `plugins/GameCore/`에 넣습니다. 백업에 `-wal`, `-shm`이 없었다면 `.db` 파일만 넣습니다. 다른 시점의 `-wal` 파일을 섞으면 안 됩니다. **`backups/`의 자동 사본**은 파일 하나이므로 `gamecore.db`라는 이름으로 복사해 넣습니다(`-wal`·`-shm` 없음).
4. 서버를 시작하고 로그에서 `Database ready at schema version N`을 확인합니다.

## 플레이어 계정 (GC-003)

플레이어가 접속하면 월드에 들어오기 전, 구성 단계에서 Minecraft UUID로 계정을 만들거나 갱신하고 지갑이 없으면 만듭니다(`players`, `wallets` 테이블). 계정, 지갑, 초기 지급은 한 트랜잭션입니다. 닉네임이 바뀌어도 같은 계정입니다. 개발자용 설명과 권한 검사(PermissionService) 사용법은 [docs/identity.md](docs/identity.md), 지갑과 초기 지급은 [docs/economy.md](docs/economy.md)에 있습니다.

| 키 | 기본값 | 허용 범위 | 설명 |
|---|---|---|---|
| `identity.login-timeout-seconds` | `5` | 정수 1~30 | 접속하는 플레이어가 계정 기록을 기다리는 최대 시간 |
| `economy.starting-balance-minor` | `0` | 정수 0~10^15 | 지갑을 새로 만들 때 한 번 지급하는 금액(100 minor = $1). 바꿔도 이미 있는 지갑에는 소급하지 않습니다 |

기존 `config.yml`에 이 키가 없으면 기본값(5초, 0 minor)을 씁니다. 값이 잘못되면 데이터베이스 설정과 같이 `Invalid settings in config.yml: ...`를 남기고 GameCore가 비활성화됩니다.

**지갑과 초기 지급은 로그인에서만 만들어집니다**(D16). 이미 지갑이 있는 플레이어는 오프라인이어도 거래할 수 있습니다. **초기 지급을 0보다 크게 올리기 전에** 이미 지갑을 받은 플레이어에게는 소급되지 않는다는 점을 확인하세요. 자세한 내용은 [docs/economy.md](docs/economy.md#지갑-생성과-초기-지급-pr3-d16)에 있습니다.

계정이나 지갑을 기록하지 못하면 GameCore가 접속을 거부합니다. 플레이어에게는 `Could not load your GameCore account. Please try again in a moment.`가 보이고, 서버 로그에는 원인과 함께 `Refused login of <이름> (<UUID>): ...`가 WARNING으로 남습니다.

| 로그에 보이는 원인 | 의미 |
|---|---|
| `did not finish within 5s` | DB가 제한 시간 안에 응답하지 않음. 그 작업은 취소되지 않아 나중에 기록될 수 있음 |
| `32 account records are already waiting for the database` | DB가 밀려 있어 새 로그인을 바로 거부함 |
| `the account could not be recorded` | DB 오류, 종료 중, 또는 FAILED 상태 |

이미 접속한 플레이어는 DB에 문제가 생겨도 내보내지 않습니다. 새 플레이어는 `New player account: <이름> (<UUID>)`가 INFO로 남습니다.

**계정은 서버의 1차 접속 심사(밴, 화이트리스트, 정원)를 통과한 뒤에 기록됩니다.** 이 순서는 Paper 26.3-205의 서버 코드에서 확인한 것이고, 거부되는 접속을 실제 서버에서 시험하지는 않았습니다. 예전 버전(GC-003)에서 거부된 시도로 생긴 계정은 그대로 남아 있습니다. 또한 계정 기록 뒤에도 재검사나 연결 종료로 입장하지 못할 수 있어서, `New player account` 로그나 `players`·`wallets` 행이 있어도 실제로 서버에 들어왔다는 뜻은 아닙니다. 자세한 내용은 [docs/identity.md](docs/identity.md#알려진-한계)에 있습니다.

## 잔액 조회 명령어

| 명령어 | 동작 |
|---|---|
| `/balance`, `/bal` | 자기 지갑 잔액을 보여 줍니다. 예: `Your balance: $1,250`(100 minor = $1) |
| `/balance history [page]` | 자기 지갑 내역을 최신순으로 8개씩 보여 줍니다(1~10페이지). 예: `+$121.50 Auto-Sell Terminal payout · 5m ago · balance $1,121.50` |

- `gamecore.balance` 권한이 필요하고 기본값은 모든 플레이어 허용입니다. 다른 플레이어의 잔액은 볼 수 없고, 콘솔과 커맨드 블록에서는 쓸 수 없습니다.
- 조회만 합니다. 지갑을 만들거나 초기 지급을 하지 않으며, 지갑이 없으면 `You don't have a wallet yet.`이라고 알려 줍니다.
- DB 오류 때는 `Could not read your balance. Please try again in a moment.`가 보이고 서버 로그에 WARNING이 남습니다. 잔액을 0으로 표시하지 않습니다.

아직 잔액을 바꾸는 플레이어 명령은 없습니다. 자세한 동작은 [docs/economy.md](docs/economy.md#잔액-조회-명령-balance-bal-ms-62)에 있습니다.

## 오른쪽 사이드바 (MS-108)

접속한 플레이어 화면 오른쪽에 `SLABBYTE` 제목, `Balance`(지갑 잔액, 예: `$1,250`), `Claims`(소유한 활성 Claim 수), `SURVIVAL SMP`를 보여 줍니다. 4초마다(`sidebar.refresh-seconds`, 1~60) 갱신합니다. 잔액은 `/balance`와 같은 조회로 읽기만 하고, 지갑이 없거나 읽지 못하면 `-`로 보입니다. 다른 플러그인이 이미 스코어보드를 정한 플레이어에게는 보여 주지 않습니다. 켜고 끄기, 제목, 표시 항목은 `config.yml`의 `sidebar`에서 바꿉니다. 자세한 내용은 [docs/sidebar.md](docs/sidebar.md)에 있습니다.

## 안내 명령어 (`/guide`)

신규 플레이어용 설명입니다(GDD 9.4 진행 흐름, 9.5 신규 유저의 오류 이해도). `/guide`는 핵심 루프 5단계를 보여 주고, `/guide claim|sell|condense|terminal`은 단계별 명령어와 규칙을 설명합니다. 처음 접속한 플레이어에게는 `/guide`를 알려 주는 한 줄을 한 번 보냅니다.

- 권한 `gamecore.guide`, 기본값은 모든 플레이어 허용입니다. 고정된 글이라 콘솔에서도 쓸 수 있고, DB와 월드를 건드리지 않습니다.
- Starter Claim 크기·기간, Claim 개수·면적 한도, 요금 예시, 만료 경고, 30분 재Claim 금지, 응축 수량은 게임이 쓰는 상수에서 가져옵니다. 규칙을 바꾸면 안내도 같이 바뀝니다.
- 터미널 판매 주기(60초)만 `TerminalSellCycle`이 패키지 전용이라 따로 적었고, 테스트가 두 값이 같은지 확인합니다.

## 판매 명령어 (`/sell`)

서버에 자원을 팝니다(GC-204). 권한은 `gamecore.sell`(기본 허용)입니다.

- `/sell hand`: 손에 든 묶음, `/sell inventory`: 보관 칸 전부, `/sell preview`: 견적만
- 철 주괴·금 주괴·본밀(1개 = 1)과 정상 Tier 1 응축 아이템(1개 = 576)을 삽니다.
- **가격은 `config.yml`의 `market.resources`에 설정한 자원만 삽니다.** 기본 설정에는 가격이 없어서 설정 전에는 아무것도 팔리지 않습니다. 가격 수치는 베타 전 승인이 필요합니다.

`/market`(권한 `gamecore.market`)으로 현재 매입가, 추세 화살표, 24시간 변화율을 상자 화면으로 볼 수 있습니다(열어 두면 5분마다 갱신, `/market text`는 채팅으로). 실제 판매량과 가격 공식은 공개하지 않습니다. 가격은 10분마다 `market_price_history`에 기록되고, 기록이 24시간 전까지 거슬러 올라가기 전에는 변화율을 `-`로 보여 줍니다(GDD 3.4). `/gcecon`은 기간 중 최저·최고 가격도 보여 줍니다.

가격 함수, 판매 처리 순서, 위험은 [docs/market.md](docs/market.md)에 있습니다.

## Claim (GC-101~106)

땅을 빌려 보호하는 Claim의 첫 단계입니다. 활성 Claim 안에서는 역할이 없는 플레이어가 블록을 부수거나 놓거나 상자를 열 수 없고, 피스톤·폭발·호퍼·물·불로 뚫을 수도 없습니다(GC-103). 한 사람은 활성 Claim 3개, 합산 32,768블록²까지 가질 수 있습니다(GC-102). 소유자는 `/claim trust <플레이어> manager|member`로 역할을 줍니다. Claim Paper 한 장으로 최대 32×32 땅을 처음 7일 동안 Claim하고(종이 우클릭 → 원하는 곳에 서서 [Claim here]), `/claim paper`로 종이를 삽니다(기본 $1,500). 처음 접속하면 무료 Starter Claim Voucher를 한 장 받습니다. 연장은 `/claim renew`로 달러를 냅니다(블록당 하루 $0.20, 7일 10%·30일 25% 할인). 만료 24시간 전부터 경고하고, 만료되는 순간 보호가 풀리며, 그 뒤 30분 동안은 누구도 그 땅을 다시 Claim할 수 없습니다. `/claim pos1`·`/claim pos2`로 영역을 고르면(경계가 파티클로 보입니다), `/claim show`로 서 있는 Claim의 경계를 보고(`/claim border on`이면 주변 Claim 경계가 계속 보이고, 이 선택은 저장됩니다), `/claim info`로 서 있는 땅의 Claim을 봅니다(남의 Claim은 보호 여부만 보입니다). 관리자는 `/claim admin create <소유자> <일수>`로 테스트용 Claim을 만들 수 있습니다. 규칙과 남은 단계는 [docs/claims.md](docs/claims.md)에 있습니다.

## 관리자 도구 (`/gcadmin`)

OP(`gamecore.admin`)용입니다. `/gcadmin status`로 서버 상태, `/gcadmin autosell stop|resume`으로 Auto-Sell Terminal 긴급 중단·재개(재시작해도 유지), `/gcadmin wallet grant|take <플레이어> <금액>`·`wallet reset <플레이어>`로 테스터 지갑을 조정하고, `/gcadmin tx <거래 ID>`로 원장 항목을, `/gcadmin market`으로 시장 입력값을, `/gcadmin terminal`로 터미널 상세를, `/gcadmin log`로 관리자 기록을 봅니다. `/gcadmin claim expire-in <초>`는 Claim 만료를 시험하는 도구입니다. 관리자의 지갑 변경은 `admin.*` 사유와 `admin_events` 테이블로 실제 경제와 구분해 기록합니다. 자세한 내용은 [docs/admin.md](docs/admin.md)에 있습니다.

## 경제 흐름 리포트 (`/gcecon`)

OP(`gamecore.admin`)용입니다(GDD 3.4 "관리자만 신규 화폐 발행/회수를 볼 수 있도록", GDD 1 "Claim 유지 비용은 신규 플레이어가 감당할 수 있는가"). `/gcecon [시간]`(기본 24, 최대 720)은 그 기간의 원장을 읽기만 합니다.

- **발행(MINT)·회수(SINK)·이동(TRANSFER):** 사유별 합계와 건수를 보여 줍니다. `admin.*` 사유는 표시만 하고 "플레이로 생긴 돈"의 합계와 순증감에서는 뺍니다. 관리자 조정 순증감은 따로 보여 줍니다.
- **플레이어별:** 서버 판매 수입(`market.sell`, `terminal.sell`)과 Claim 지출(`claim.purchase`, `claim.renewal`), 그리고 수입이 지출의 몇 배인지 보여 줍니다. 합계가 큰 순으로 최대 10명입니다. 이름은 `players` 테이블의 마지막 이름입니다.
- 실패한 거래는 원장에 남지 않으므로 이 리포트에 나오지 않습니다.

## 서버 성능 기록 (`/gcperf`)

플레이테스트 동안 틱 시간과 메인 스레드 멈춤을 기록합니다(GDD 9.5 TPS/메인스레드 정지, 10.1 5~10인 부하에서 중단 없음).

- **멈춤 경고:** 한 틱이 `performance.stall-ms`(기본 1000, 100~60000) 이상 걸리면 바로 WARNING을 남깁니다. 예: `Main thread stall: tick 5123 took 1240 ms (threshold 1000 ms), 4 player(s) online`.
- **분 단위 CSV:** 끝난 UTC 1분마다 `plugins/GameCore/perf/ticks-<UTC 날짜>.csv`에 한 줄을 덧붙입니다. 열은 `minute_utc,ticks,tps,avg_ms,max_ms,slow_ticks,stalls,max_players`이고, `slow_ticks`는 50ms를 넘은 틱입니다. 파일 쓰기는 메인 스레드 밖에서 합니다. 서버를 끌 때 진행 중이던 1분은 쓰지 않습니다.
- **`/gcperf [분]`:** OP(`gamecore.admin`)용. 메모리에 있는 최근 기록(기본 10분, 최대 60분)을 최신순으로 보여 줍니다. 맨 위는 진행 중인 1분이라 TPS를 `-`로 표시합니다.
- 오래된 설정 파일에 `performance` 절이 없어도 기본값 1000으로 시작합니다.

## 원장 감사 (`/gcaudit`)

OP(`gamecore.admin`)용입니다(GDD 1 합격 조건 "치명적 금전 복제 0건, 재시작 뒤 지갑 일치", GDD 7.3). 이미 있던 `LedgerAudit`를 실행합니다.

- **검사 내용:** 지갑마다 잔액이 자기 원장 항목의 합과 같은지, 마지막 항목에 적힌 잔액이 지금 잔액과 같은지, 전체 잔액이 원장의 "만든 돈 − 없앤 돈"과 같은지 확인합니다.
- **결과:** PASS, MISMATCH, UNVERIFIABLE(합이 long을 넘어 계산 불가) 중 하나입니다. 채팅에는 불일치를 목록마다 5개까지 보여 주고, 개수는 전부 셉니다. 서버 로그에도 한 줄 남기며, 불일치가 있으면 WARNING입니다.
- **주의:** 아무것도 고치지 않습니다. 모든 지갑과 원장 항목을 읽고 그동안 다른 DB 작업이 기다리므로, 한 번에 하나만 실행하고 서버가 한가할 때 쓰세요.

## 베타 설정 점검 (`/gccheck`)

플레이테스트 전에 서버 설정이 베타 규칙과 맞는지 확인합니다(GDD 10.1 Go 조건, 2.2 PvP·사망 규칙, 3.1 서버 매입). 서버가 켜지면 한 번 자동으로 점검해서 문제를 WARNING으로 남기고, OP(`gamecore.admin`)는 `/gccheck`로 전체 결과를 볼 수 있습니다. 읽기만 합니다.

| 항목 | 경고 조건 |
|---|---|
| market | 철·금·본밀 중 `market.resources`에 가격 곡선이 없는 자원(그 자원은 `/sell`과 터미널이 사지 않음) |
| auto-sell | `/gcadmin autosell stop`으로 멈춰 있음 |
| backups | 정기 백업이 꺼져 있거나, 가장 최근 정기 사본이 간격의 2배보다 오래됨 |
| debug | `debug.item-test-commands`가 켜져 있음 |
| rules | 월드의 `keepInventory`가 켜져 있거나 PvP가 꺼져 있음 |
| anti-xray | 오버월드·네더에서 Paper 내장 Anti-Xray가 꺼져 있거나 `engine-mode: 1`, 주요 광물이 `hidden-blocks`에 없음, 높이 제한이 낮음 등(MS-109). Paper 설정 파일을 읽기만 하며, 엔드와 `preflight.anti-xray-exempt-worlds`에 적은 월드는 경고하지 않음. 권장 설정과 적용·롤백 절차는 [docs/anti-xray.md](docs/anti-xray.md) |

## 패키지 구조

소스는 `src/main/java/com/ourserver/gamecore/` 아래에 있습니다. 기능마다 하위 패키지를 따로 두어 서로 같은 파일을 덜 수정하도록 합니다.

| 패키지 | 내용 |
|---|---|
| `common` | 설정, 스케줄러 유틸, Result/Error, 커스텀 아이템 식별 |
| `database` | SQLite, 마이그레이션, Repository/트랜잭션 |
| `identity` | 플레이어 UUID 계정, 허가/거부 판정 |
| `claims` | 직사각형 Claim, 기간, 역할, 보호, 만료 |
| `economy` | 지갑, 거래 원장, 동적 시장 |
| `command` | 플레이어 명령어 |
| `guide` | 신규 플레이어 안내(`/guide`) |
| `compression` | 자원 응축 Tier와 제작 |
| `terminal` | 자동 판매 터미널 |
| `performance` | 틱 시간·멈춤 기록(`/gcperf`) |
| `preflight` | 베타 설정 점검(`/gccheck`), Paper Anti-Xray 설정 점검(MS-109) |
| `report` | 관리자용 경제 흐름 리포트(`/gcecon`) |
| `sidebar` | 오른쪽 사이드바: 잔액, Claim 수(MS-108) |
| `industry` | 고급 산업 장치(첫 베타 제외) |

`GameCore`가 `JavaPlugin` 진입점이고, 플러그인 정보는 `src/main/resources/plugin.yml`에 있습니다. `${version}`은 빌드할 때 `gradle.properties`의 값으로 채워집니다.

## CI

`main`으로 향하는 모든 Pull Request에서 GitHub Actions(`.github/workflows/ci.yml`)가 Java 25로 `./gradlew clean build`를 실행합니다. 테스트도 이 빌드에서 함께 실행됩니다.

**팀 규칙:** CI가 통과한 PR만 병합합니다. 저장소 설정으로 강제되지는 않으므로(비공개 저장소의 무료 플랜에서는 브랜치 보호를 쓸 수 없음) 병합하는 사람이 직접 확인합니다.

CI가 실패하면 실행 화면 하단의 **Artifacts**에서 `test-report`를 내려받을 수 있습니다. 압축을 풀고 HTML 리포트의 `index.html`을 열면 어떤 테스트가 왜 실패했는지 볼 수 있습니다. 예상 경로는 `reports/tests/test/index.html`입니다(`upload-artifact` 문서 기준이며, 실제 실패한 실행으로는 아직 확인하지 않았습니다). 이 파일은 7일간 보관되며, 컴파일 오류처럼 테스트 전에 실패한 경우에는 올라가지 않습니다.

## 협업 규칙

- `main`에 직접 커밋하지 않습니다. 최신 `main`에서 `feat/…`, `fix/…`, `chore/…`, `refactor/…` 브랜치를 만듭니다.
- PR은 작고 한 가지 목적에 집중합니다. PR을 열기 전에 `./gradlew build`가 통과하는지 확인합니다.
- 다른 한 명이 리뷰하고 Squash merge합니다.
- 비밀번호, API 키, 토큰 같은 민감한 정보는 커밋하지 않습니다. 로컬 비밀 값은 `.env` 같은 Git이 무시하는 파일에 둡니다.

코드 규칙과 자세한 작업 방식은 [CLAUDE.md](CLAUDE.md)를 참고합니다.
