---
paths:
  - "**/db/migration/**/*.sql"
  - "cowork-*/src/**/*{Entity,Repository}.{kt,java}"
  - "cowork-*/src/**/{entity,repository}/**"
  - "cowork-*/src/**/*.schema.ts"
  - "cowork-*/internal/{model,repository,infra/mysql,infra/sqlite}/**"
  - "cowork-applet/conf/surreal/schema.surql"
  - "cowork-user/src/**/*.cs"
---

# Database

- New relational tables use `tb_`; constraints use `idx_tb_{table}_{column}`, `uq_tb_{table}_{column}`, and `fk_tb_{table}_{target}`. Preserve existing unprefixed tables, including Preference and ShedLock tables.
- Cross-service references are scalar IDs without database foreign keys. Record the source service, table, and column in the column comment. For SQLite, use an inline SQL comment beside the column.
- In services with versioned SQL migrations, add `V{n}__{snake_case_description}.sql` using the next version in that service. Preserve committed migrations and make corrections in a new version.
- Applet reapplies `conf/surreal/schema.surql` at startup. Keep its SurrealDB definitions safe to run repeatedly and account for existing records when changing their shape.
- Chat responses retain MongoDB `_id`; Mongoose schemas use `versionKey: false`.
