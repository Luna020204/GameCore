# 데이터베이스 (GC-002)

GameCore의 모든 영구 데이터(플레이어 계정, 지갑과 원장, 이후 Claim·시장·터미널)는 SQLite 파일 하나에 저장합니다. 코드는 `com.ourserver.gamecore.database`에 있습니다. 이 문서는 **DB를 사용하는 기능을 개발할 때 지켜야 할 공통 규칙**입니다. 서버 운영자용 설정과 백업·복구는 [README의 데이터베이스 절](../README.md#데이터베이스)에 있습니다.

## 구성 요소

| 클래스 | 역할 |
|---|---|
| `DatabaseManager` | SQLite 연결 하나와 그 연결을 쓰는 유일한 스레드 `GameCore-DB`를 소유. `submit()`, `inTransaction()`, `close()` |
| `SqlWork<T>` | DB 스레드에서 실행할 작업. `T run(Connection) throws SQLException` |
| `ConnectionGuard` | 작업에 넘기는 보호된 연결 (package-private) |
| `SqlGuard` | 작업이 준비하는 SQL 문장 검사 (package-private) |
| `Migration`, `Migrations`, `MigrationRunner`, `MigrationResult` | 스키마 버전 관리 |
| `DatabaseBootstrap` | 시작 시 열기와 마이그레이션을 하나의 마감 시각 안에서 실행 |
| `DatabaseSettings` | `config.yml`의 DB 설정 검증 |
| `DatabaseException`, `MigrationException`, `DatabaseStartupException`, `CommitOutcomeUnknownException` | 오류 종류 |

## 스레드 모델: `GameCore-DB` 하나

- SQLite 연결은 **하나**이고, 그 연결은 전용 단일 스레드 `GameCore-DB`만 사용합니다. 작업은 들어온 순서대로 하나씩 실행되므로 두 작업이 연결을 동시에 쓰는 일이 없습니다.
- **서버 메인 스레드는 DB 결과를 기다리지 않습니다.** 예외는 플러그인 시작 시 `DatabaseBootstrap`과 그 뒤의 원장 유형 검사(플레이어 접속 전, 각각 `startup-timeout-seconds` 제한이 있어 합쳐서 최대 2배), 그리고 종료 시의 `close`(`shutdown-timeout-seconds` 제한)입니다.
- 작업 안에서는 **Paper API를 호출하지 않습니다.** 결과를 받은 뒤 서버 스케줄러로 메인 스레드에 돌아가 게임 상태를 바꿉니다.

```java
database.submit(connection -> repository.find(connection, uuid))
        .thenAcceptAsync(account -> { /* 메인 스레드: 게임 상태 변경 */ },
                task -> Bukkit.getScheduler().runTask(plugin, task));
```

- `thenAccept`처럼 이름에 `Async`가 없는 콜백은 DB 스레드에서 실행될 수 있습니다. 이어지는 처리는 `...Async`와 스케줄러로 넘깁니다.
- 작업에는 `Player` 같은 게임 객체를 넘기지 않고 `UUID`, 문자열, 숫자 같은 값만 넘깁니다.

## `submit()`과 `inTransaction()`

| 상황 | 사용할 API |
|---|---|
| 읽기, 또는 문장 **하나**로 끝나는 쓰기 | `submit(work)` (auto-commit) |
| 문장 **두 개 이상**을 쓰는 작업, 읽은 값으로 판단해 쓰는 작업 | `inTransaction(work)` |

- `inTransaction()`은 `BEGIN IMMEDIATE`로 시작합니다. 작업이 정상 반환되면 COMMIT, 예외(`SQLException`, `RuntimeException`, `Error` 모두)가 나면 ROLLBACK 합니다.
- 이 트랜잭션은 `DatabaseManager`가 실제 연결에서 **SQL `BEGIN IMMEDIATE` / `COMMIT` / `ROLLBACK`으로 직접** 관리하고, JDBC auto-commit 플래그는 계속 켜 둡니다. sqlite-jdbc의 `commit()`·`rollback()`은 끝나자마자 다음 트랜잭션(`begin immediate`)을 시작하는데, 그 단계가 잠금 경합으로 실패하면 **이미 커밋된 작업이 실패로 보고**되기 때문입니다(`DatabaseCommitRestartTest`로 재현). 트랜잭션 상태는 드라이버 플래그가 아니라 SQLite에 직접 확인합니다.
- 작업(`SqlWork`)과 마이그레이션 본문은 여전히 트랜잭션을 제어할 수 없습니다(아래 `ConnectionGuard`, SQL 규칙).

| 트랜잭션 결과 | 처리 |
|---|---|
| `BEGIN IMMEDIATE` 실패 (예: 다른 프로세스가 쓰기 잠금을 busy timeout 5초 넘게 보유 → `SQLITE_BUSY`) | 작업은 실행되지 않고 Future가 실패합니다. SQLite에 열린 트랜잭션이 없음이 확인되면 **FAILED가 아니며** 다음 작업은 정상 실행됩니다 |
| `COMMIT` 성공 | 커밋 확정 |
| `COMMIT` 실패, 트랜잭션이 아직 열려 있음 | 커밋되지 않았음이 확실합니다. ROLLBACK 후 COMMIT 오류를 보고하며 매니저는 계속 사용 가능 |
| `COMMIT` 실패, 트랜잭션이 이미 없음 | 커밋 여부를 증명할 수 없습니다. `CommitOutcomeUnknownException`으로 보고하고 **FAILED** |
| `ROLLBACK` 실패 | SQLite가 트랜잭션을 이미 끝냈으면 안전(커밋된 적 없음). 열려 있거나 확인할 수 없으면 연결을 닫고(SQLite가 롤백) **FAILED** |

복구 중 생긴 예외는 보고되는 원래 예외에 suppressed로 붙습니다.
- `submit()`으로 여러 문장을 쓰다가 중간에 실패하면 **앞 문장은 이미 커밋되어 남습니다.** 그래서 여러 문장 쓰기는 반드시 `inTransaction()`을 씁니다.
- 결과는 `CompletableFuture`로 받습니다. 실패 종류:
  - `DatabaseException`: 작업이 `SQLException`을 던짐 (cause에 원본)
  - `IllegalStateException`: DB가 열리지 않음·닫힘·FAILED, 또는 보호 장치가 거부한 호출
  - 작업이 던진 `RuntimeException`은 감싸지 않고 그대로 전달
- **중첩 트랜잭션은 없습니다.** 한 트랜잭션의 작업은 하나의 `SqlWork` 안에서 끝냅니다.

## 재진입 금지 (데드락 방지)

DB 스레드 안에서 `submit()`, `inTransaction()`, `close()`를 다시 부르면 **즉시 `IllegalStateException`**이 납니다. 같은 스레드가 자기 작업이 끝나기를 기다리면 영원히 멈추기 때문입니다. 작업 안에서 다른 DB 작업이 필요하면 같은 `Connection`으로 이어서 실행합니다.

## `ConnectionGuard`: 작업에 넘기는 연결

작업(`SqlWork`)과 마이그레이션 본문은 진짜 JDBC 연결이 아니라 **보호된 연결**을 받습니다. 연결의 트랜잭션과 상태는 `DatabaseManager`만 제어합니다.

**거부하는 것 (`IllegalStateException`)**

| 분류 | 항목 |
|---|---|
| 트랜잭션·연결 제어 | `setAutoCommit`, `commit`, `rollback`, `setSavepoint`, `releaseSavepoint`, `close`, `abort`, 그 밖의 모든 `Connection.set…` |
| SQL 실행 경로 | `createStatement()`, `prepareCall()`, `Statement.execute/executeQuery/executeUpdate/executeLargeUpdate/addBatch(String sql)` |
| 우회 | `unwrap()` (`isWrapperFor()`는 항상 false) |
| SQL 내용 | [SQL 규칙](#sql-규칙)에 어긋나는 문장 |
| 보관 | 작업이 끝난 뒤 연결, Statement, ResultSet 사용 |

- `statement.getConnection()`, `resultSet.getStatement()`, `metaData.getConnection()`도 보호된 객체를 돌려줍니다.
- **작업이 끝날 때마다 연결 상태를 검사합니다.** 트랜잭션이 열린 채 남아 있으면 롤백하고 그 작업을 **실패로 보고**합니다(작업이 정상 반환했더라도). 롤백이 실패하거나 상태를 확인할 수 없으면 DB는 [FAILED](#failed-상태)가 됩니다.

**한계:** 실수를 막는 장치이지 악의적인 코드를 막는 보안 경계가 아닙니다. 같은 JVM 안의 코드는 리플렉션으로 진짜 객체에 접근할 수 있고, `DriverManager.getConnection()`으로 DB 파일에 따로 연결할 수 있습니다. **둘 다 금지입니다.**

## SQL 규칙

1. **모든 SQL은 `prepareStatement()`로 준비하고, 값은 `?`로 바인딩합니다.** 문자열을 이어 붙여 SQL을 만들지 않습니다. 테이블·열 이름은 코드의 고정 문자열입니다.
2. **문자열 하나에는 문장 하나만** 넣습니다. sqlite-jdbc는 첫 문장만 실행하고 나머지를 조용히 버리기 때문에, 두 번째 문장이 있으면 실행 전에 거부합니다.
   - 끝의 `;` 하나와 그 뒤의 주석은 허용합니다.
   - 문자열(`'a;b'`, `''` 이스케이프), 따옴표 식별자(`"…"`, `` `…` ``, `[…]`), 주석(`--`, `/* */`) 안의 `;`는 문장 구분이 아닙니다.
3. 다음 문장은 작업과 마이그레이션 본문에서 거부합니다.

| 거부 | 이유 |
|---|---|
| `BEGIN`, `COMMIT`, `END`, `ROLLBACK`, `SAVEPOINT`, `RELEASE` | 트랜잭션은 `DatabaseManager`가 제어 |
| `ATTACH`, `DETACH` | 공유 연결이 보는 DB 목록이 바뀜 |
| `VACUUM` (`VACUUM INTO` 포함) | `VACUUM INTO`는 임의 경로에 파일을 씀. 백업은 이 패키지의 `DatabaseBackups`만 `submitInternal`로 실행하고, 대상은 항상 `backups/` 폴더 안의 정해진 이름입니다(아래 백업 절) |
| `load_extension(...)` 호출 | 네이티브 코드 로딩. 따옴표로 감싼 이름도 거부하며, 문자열·주석 안의 글자는 해당하지 않음 |
| 허용 목록 밖의 `PRAGMA` | 연결 설정이 바뀌어 다음 작업에 영향 (아래 표) |
| 빈 문장, 닫히지 않은 따옴표·`[`·`/*` | 해석 불가 |

**확장 로딩:** sqlite-jdbc 3.49.1.0은 확장 로딩이 기본으로 꺼져 있어 `load_extension()`이 SQLite 단계에서도 `not authorized`로 실패합니다(테스트로 확인). `SqlGuard`의 거부는 그 위의 이중 방어입니다. 연결 설정에서 확장 로딩을 켜지 않습니다.

### PRAGMA 읽기 전용 허용 목록

| 형태 | 허용하는 이름 | 제한 |
|---|---|---|
| `PRAGMA 이름` | `application_id`, `busy_timeout`, `collation_list`, `compile_options`, `data_version`, `database_list`, `encoding`, `foreign_key_check`, `foreign_keys`, `freelist_count`, `integrity_check`, `journal_mode`, `page_count`, `page_size`, `quick_check`, `synchronous`, `table_list`, `user_version` | 인자 없이 읽기만. **`= 값`과 `(값)` 형태 모두 거부** (`journal_mode(DELETE)`처럼 괄호로도 설정이 바뀜) |
| `PRAGMA 이름(대상)` | `table_info`, `table_xinfo`, `index_list`, `index_info`, `index_xinfo`, `foreign_key_list`, `foreign_key_check`, `integrity_check`, `quick_check` | 인자는 이름·문자열·숫자 하나 |

그 밖의 PRAGMA, 스키마를 붙인 이름(`main.table_info`), 따옴표로 감싼 PRAGMA 이름은 거부합니다. 연결 설정(`journal_mode = WAL`, `foreign_keys = ON`, `busy_timeout = 5000`)은 `DatabaseManager`가 연결을 열 때 직접 적용하며 이 검사를 거치지 않습니다. 허용 목록 추가는 읽기 전용인지 검토한 뒤 코드 리뷰로 결정합니다.

### `CREATE TRIGGER`

`CREATE [TEMP|TEMPORARY] TRIGGER … BEGIN 문장; 문장; END`만 본문 안의 `;`를 허용합니다.

- `BEGIN` 앞에 `;`가 있으면 거부합니다.
- 본문은 `CASE`에 짝지어지지 않은 첫 번째 `END`에서 끝납니다. 그 뒤에는 `;` 하나만 올 수 있습니다.
- 본문 안의 `BEGIN`, `END`가 없는 본문, `BEGIN … END` 본문이 없는 트리거는 거부합니다.
- 트리거 본문에서 `end`, `case`를 따옴표 없이 열 이름으로 쓰면 거부될 수 있습니다. 따옴표(`"end"`)로 감쌉니다.

### 검사기의 한계

`SqlGuard`는 **SQL 파서가 아닙니다.** 토큰(단어, 문자열, 따옴표 식별자, 주석, `;`)으로 나눈 뒤 위 규칙만 적용합니다. 판단이 애매하면 거부하는 쪽으로 설계했으므로, 정상 SQL이 거부되면 위 규칙에 맞게 문장을 고칩니다. SQL 문법이 맞는지는 SQLite가 판단합니다.

## Repository 설계 규칙

```java
// 도메인 타입만 보이는 인터페이스
public interface PlayerRepository {
    Optional<PlayerAccount> find(Connection connection, UUID id) throws SQLException;
    void insert(Connection connection, PlayerAccount account) throws SQLException;
}

// SQLite 구현
final class SqlitePlayerRepository implements PlayerRepository { ... }

// 서비스가 스레드와 트랜잭션 경계를 정함
database.inTransaction(connection -> {
    PlayerAccount account = players.find(connection, id).orElseGet(...);
    players.insert(connection, account);
    return account;
});
```

- **Repository 메서드는 `Connection`을 인자로 받는 동기 메서드**입니다. 스스로 `submit()`을 부르거나 연결·트랜잭션을 관리하지 않습니다. 그래야 서비스가 여러 Repository를 **한 트랜잭션**으로 묶을 수 있습니다(예: 지갑 잔액 + 원장 기록).
- 비동기 처리와 트랜잭션 경계(`submit`/`inTransaction`)는 **서비스 계층**에서 정합니다.
- 인터페이스는 도메인 타입(`PlayerAccount`, `UUID`)만 노출합니다. 구현은 `Sqlite…Repository`로 이름 짓고 같은 기능 패키지에 둡니다.
- SQL 문자열은 구현 클래스의 상수로 둡니다. `ResultSet`과 `PreparedStatement`는 try-with-resources로 닫습니다.
- 시각은 UTC epoch 밀리초(`INTEGER`), 테이블·열 이름은 snake_case입니다.
- 테스트는 `@TempDir`에 만든 실제 SQLite 파일로 합니다.

## 마이그레이션

- 스키마 변경은 `Migrations.all()`에 **버전 순서대로 추가**합니다. 버전은 1부터 하나씩 늘립니다. 현재 목록: V1 `players`(GC-003, [docs/identity.md](identity.md#players-테이블-v1)), V2 `ledger_entry_types`·`wallets`·`ledger_entries`(GC-201, [docs/economy.md](economy.md#스키마와-마이그레이션)), V3 `market_sales`(GC-202, [docs/market.md](market.md#market_sales-테이블-v3)), V4 `claims`(GC-101, [docs/claims.md](claims.md#claims-테이블-v4)), V5 `claim_members`(GC-103), V6 `starter_vouchers`(GC-105), V7 `admin_events`(GDD 6.2, [docs/admin.md](admin.md)), V8 `playtest_milestones`(GDD 9.5, [docs/playtest.md](playtest.md)), V9 `market_price_history`(GDD 7.2·3.4, [docs/market.md](market.md)), V10 `player_settings`(MS-107, [docs/claims.md](claims.md)). 다음 마이그레이션은 V11입니다.
- 고정 DDL은 `Migration.ofStatements(version, description, "SQL", ...)`을 씁니다. **각 문자열은 만드는 시점에 [SQL 규칙](#sql-규칙)으로 검사**되며, 위반하면 `IllegalArgumentException`이 납니다. 데이터 이전처럼 코드가 필요하면 `new Migration(version, description, connection -> …)`을 쓰고, 본문은 보호된 연결을 받습니다.
- **배포한 마이그레이션은 수정·삭제하지 않습니다.** 고칠 것이 있으면 새 버전을 추가합니다. 기록된 설명이 코드와 다르면 시작을 거부합니다.
- 적용된 버전은 `schema_version`(`version INTEGER NOT NULL PRIMARY KEY`, `description TEXT NOT NULL`, `applied_at INTEGER NOT NULL`, UTC ms)에 기록되고 다시 실행되지 않습니다.
- **마이그레이션 하나와 그 버전 기록은 한 트랜잭션입니다.** 실패하면 둘 다 롤백되고, 같은 실행에서 먼저 성공한 버전은 남으며, 다음 시작 때 실패한 버전부터 다시 시도합니다. 본문은 트랜잭션을 제어할 수 없으므로 트랜잭션을 쪼갤 수 없습니다.
- 다음 경우 시작을 거부하고 DB를 바꾸지 않습니다: 버전 중복·건너뜀, DB 버전이 코드보다 높음(다운그레이드), 설명 불일치, `schema_version` 구조가 다름, `schema_version` 없이(또는 기록 없이) 다른 테이블이 있음.
- 상태 검사부터 마지막 적용까지 DB 스레드 작업 하나로 실행되므로 다른 GameCore DB 작업이 끼어들 수 없습니다.
- **현재 지원하지 않는 것:** `PRAGMA foreign_keys = OFF`가 필요한 SQLite식 테이블 재생성. 필요해지면 러너에 별도 절차를 설계합니다.

## FAILED 상태와 종료·재시작

- **FAILED가 되는 경우:** DB 작업 중 JVM `Error`(예: `OutOfMemoryError`, 롤백 중 발생 포함), 작업 후 연결 상태를 깨끗하게 되돌렸는지 확인할 수 없을 때, 또는 COMMIT 결과가 불명확할 때(`CommitOutcomeUnknownException`).
- **FAILED가 되지 않는 경우:** 다른 프로세스의 잠금 때문에 `BEGIN IMMEDIATE`나 쓰기가 `SQLITE_BUSY`로 실패하는 일반적인 잠금 경합. 그 작업만 실패하고, 연결 상태가 정상임이 확인되면 같은 매니저로 다음 작업이 실행됩니다.
- FAILED가 되면 대기 중인 작업을 취소하고, 새 작업을 거부하고(`IllegalStateException`, 메시지에 `FAILED`), 연결을 닫습니다. 열린 트랜잭션은 SQLite가 롤백합니다. SEVERE 로그가 남으며 **서버를 재시작해야 복구됩니다.**
- **종료(`close`)**: 새 작업을 거부하고, 대기 중인 작업을 순서대로 끝낸 뒤 연결을 닫습니다. `shutdown-timeout-seconds`를 넘기면 아직 시작하지 않은 작업은 실패 처리하고, 별도 스레드에서 한 번만 강제로 닫으며, 호출자는 최대 timeout + 1초만 기다립니다. 연결이 닫힌 것이 확인될 때만 `true`를 돌려줍니다.
- **시간 초과 후의 한계:** SQLite 안에서 이미 실행 중인 호출은 Java에서 멈출 수 없습니다. 시간 초과 뒤에도 그 작업이 커밋될 수 있고, 커밋됐는데 Future는 실패로 보고될 수 있습니다.
- **실패 보고가 "반영되지 않음"을 뜻하지는 않습니다.** 시간 초과, 종료 중 강제 닫기, `CommitOutcomeUnknownException`에서는 작업이 실제로 커밋됐을 수 있습니다. 그래서 Wallet/Ledger처럼 두 번 반영되면 안 되는 작업은 DB 계층과 별도로 **거래 ID의 UNIQUE 제약과 멱등성**이 필요합니다(재시작 후 같은 거래 ID를 조회해 이미 반영됐는지 확인). [GC-201](#후속-story에서-정할-도메인-규칙)에서 설계합니다.
- 시작 실패(설정 오류, 열기·마이그레이션 실패, 시작 시간 초과)이면 DB를 정리하고 GameCore를 비활성화합니다. 원인은 SEVERE 로그에 남습니다.

## 백업과 복구 (GDD 10.1, 10.3)

`DatabaseBackups`가 DB 파일 옆 `backups/` 폴더(기본 `plugins/GameCore/backups/`)에 복사본을 만듭니다.

| 종류 | 파일 이름 | 언제 | 정리 |
|---|---|---|---|
| 정기 | `gamecore-<UTC yyyyMMdd-HHmmss>.db` | `database.backup.interval-minutes`(기본 60분)마다, 그리고 `/gcbackup` | 최신 `database.backup.keep`개(기본 24)만 남기고 오래된 것 삭제 |
| 마이그레이션 전 | `premigration-v<기존 버전>-<UTC 시각>.db` | 시작할 때 **기존 DB에 적용할 마이그레이션이 있으면** 마이그레이션 직전 | 자동 삭제 안 함 |

- **만드는 방법:** DB 스레드에서 `VACUUM INTO`로 복사합니다. 서버가 쓰는 중에도 한 시점의 일관된 사본이 되고, WAL에만 있던 커밋도 들어갑니다. 사본은 `-wal` 없이 파일 하나입니다.
- **검사:** 사본을 읽기 전용 연결로 따로 열어 `PRAGMA quick_check`가 `ok`인지, `schema_version`의 버전을 확인합니다. 실패하면 사본을 지우고 실패로 보고합니다(SEVERE 로그).
- **마이그레이션 전 사본**은 시작 시간 제한(`startup-timeout-seconds`) 안에서 만듭니다. 실패하면 마이그레이션하지 않고 GameCore가 비활성화됩니다. 새 DB와 이미 최신인 DB는 복사하지 않습니다.
- `/gcbackup`(OP): 지금 정기 사본을 하나 만들고 경로, 스키마 버전, 크기를 알려 줍니다. 한 번에 하나만 실행하며, 이미 실행 중이면 정기 백업은 건너뜁니다.
- 같은 초에 두 번 만들면 `-1`, `-2`를 붙여 덮어쓰지 않습니다.
- `interval-minutes: 0`이면 정기 백업이 꺼지고 시작 로그에 경고가 남습니다. 마이그레이션 전 사본과 `/gcbackup`은 그대로 동작합니다.
- 테스트: `DatabaseBackupsTest`(데이터가 들어간 사본, 보관 개수, 같은 초, 마이그레이션 전 사본과 정리 제외, 새 DB·최신 DB는 복사 안 함, 손상 파일 거부, 설정 범위)

**복구 절차(SOP)**는 [README](../README.md#복구)를 따릅니다. 핵심: 서버 정지 → 현재 `gamecore.db`, `-wal`, `-shm`을 다른 폴더로 옮김 → 사본을 `gamecore.db` 이름으로 넣음(`-wal`·`-shm` 없이) → 시작 후 버전 로그 확인.

## WAL 백업·복구 주의사항

- DB는 WAL 모드입니다. 서버가 켜져 있는 동안 `gamecore.db-wal`, `gamecore.db-shm`이 함께 있고, 정상 종료 후에는 없어질 수 있습니다.
- **`-wal`, `-shm` 파일을 직접 지우지 않습니다.** 비정상 종료 뒤에는 커밋된 데이터가 `-wal`에만 있을 수 있습니다.
- 서버가 켜진 상태에서 **DB 파일을 직접 복사하지 않습니다.** 켜져 있을 때는 `/gcbackup` 또는 정기 사본을 씁니다.
- 직접 복사할 때는 **서버를 정상 종료한 상태에서** 세 파일을 함께 다룹니다. 다른 시점의 `-wal`을 섞지 않습니다.

## 후속 Story에서 정할 도메인 규칙

이 문서는 공통 규칙만 다룹니다. 다음은 각 Story에서 결정하고 해당 기능 문서에 적습니다.

| Story | 결정할 것 |
|---|---|
| GC-003 (MS-10) `players` | 결정됨: [docs/identity.md](identity.md) |
| GC-201 (MS-12) `wallets`, `ledger_entries` | 금액의 정수 최소 단위(`*_minor`), Transaction ID 멱등성과 UNIQUE 제약, 원장 행 불변, 잔액·원장 동일 트랜잭션, 시간 초과 후 결과 재확인 절차 |
| Claim, Market 등 | 각 도메인의 테이블·제약·보존 기간 |
