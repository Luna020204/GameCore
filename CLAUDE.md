# GameCore

A Paper plugin for our Minecraft server, built by a two-person team.
Repository: https://github.com/Luna020204/GameCore

## Stack

- Minecraft / Paper **26.3**. `paper-api` is pinned in `build.gradle.kts`; bump it only in its own PR.
- **Java 25**, set by the Gradle toolchain. Gradle itself needs `JAVA_HOME` pointing at a JDK 17 or newer (we use JDK 25).
- **Gradle** via the wrapper (`gradlew` / `gradlew.bat`). Don't use a globally installed `gradle`.
- Kotlin DSL build scripts. `run-paper` provides the local test server.
- IntelliJ IDEA. `.idea/` is not committed, so open the project by importing it from Gradle.

## Commands

Run these from the repo root. On Windows PowerShell or cmd, use `.\gradlew.bat` instead of `./gradlew`.

```bash
./gradlew build        # compile and package -> build/libs/GameCore-<version>.jar
./gradlew runServer    # start a local Paper 26.3 test server in ./run with the plugin loaded
./gradlew clean
```

The `run/` folder is gitignored. Accept the EULA there on the first run.

## Layout

- `src/main/java/com/ourserver/gamecore/`: plugin source. `GameCore` is the `JavaPlugin` entry point.
- `src/main/resources/plugin.yml`: plugin descriptor. Gradle fills in `${version}` from `gradle.properties`.
- Put each feature in its own subpackage (for example `gamecore.lobby`, `gamecore.command`) so we rarely edit the same files.

## Code conventions

- Use the Paper API only. No NMS or CraftBukkit internals, and no reflection into server classes.
- Use Adventure for all player-facing text (`Component`, `MiniMessage`). Don't use legacy `§` color codes or `ChatColor`.
- Touch the world, entities and inventories only on the main thread. Do I/O and database work asynchronously with the scheduler, then switch back to the main thread before touching game state.
- Register listeners and commands in `onEnable`. Clean up tasks and resources in `onDisable`.
- Don't keep `Player` references after the player quits. Store their `UUID` instead.
- Keep configuration in `config.yml` (loaded through `saveDefaultConfig()`) rather than hardcoding values.
- Indent with 4 spaces. Files are UTF-8 with LF line endings, which `.gitattributes` enforces.

## Git workflow (two people)

- Never commit directly to `main`. Branch from an up-to-date `main` using one of these prefixes: `feat/…`, `fix/…`, `chore/…`, `refactor/…`.
- Keep each PR small and focused. Before opening it, make sure `./gradlew build` passes.
- CI (`.github/workflows/ci.yml`) runs `./gradlew clean build` on Java 25 for every PR to `main`. It must pass before merging.
- The other person reviews and merges. Use squash merge to keep `main` linear.
- Before starting work, pull `main` and rebase or merge it into your branch.
- Write commit messages in the imperative mood with a short summary line (for example, "Add lobby countdown").
- Don't commit build output, `run/`, IDE files, or personal config (`.claude/settings.local.json`, `CLAUDE.local.md`, `.mcp.json`).

## Notes for Claude

- Ask before committing, pushing, creating branches, or opening PRs.
- After changing code, run `./gradlew build` and report the result.
- Don't change the Paper, Java, or Gradle versions unless someone asks.
- Put personal preferences in `CLAUDE.local.md` (gitignored), not in this file.
