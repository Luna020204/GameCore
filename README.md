# GameCore

우리 Minecraft 서버의 핵심 게임 시스템(Claim, 경제, 응축, 자동 판매 터미널 등)을 담은 Paper 플러그인입니다.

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

## 패키지 구조

소스는 `src/main/java/com/ourserver/gamecore/` 아래에 있습니다. 기능마다 하위 패키지를 따로 두어 서로 같은 파일을 덜 수정하도록 합니다.

| 패키지 | 내용 |
|---|---|
| `common` | 설정, 스케줄러 유틸, Result/Error, 커스텀 아이템 식별 |
| `database` | SQLite, 마이그레이션, Repository/트랜잭션 |
| `identity` | 플레이어 UUID 계정, 허가/거부 판정 |
| `claims` | 직사각형 Claim, 기간, 역할, 보호, 만료 |
| `economy` | 지갑, 거래 원장, 동적 시장 |
| `compression` | 자원 응축 Tier와 제작 |
| `terminal` | 자동 판매 터미널 |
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
