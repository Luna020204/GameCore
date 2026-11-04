# 플레이어 계정과 권한 검사 (GC-003)

GameCore는 플레이어를 Minecraft UUID로 식별하고, 모든 기능 모듈이 같은 방식으로 권한을 검사합니다. 코드는 `com.ourserver.gamecore.identity`(계정)와 `com.ourserver.gamecore.identity.permission`(권한)에 있습니다. DB 공통 규칙은 [database.md](database.md), 서버 운영자용 설정은 [README](../README.md#플레이어-계정-gc-003)에 있습니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `PlayerAccount` | 계정 record: UUID, 마지막 닉네임, 최초·최근 기록 시각 |
| `PlayerRepository`, `SqlitePlayerRepository` | `players` 테이블 접근. `Connection`을 받는 동기 메서드 |
| `PlayerAccountService` | 로그인 기록과 계정 조회. 결과는 `CompletableFuture` |
| `PlayerLoginHandler`, `PlayerLoginListener` | 접속할 때 계정을 기록하고, 실패하면 접속을 거부 |
| `IdentitySettings` | `identity.login-timeout-seconds` 검증 |
| `PermissionService`, `PermissionRegistry` | 공통 권한 검사와 그 구현 |
| `PermissionAction`, `PermissionTarget`, `PermissionContext`, `PermissionDecision`, `DenialReason`, `PermissionPolicy`, `PermissionPolicyProvider` | 권한 검사에 쓰는 타입 |

플러그인 안에서는 `GameCore#accounts()`와 `GameCore#permissions()`로 받습니다. 둘 다 플러그인이 켜져 있는 동안만 쓸 수 있습니다.

## `players` 테이블 (V1)

`Migrations.all()`의 첫 운영 마이그레이션입니다. 적용되면 `schema_version`에 `1 | Create players table`이 기록됩니다. GC-002에서 만든 버전 0 DB도 다음 시작 때 V1이 적용됩니다.

```sql
CREATE TABLE players (
    player_uuid     TEXT    NOT NULL PRIMARY KEY,
    last_known_name TEXT    NOT NULL,
    first_seen_at   INTEGER NOT NULL,
    last_seen_at    INTEGER NOT NULL,
    CHECK (typeof(player_uuid) = 'text' AND player_uuid GLOB '<8-4-4-4-12 소문자 16진수>'),
    CHECK (typeof(last_known_name) = 'text'
           AND length(last_known_name) BETWEEN 1 AND 64 AND trim(last_known_name) <> ''),
    CHECK (typeof(first_seen_at) = 'integer' AND typeof(last_seen_at) = 'integer'),
    CHECK (last_seen_at >= first_seen_at)
)
```

| 열 | 의미 |
|---|---|
| `player_uuid` | 계정의 식별자. `UUID.toString()` 형식(소문자 36자)으로 저장합니다. DB 제약이 대소문자, 16진수, 하이픈 위치, 길이를 강제합니다. **UUID 버전과 variant는 제한하지 않습니다**(정품 v4, 오프라인 v3, 프록시가 만든 UUID 모두 허용). 기본키이므로 같은 UUID는 한 행뿐입니다. |
| `last_known_name` | 마지막 로그인 때의 닉네임(1~64자, 공백만은 불가). 식별에는 쓰지 않으며 **UNIQUE가 아닙니다**. 닉네임은 다른 계정이 나중에 쓸 수 있기 때문입니다. 대소문자는 받은 그대로 저장합니다. |
| `first_seen_at` | 계정을 처음 만든 시각(UTC epoch ms), 즉 서버의 1차 접속 심사를 처음 통과해 기록된 시각입니다. **이후 절대 바뀌지 않습니다.** |
| `last_seen_at` | **마지막으로 로그인 기록을 처리한 시각**(UTC epoch ms). 1차 접속 심사를 통과한 로그인의 시각이며, 월드에 실제로 들어온 시각이나 접속 시간이 아닙니다. 뒤로 가지 않습니다: 더 이른 시각이 들어오면(서버 시계가 뒤로 간 경우) 시각과 닉네임을 모두 그대로 둡니다. |

닉네임으로 찾는 기능과 인덱스는 없습니다. 필요해지는 Story에서 새 마이그레이션으로 추가합니다.

## 계정 등록과 조회

```java
PlayerAccountService accounts = gameCore.accounts();

// 오프라인 플레이어도 UUID로 조회. 결과는 DB 스레드에서 완료됩니다.
accounts.find(uuid).thenAcceptAsync(account -> {
    // 메인 스레드: account.isPresent()이면 계정이 있음
}, task -> Bukkit.getScheduler().runTask(plugin, task));
```

| 메서드 | 동작 |
|---|---|
| `find(UUID)` | `Optional<PlayerAccount>`. 기록된 적이 없으면 empty. 저장된 행이 손상되었으면 실패 |
| `recordLogin(UUID, String name)` | 하나의 `inTransaction` 안에서 `INSERT … ON CONFLICT DO NOTHING`으로 없으면 만들고, 있으면 닉네임과 `last_seen_at`을 갱신한 뒤 다시 읽습니다. 결과 `LoginRecord(account, newAccount)`의 `newAccount`가 이번 호출로 계정을 만들었는지 알려 줍니다. 시각은 DB가 작업을 실행할 때가 아니라 **호출한 순간**입니다. 같은 UUID가 동시에 들어와도 계정은 하나만 생기고 `newAccount = true`는 한 번만 나옵니다. |

- `recordLogin`이 돌려준 Future를 취소해도 **기다리기만 멈추고 DB 작업은 계속됩니다.**
- 서비스는 Paper API를 호출하지 않습니다. 결과로 게임 상태를 바꾸려면 메인 스레드로 돌아갑니다([database.md](database.md#스레드-모델-gamecore-db-하나)).
- 계정은 1차 접속 심사를 통과한 로그인 때만 만들어집니다(아래 "로그인 처리 흐름"). 기록된 적 없는 UUID로 `find`하면 empty입니다.

## 로그인 처리 흐름

> **GC-201 PR3B에서 바뀐 점:** GC-003에서는 `AsyncPlayerPreLoginEvent`에서 계정을 기록했기 때문에, 그 뒤 화이트리스트나 밴에서 거부된 시도도 계정이 남았습니다. 지금은 구성 단계에서 기록하므로 **1차 접속 심사에서 거부된 시도는 계정이 남지 않습니다.** 이미 기록된 예전 계정은 그대로 있습니다. 같은 트랜잭션에서 지갑과 초기 지급도 기록합니다([economy.md](economy.md#로그인-연동-pr3b)). 무엇을 어디까지 확인했는지는 아래 "[검증 범위](#검증-범위)"에 있습니다.

`PlayerLoginListener`가 `AsyncPlayerConnectionConfigureEvent`를 **`HIGHEST`** 우선순위로 받습니다. 이 이벤트는 비동기로 실행되고 연결은 이벤트가 끝나기를 기다리므로, 여기서 기다려도 서버 틱이 멈추지 않습니다.

Paper 26.3-205의 순서는 다음과 같습니다(서버 코드 기준).

1. `AsyncPlayerPreLoginEvent` (GC-003의 기록 시점)
2. 서버 검사: 사용자 밴 → 화이트리스트 → IP 밴 → 정원
3. `PlayerConnectionValidateLoginEvent` 첫 번째 발생
4. 구성 단계 시작 → **`AsyncPlayerConnectionConfigureEvent` (지금의 기록 시점)**
5. 구성 완료 시 2번 검사 재실행, `PlayerConnectionValidateLoginEvent` 두 번째 발생
6. 월드 입장, `PlayerJoinEvent`

리스너는 다음 순서로 처리합니다.

1. 연결이 이미 끊겼으면 **아무것도 하지 않습니다.**
2. 프로필의 UUID와 이름을 읽습니다. 없으면 계정 없이 연결을 끊고, 예외를 던져 서버 로그에 남깁니다.
3. 허가(semaphore)를 하나 얻습니다. 없으면 즉시 거부합니다(아래 32개 제한).
4. `recordLogin`을 시작하고 최대 `identity.login-timeout-seconds`(기본 5초) 기다립니다.
5. 성공하면 아무것도 바꾸지 않습니다(신규 계정이면 INFO 로그). 실패하면 `connection.disconnect(메시지)`로 거부합니다. 그 사이 연결이 이미 끊겼으면 다시 끊지 않습니다.

이 이벤트는 취소할 수 없고, 리스너가 예외를 던져도 서버는 로그만 남기고 연결을 계속 진행합니다. 그래서 **예상하지 못한 예외에도 연결을 끊은 뒤 예외를 다시 던집니다.** `disconnect` 자체가 실패하면 플레이어를 막을 수 없습니다. 이때는 그 예외를 서버 로그에 남기는 것이 전부입니다.

GameCore는 **거부만 하고 허용은 하지 않습니다.**

### 거부되는 경우

| 원인 | 로그 (WARNING, `Refused login of <이름> (<UUID>): …`) |
|---|---|
| 제한 시간 초과 | `did not finish within Ns (N logins waiting). The database work was not cancelled and may still complete later.` |
| DB 오류, 닫힘·종료 중, FAILED | `the account could not be recorded` + 원인 |
| 미완료 작업 32개 | `32 account records are already waiting for the database` |
| 대기 중 인터럽트 | `interrupted while waiting …` (인터럽트 상태는 복원) |
| 기다리던 Future가 취소됨 | `waiting for the account record was cancelled …` |
| 잘못된 닉네임 | `the account could not be recorded` + `IllegalArgumentException` |
| 프로필에 UUID나 이름이 없음 | 위 형식이 아니라, 서버의 이벤트 오류 로그에 `IllegalStateException`으로 남습니다 |

플레이어에게 보이는 메시지: `Could not load your GameCore account. Please try again in a moment.`

**시간 초과 뒤의 커밋:** 로그인이 기다리기를 포기해도 DB 작업은 취소되지 않습니다(SQLite 안에서 실행 중인 호출은 멈출 수 없습니다). 그래서 거부된 뒤에 계정과, 같은 트랜잭션의 지갑과 초기 지급이 함께 기록될 수 있습니다. 전부 기록되거나 전부 기록되지 않으며, 다음 로그인은 기존 계정으로 처리되고 다시 지급하지 않습니다. 이렇게 뒤늦게 커밋되거나 실패할 때는 별도 로그가 남지 않습니다. 이 플레이어의 `New player account` 로그도 남지 않습니다.

**이미 접속한 플레이어**는 DB 장애가 나도 내보내지 않습니다.

### 미완료 작업 32개 제한과 Future 취소 보호

DB 큐는 크기 제한이 없습니다. DB가 멈춘 동안 로그인 작업이 끝없이 쌓이지 않도록, 로그인 처리기는 **DB에서 끝나지 않은 로그인 기록을 최대 32개**까지만 허용합니다.

- 허가는 작업을 큐에 넣기 **전에** 얻고, 없으면 기다리지 않고 거부합니다.
- 허가는 **DB 작업 자체가 끝났을 때** 돌려줍니다. 로그인이 시간 초과로 먼저 포기해도 작업이 끝날 때까지 허가를 쥐고 있습니다.
- 허가 반환은 `PlayerAccountService.startLogin`이 주는 `LoginWork.finished()`에 묶습니다. 이것은 `DatabaseManager`가 돌려준 원래 Future로, 작업이 끝까지 실행되었거나(커밋·롤백과 연결 검사 후) 앞으로 절대 실행되지 않을 때만 완료됩니다. 다른 곳에 넘기지 않으므로 누구도 일찍 완료하거나 취소할 수 없습니다. 로그인은 그 복사본(`result()`)을 기다리므로, 복사본을 취소해도 허가가 일찍 돌아오지 않습니다.
- 성공, 실패, 종료, 큐에 넣기 실패 등 모든 경로에서 정확히 한 번 돌려줍니다.

### 알려진 한계

- **현재 정책: 1차 접속 심사를 통과한 뒤 기록합니다. 실제 입장을 보장하지는 않습니다.**
  - **기록되지 않는 경우 (서버 코드 순서 기준, 서버 시험 전):** 사용자 밴, 화이트리스트, IP 밴, 정원 초과, 플러그인이 `AsyncPlayerPreLoginEvent`나 첫 번째 `PlayerConnectionValidateLoginEvent`에서 거부한 시도.
  - **기록된 뒤에도 끊길 수 있는 경우:** 구성 완료 시의 재검사(그 사이 밴이나 화이트리스트 변경, 정원 초과, 플러그인의 두 번째 `PlayerConnectionValidateLoginEvent` 거부), 같은 이벤트의 다른 플러그인, 클라이언트의 연결 종료. 연결이 끊겼는지는 한 시점의 확인일 뿐이어서, 확인한 직후에 끊겨도 기록은 진행됩니다.
  - 따라서 `players`에 행이 있거나 `last_seen_at`이 갱신됐다고 해서 그 플레이어가 **실제로 서버에 들어왔다는 뜻은 아닙니다.** "1차 접속 심사를 통과했고 GameCore가 계정 기록을 시작했다"는 뜻입니다. GameCore가 제한 시간 초과로 접속을 거부한 경우에도 DB 작업은 취소되지 않으므로, 나중에 작업이 끝나면서 계정이 기록될 수 있습니다([시간 초과 뒤의 커밋](#거부되는-경우)).
  - 예전 시험 기록: GC-003 구조에서는 Paper 26.3-205의 `white-list=true` 서버에서 계정이 기록된 다음 `You are not whitelisted on this server!`로 거부되는 것을 확인했습니다. 그때 기록된 계정은 DB에 남아 있을 수 있습니다.
- **구성 단계까지 진행한 뒤 거부됩니다.** DB 장애 때 플레이어는 GC-003보다 더 진행한 뒤(리소스 팩 처리 뒤일 수 있음) 접속이 끊깁니다.
- GameCore가 시작에 실패해 비활성화되면 이 리스너도 없으므로, 플레이어는 계정 기록 없이 접속할 수 있습니다(GameCore 기능도 모두 꺼진 상태). 서버 접속 자체를 막는 기능은 이번 범위 밖입니다.
- **입장하지 못한 플레이어에게도 지급될 수 있습니다.** 위의 "기록된 뒤에도 끊길 수 있는 경우"와 시간 초과 뒤의 커밋에서는 지갑과 초기 지급도 계정과 함께 남습니다. 회수하지 않으며, 다시 지급하지도 않습니다.
- **이 순서는 Paper 버전에 의존합니다.** Paper를 올릴 때 위의 이벤트 순서를 다시 확인해야 합니다.

### 검증 범위

| 어디서 | 확인한 것 |
|---|---|
| 실제 Paper 26.3-205 (격리 서버, 수동) | 정상 경로만: 신규 첫 접속(초기 잔액 0과 10000), 잔액 0의 재접속과 서버 재시작 |
| JUnit, 실제 서비스와 임시 SQLite (`GameCoreEconomyLoginTest`, `WalletShutdownRecoveryTest`) | 계정·지갑·지급의 원자성, 동시 로그인 20건, 33번째 거부, 재시작, 참여자 실패 시 롤백, 시간 초과 뒤의 커밋과 실패, 지갑 없는 기존 계정, 트랜잭션 중 강제 닫기. Paper는 실행하지 않습니다 |
| JUnit, 가짜 연결 (`PlayerLoginListenerTest`) | 리스너가 언제 `disconnect`를 부르는지. 실제 연결이 어떻게 반응하는지는 확인하지 못합니다 |

**실제 서버에서 시험하지 않은 것:** 화이트리스트, 사용자 밴, IP 밴, 정원 초과, 플러그인 거부로 계정이 남지 않는지(서버 코드 순서에 근거한 판단입니다), 구성 단계에서 `disconnect`가 실제로 접속을 막는지(DB 장애와 시간 초과 때의 거부가 여기에 달려 있습니다), 구성 완료 시 재검사 거부, 기록 직후의 연결 종료, 구성 단계가 접속 중 다시 시작되는 경우, 초기 잔액이 양수일 때의 재접속, V1 DB의 업그레이드, 프로세스 강제 종료.

## 권한 검사

### 타입

| 타입 | 설명 |
|---|---|
| `PermissionAction` | 행동. `id()` 문자열로만 식별합니다(`모듈.행동`, 소문자·숫자·`_`, 점 1개 이상, 64자 이하. 예: `claim.break_block`). 같은 id면 클래스가 달라도 같은 행동입니다. 보통 enum으로 선언합니다. |
| `PermissionTarget` | 대상. 모듈마다 구현합니다(예: 나중의 Claim 대상). 정책이 필요한 값을 호출하는 쪽이 메인 스레드에서 미리 담아 넘깁니다. `describe()`는 로그 전용이며 판정이 실패할 때만 호출됩니다. |
| `PermissionContext` | `actorId`(행위자 UUID) + `target`. 둘 다 필수입니다. 계정 존재 여부는 확인하지 않습니다. |
| `PermissionDecision` | sealed: `Allow`(공유 인스턴스) 또는 `Deny(DenialReason reason, Component message)`. `message`는 플레이어에게 보여 줄 Adventure 텍스트입니다. |
| `DenialReason` | 로그·테스트용 코드. 기본 제공: `no_policy`, `check_failed`, `invalid_request`. 모듈은 `claim.not_member`처럼 자기 코드를 만듭니다. |

### 정책 등록 예시

정책은 **GameCore가 시작할 때만** 등록합니다. `build()` 이후에는 바꿀 수 없고, 그래서 잠금 없이 어느 스레드에서나 읽을 수 있습니다. 같은 action id를 두 번 등록하면 시작이 실패합니다.

```java
// 모듈의 행동
enum StashAction implements PermissionAction {
    OPEN("stash.open");
    private final String id;
    StashAction(String id) { this.id = id; }
    @Override public String id() { return id; }
}

// 모듈의 대상: 정책에 필요한 값을 담음 (메인 스레드에서 만듦)
record StashTarget(UUID ownerId) implements PermissionTarget {
    @Override public String describe() { return "stash of " + ownerId; }
}

// 모듈의 정책 제공자. GameCore.startModules()의 policyProviders 목록에 추가합니다.
PermissionPolicyProvider stashPolicies = builder -> builder.register(
        StashAction.OPEN, StashTarget.class,
        (actorId, stash, action) -> stash.ownerId().equals(actorId)
                ? PermissionDecision.allow()
                : PermissionDecision.deny(new DenialReason("stash.not_owner"),
                        Component.text("This stash is not yours.")));
```

### 판정 규칙 (fail-closed)

`check(action, context)`는 예외를 던지지 않고, **등록된 정책이 명시적으로 `allow()`를 돌려준 경우에만** 허용합니다. 관리자 우회나 OP 예외는 없습니다.

| 상황 | 결과 |
|---|---|
| action·context가 null, `id()`가 null·형식 오류·예외 | `invalid_request` |
| 정책이 등록되지 않은 action | `no_policy` |
| 대상 타입이 정책의 타입과 다름 (정책은 실행하지 않음) | `invalid_request` |
| 정책이 `RuntimeException`, `StackOverflowError`, `LinkageError`를 던짐 | `check_failed` |
| 정책이 `null`을 돌려줌 | `check_failed` |
| 그 밖 | 정책의 결과를 **그대로** 돌려줌 |

기본 제공 거부의 플레이어 메시지는 모두 `You can't do that.`입니다. 내부 원인은 로그에만 남습니다. 같은 action의 같은 문제는 처음 한 번만 WARNING(실패면 스택 트레이스 포함)이고 이후는 FINE입니다. 로그에 넣는 id와 `describe()` 결과는 제어 문자·줄바꿈을 `?`로 바꾸고 120자로 자릅니다. 로그 기록이 실패해도 판정 결과는 바뀌지 않습니다.

**보장하지 않는 것:** `OutOfMemoryError` 등 그 밖의 `VirtualMachineError`는 잡지 않고 `check` 밖으로 전파됩니다. 그 상태에서는 정상적인 거부를 보장할 수 없습니다.

### 사용하는 쪽의 규칙

- **명시적 Allow일 때만 진행합니다.** 이벤트 핸들러는 "거부면 취소"가 아니라 "허용일 때만 진행, 그 밖(예외 포함)은 모두 취소"로 작성합니다.

  ```java
  PermissionDecision decision = permissions.check(StashAction.OPEN, new PermissionContext(player.getUniqueId(), target));
  if (!(decision instanceof PermissionDecision.Allow)) {
      event.setCancelled(true);
      if (decision instanceof PermissionDecision.Deny deny) {
          player.sendMessage(deny.message());
      }
  }
  ```

- **action id는 보안 경계가 아닙니다.** 어떤 코드든 아무 id로 action을 만들 수 있고, id는 누가 요청했는지 증명하지 않습니다. 정책은 행위자 UUID, 대상, 자기 권한 데이터를 직접 확인하고 호출하는 쪽의 다른 주장을 믿지 않습니다.
- `Player` 객체가 아니라 UUID를 넘깁니다.

### 정책의 스레드 안전성과 블로킹 금지

- `check`는 **어느 스레드에서든** 호출될 수 있습니다(메인 스레드의 블록 이벤트, 비동기 채팅 이벤트 등). 정책은 스레드 안전해야 하며 바꿀 수 없는 스냅샷이나 동시성 자료구조만 읽습니다.
- 정책 안에서 **DB 작업과 대기를 하지 않습니다**: `submit`, `inTransaction`, `Future.get`, `join`, `Thread.sleep` 금지. DB 데이터는 미리 비동기로 읽어 메모리에 두고, 준비되지 않았으면 거부합니다.
- 정책 안에서 Bukkit 월드 API를 쓰지 않습니다.
- 반환 타입이 동기이고 permission 패키지가 DB·계정 서비스에 의존하지 않는다는 것은 테스트로 확인하지만, **정책이 다른 경로로 블로킹하는 것까지 막지는 못합니다.** 5 ms보다 오래 걸린 판정은 action마다 한 번 WARNING을 남깁니다(결과는 바꾸지 않음).

## GC-003 범위 밖 (후속 Story)

| 기능 | Story |
|---|---|
| `wallets`, `ledger_entries` 마이그레이션(V2 이후), 지갑·원장 | GC-201 (MS-12) |
| Claim Owner / Manager / Member 역할과 블록·컨테이너 보호 정책 | GC-103 |
| Auto-Sell Terminal 소유자·수령자 등록과 권한 | GC-305 |
| 산업 장치 권한 | GC-402 |
| 관리자 권한·우회, 관리자 GUI | 미정 (이번 범위 제외) |
| 닉네임으로 계정 찾기 | 필요해지는 Story |
| GameCore 시작 실패 시 서버 접속 차단 | 미정 |
