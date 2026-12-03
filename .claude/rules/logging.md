---
paths:
  - "**/logback*.xml"
  - "cowork-*/**/ModuleNameConverter.{kt,java,scala}"
  - "cowork-preference/src/main/resources/log4j2.xml"
  - "cowork-*/pkg/logger/**"
  - "cowork-{authorization,notification,voice}/**/{main,recoverer}.go"
  - "cowork-{chat,github}/src/**/unhandled-exception.ts"
  - "cowork-chat/src/common/filter/global-exception.filter.ts"
  - "cowork-{chat,github}/src/{app.module,main}.ts"
  - "cowork-user/src/{Program,Http/Router,Platform/LineLogger}.cs"
  - "deploy/runtime/monitoring/loki/rules/fake/{application-error,log-collection}-alerts.yml"
  - "deploy/runtime/agents/**"
  - "deploy/ansible/tasks/agents/observability.yml"
---

# Logging

- Write each application log event as one line of JSON to stdout. Include `@timestamp` in RFC 3339 format, an uppercase `level` (`TRACE`, `DEBUG`, `INFO`, `WARN`, or `ERROR`), `service` (`cowork-<name>`), and `message`.
- Derive `module` from the logger or caller. Logback groups application loggers by feature, Go uses the caller's package, Nest uses its logger context, and .NET uses its logger category. Preference uses the Log4j2 ECS field `log.logger` for the logger name.
- Go, Bun, and .NET log unhandled exceptions at `ERROR`. Reserve `exception_type` (a stable type name) and `stack_trace` (when available) for these events.
- Collect each production container once through Alloy's `loki.source.docker`. Use the service label from deployment metadata and send logs to the internal Loki ingress with a per-host client certificate.
- Preserve the Loki alert contract in `deploy/runtime/agents/config.alloy`. Alloy uses `@timestamp` when parseable and marks application lines with `parse_error="true"` when the timestamp is missing or the resolved level is `UNKNOWN`. Fix malformed application output at its source.
