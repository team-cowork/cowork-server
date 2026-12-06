# Contributing

Follow [AGENTS.md](AGENTS.md) and the matching [.claude/rules](.claude/rules); their explicit rules take precedence over this guide. Follow the owning module's patterns, keep code clear and type-safe, and comment only non-obvious logic or required contracts. Existing code does not override an explicit rule.

Spring MVC/JPA conventions apply to `cowork-team`, `cowork-channel`, `cowork-project`, and the Java-based `cowork-roadmap`. `cowork-preference` uses Kotlin, Vert.x, and PostgreSQL clients: do not add Spring/JPA annotations or blocking repository calls to its event loops. Go, C#, and TypeScript modules follow their own build files and documentation.

## Naming

| Type | Convention |
|------|------------|
| Service | `{Action}{Domain}Service`, with `{Action}{Domain}ServiceImpl` in `impl/`; the use-case method is usually `execute` |
| Shared helper | Name its responsibility, such as `TeamAccessGuard` or `TeamPermissionService` |
| Controller | `{Domain}Controller`; split by route or responsibility when needed |
| Entity | Domain name, such as `Team` or `Roadmap`; follow the module's mapping model and [database rules](.claude/rules/database.md) |
| Repository | `{Domain}Repository`; Spring business modules use Spring Data JPA, with native SQL for database-specific queries and locking |

Keep the module's DTO naming family. Action prefixes are optional for shared DTOs. Spring business DTOs live under `presentation/data/request` and `presentation/data/response`.

| Modules | Request examples | Response examples |
|---------|------------------|-------------------|
| `cowork-team`, `cowork-channel` | `CreateTeamRequest`, `CreateChannelRequest` | `TeamResponse`, `ChannelResponse` |
| `cowork-project`, `cowork-roadmap` | `CreateProjectReqDto`, `CreateRoadmapReqDto` | `ProjectResDto`, `RoadmapResDto` |

## HTTP input and DTOs

For Spring query parameters, use `@RequestParam` for one or two simple values. Use `@ModelAttribute` with a DTO for three or more values, or when validation is needed. Path variables and identity headers do not count as query parameters; route segments use `@PathVariable`.

Name query DTO parameters `queryReq`, or `searchReq` for searches. Preserve query string names when refactoring. For validated DTOs, use `@Valid` with `@ModelAttribute` and ensure Bean Validation is configured.

| Kotlin DTO annotation | Target |
|-----------------------|--------|
| Jackson, including `JsonProperty` and `JsonAlias` | `@field:` |
| Request body Swagger schema | `@get:Schema` |
| Query DTO Swagger schema | `@param:Schema` |
| Response Swagger schema | `@field:Schema` |
| Bean Validation constraints | `@field:`, with `@Valid` at the controller boundary |

These are project conventions; they do not describe every target Jackson supports. Java records and fields use ordinary annotations. Kotlin use-site targets do not apply to Vert.x `JsonObject` payloads. See [JVM conventions](.claude/rules/jvm-conventions.md).

## Architecture and transactions

| Layer | Responsibility |
|-------|----------------|
| Controller | Map routes, validate input, pass Gateway-forwarded identity to services, and return DTOs or lists |
| Service | Apply business rules and resource authorization, manage transactions, and convert entities through module factories such as `Response.of(entity)` or roadmap's `ResDto.from(entity)` |
| Repository | Access data through configured JPA/JDBC APIs and parameterized queries; keep business decisions in services |

QueryDSL is not configured in these modules. For another service's durable state, use local projections and follow the [service boundaries](.claude/rules/service-boundaries.md) and [Kafka projection rules](.claude/rules/kafka-projections.md).

### Responses

`cowork-team`, `cowork-channel`, and `cowork-project` disable the SDK response wrapper; `cowork-roadmap` excludes SDK auto-configuration. HTTP handlers, including Gateway's own handlers, return raw JSON success payloads. Gateway streams them into `CommonApiResponse.data` without parsing or buffering the complete payload. Payload size does not change the response format. Do not return `CommonApiResponse` from success handlers or infer envelopes from payload field names.

Keep `204 No Content`, `304 Not Modified`, HEAD, and empty success responses bodyless. Configured paths, storage relay, streaming media, encoded bodies, and unsupported content types bypass wrapping. JSON upstreams must return identity-encoded bodies. A successful response with a message returns a raw DTO containing that message as business data.

Gateway reads error bodies up to `gateway.response-wrapper.max-error-body-size` (64KB by default), takes the message from `message`, `error`, a JSON string, or plain text, and preserves optional error `data`. HTTP status determines the envelope's `status` and `code`. Oversized error bodies become a small common error with the original HTTP status and its default message; they are never relayed as raw JSON. This limit does not apply to success responses.

### Transactions

- Put Spring business transactions on service methods: `@Transactional` for writes and `@Transactional(readOnly = true)` for database reads. Do not put them on classes, controllers, or repository methods as substitutes for service boundaries.
- Write state changes and their outbox records in one transaction. Projection processors, checkpoint stores, and outbox writers may use method-level transactions for their own persistence units.
- Provider-only and cache-only methods do not need database transactions.
- Roadmap uses JPA for domain and projection storage, with native queries for MySQL-specific projection SQL. Projection data and checkpoints share the processor's transaction. Flush temporary node positions before saving the final order, and load entities after acquiring the roadmap lock.
- Preference uses explicit Vert.x SQL transactions.

## Injection and Kotlin style

- Use constructor injection for dependencies and configuration values, or a configuration properties object. Kotlin dependencies use constructor `private val` properties. Java roadmap services use final fields with `@RequiredArgsConstructor` or an explicit constructor. Avoid field-injected `@Autowired` and `@Value`.
- All Spring modules follow the [JVM naming rule](.claude/rules/jvm-conventions.md) for injected dependencies, for example `s3Client` for `S3Client` in both Kotlin and Java.
- Prefer `val` for references that are not reassigned. JPA entities may use `var` for mutable persisted state.
- Use nullable types for valid absence. For a missing required resource, throw the appropriate business exception; avoid `Optional.get()` and `!!`. Use `requireNotNull` only for internal invariants, such as persisted audit timestamps.
- Declare public API return types, infer local variable types, and omit `Unit` return types.
- Import types instead of writing fully qualified names inline.

## Formatting

[.editorconfig](.editorconfig) defines editor settings: four spaces by default, two spaces for Scala, sbt, and HOCON files in `cowork-applet`, tabs for XO-linted TypeScript/JavaScript in `cowork-chat` and `cowork-github`, and Kotlin's 120-character limit with `intellij_idea` KtLint style. Follow its import layout without arbitrary blank groups. Wildcard-import and property-naming checks are disabled.

Run these commands from the repository root:

| Scope | Check | Format |
|-------|-------|--------|
| Gradle Kotlin (`gateway`, `channel`, `team`; replace `team`) | `(cd cowork-team && ./gradlew ktlintCheck)` | `(cd cowork-team && ./gradlew ktlintFormat)` |
| Maven Kotlin project | `(cd cowork-project && ./mvnw ktlint:check)` | `(cd cowork-project && ./mvnw ktlint:format)` |
| Kotlin Toolchain preference | `(cd cowork-preference && ./kotlin check ktlint)` | `(cd cowork-preference && ./kotlin do ktlintFormat)` |
| Bun chat | `(cd cowork-chat && bun run lint --max-warnings=0)` | `(cd cowork-chat && bun run lint:fix)` |
| Bun github | `(cd cowork-github && bun run lint --max-warnings=0)` | `(cd cowork-github && bun run lint:fix)` |
| C# user | `(cd cowork-user && dotnet format whitespace cowork-user.slnx --verify-no-changes)` | `(cd cowork-user && dotnet format whitespace cowork-user.slnx)` |
| Java roadmap | `(cd cowork-roadmap && ./gradlew spotlessCheck)` | `(cd cowork-roadmap && ./gradlew spotlessApply)` |
| Go (`authorization`, `notification`, `voice`; replace `voice`) | `(cd cowork-voice && golangci-lint run --config .golangci.yml ./...)` | `(cd cowork-voice && golangci-lint fmt --config .golangci.yml)` |

`cowork-chat` and `cowork-github` use XO's default rules and file discovery. Fix diagnostics in code; do not add inline `eslint-disable` comments or rule overrides. Chat and GitHub use `xo.config.mjs` only to give `import-x/extensions` leading dots, which `eslint-config-xo` omits; without them, `import-x/no-cycle` checks nothing. Each module's ESLint adapter passes XO configuration to editors. Review fixes and run the module build; CI rejects warnings and errors.

Roadmap uses `cowork-roadmap/config/eclipse-java-formatter.xml` and its configured import order. `check` and `build` run `spotlessCheck`; compilation does not format files. Run `spotlessApply` explicitly.

Maven-based `cowork-project` uses `ktlint-maven-plugin` with the same ktlint release as the Gradle Kotlin modules and the root `.editorconfig`. Its `validate` phase checks formatting, so local `test` and `package` commands reject violations. The Dockerfile skips this check in `builder` with `-Dktlint.skip=true`; `verify` runs it through the normal test command and rejects violations in CI. Run `ktlint:format` explicitly to format files.

`cowork-preference` registers a local Kotlin Toolchain plugin in `build-plugins/ktlint`, using the same ktlint release as the other Kotlin modules. `check ktlint` checks application sources, tests, and plugin sources; `do ktlintFormat` formats them. Both read the root `.editorconfig`. Its Dockerfile `verify` stage rejects violations. Regular builds do not format sources. There is no repository-wide formatter.

Go modules enable `gofmt` and `goimports` in `.golangci.yml`, with the `go.mod` module path as the local import prefix. Their Dockerfile `verify` stage runs `golangci-lint run`, which rejects unformatted files. The `cowork-user` verify stage checks C# whitespace with the same formatter as the edit hooks.

Hooks run the owning module's formatter when available. File suffix triggers do not expand formatter targets. Hooks report failures and skip modules without a formatter; they do not replace explicit checks.

## Errors and logging

Spring SDK business failures use `ExpectedException` directly, without subclasses or wrappers. Messages use Korean 합쇼체, end with a period, and contain no dynamic IDs or names. Preserve infrastructure exception types such as `IOException` and timeouts; do not turn programming or storage failures into business rejections. Non-Spring services use their own error handling.

Follow each service's handler and response contract: team uses `AdditionalExceptionHandler`; channel, project, and roadmap have their own `GlobalExceptionHandler`. Downstream HTTP responses can differ from Gateway-wrapped public responses.

JVM code uses SLF4J with Logback in Spring modules and Log4j2 in Preference. Do not use `println()`. In Kotlin modules, call `logger()` at the call site, for example `logger().info(...)`. Do not declare a logger property in a class. Spring modules (channel, gateway, team) import the-sdk `team.themoment.sdk.logging.logger.logger`. Preference imports `com.cowork.preference.global.logging.logger`, because the-sdk brings Spring dependencies and Kotlin Toolchain cannot exclude transitive dependencies. `logger()` names the logger after the current receiver. Inside a lambda with a receiver (`apply`, `run`, `with`, `launch`) or an `object :` expression, write `this@EnclosingClass.logger()`. In Preference, the compiler rejects `logger()` on a `CoroutineScope` receiver. Top-level functions and companion objects keep a named logger property, as in `CoworkPreferenceMain.kt`. Java modules use Lombok `@Slf4j`. Messages use English, start with a verb, and use SLF4J `{}` placeholders instead of interpolation. Include useful context without secrets. See [logging rules](.claude/rules/logging.md).

| Level | Use |
|-------|-----|
| `ERROR` | Unrecoverable errors |
| `WARN` | Recoverable errors or unexpected states |
| `INFO` | Important business events |
| `DEBUG` | Detailed diagnostics |
| `TRACE` | Very detailed diagnostics |

## Testing and build tools

Write and run unit tests for core business logic, including business authorization and access rules. Avoid regression and integration tests; when one is necessary during development, write and run it, then delete it before committing so that it is not part of the final deliverable. Outside that exception, do not add or run tests for controllers, framework wiring, configuration shape, migrations, repositories, or transport mechanics. Kafka serialization, idempotency, ordering, checkpoints, snapshot markers, retries, quarantine, and recovery are not exceptions.

This scope does not restrict CI test discovery. Keep each module's normal test command; do not add test allowlists.

Use the module's configured runner and dependencies:

| Modules | Frameworks |
|---------|------------|
| Kotlin Spring | Kotest and MockK |
| Roadmap | JUnit 5, Mockito, and AssertJ |
| Preference | JUnit 5/Vert.x test support and MockK |
| Applet | MUnit |
| Other runtimes | Their configured native tools |

- Use Describe-Context-It with Given-When-Then inside each scenario. Test one behavior per test; related assertions and interaction checks may share it.
- Kotlin Spring uses `DescribeSpec` for multiple scenarios. Name Kotest tests in Korean, identifying the class and method: nested `describe("ClassName 클래스의")` / `describe("methodName 메서드는")`, or combined `describe("ClassName 클래스의 methodName 메서드는")`, followed by `context("상황 설명")` and `it("기대 동작")`.
- A focused JUnit class may use `{method}_{context}_{expectation}` names; use `@Nested` for multiple contexts of one method. Jest uses `describe` / `it`, ExUnit uses `describe` / `test`, and Go uses behavior-named `Test...` functions with `t.Run` for related contexts.
- Mock external dependencies with MockK in Kotlin or the module's equivalent. Use `beforeEach` for shared setup and `afterEach` for cleanup when needed.

Run the owning module's tests from the repository root:

| Scope | Command |
|-------|---------|
| Gradle Kotlin | `(cd cowork-team && ./gradlew test)` (replace `team` with `gateway` or `channel`) |
| Java roadmap | `(cd cowork-roadmap && ./gradlew test)` |
| Maven project | `(cd cowork-project && ./mvnw test)` |
| Kotlin Toolchain preference | `(cd cowork-preference && ./kotlin test)` |
| sbt applet | `(cd cowork-applet && ./sbtw test)` |

Each Gradle module owns its Wrapper, settings, version catalog, and build configuration; versions may differ by module. Run the module's Wrapper from its directory. There is no root Gradle build. Use the checked-in Maven wrapper for Project and native commands for other runtimes.

Preference uses `cowork-preference/kotlin` or `kotlin.bat` for local builds, Docker, and CI. The wrapper provisions the pinned toolchain and JDK without a global CLI. Update both wrappers together with `./kotlin update --target-version=<version>` from the module directory. Preference stays on Java 26 because Kotlin Toolchain 0.13.0 rejects JDK 27; move it to Java 27 when a toolchain release accepts JDK 27.

Applet uses Scala 3 and Play on Java 25, the newest Java that Play 3.0 supports. `cowork-applet/sbtw` downloads the pinned sbt launcher for local builds, Docker, and CI. Its SurrealDB definitions live in `conf/surreal/schema.surql`, use `IF NOT EXISTS`, and run at application start; there is no migration history, so backfill existing records separately when a stored shape changes.

## Security

- Inject secrets through environment variables, Vault, or configured secret providers. Follow the [configuration rules](.claude/rules/config.md); non-Spring runtimes do not all resolve `${VAR}` placeholders. Never commit credentials to work around unresolved placeholders.
- Gateway validates access JWTs for HTTP requests and Chat WebSocket handshakes. Services identify the requester by `X-User-Id`. Roadmap and Chat evaluate synchronized Preference policies on each protected request. See the [security rules](.claude/rules/security.md).
- Before the platform-role cutover, verify that operators have explicit Preference account-role assignments. Update policy consumers before publishing the new keys.
- To preserve pending Chat messages, pause sends and let the current Chat version drain `chat.message.v2` and finish required quarantine retries before applying the new Kafka policy. Resume sends when the `chat.message.event.v3` consumer is ready.
- Use derived repository queries or bound parameters in JPA, JDBC, and Vert.x SQL. Never interpolate request values into SQL/JPQL.
- Run `bun audit` in both `cowork-chat` and `cowork-github`; use `bun audit --production` to check only runtime dependencies.
