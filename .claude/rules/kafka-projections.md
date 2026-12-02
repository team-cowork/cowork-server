---
paths:
  - "cowork-applet/app/**/{kafka,projection}/**"
  - "cowork-applet/app/**/*Projection*.scala"
  - "cowork-*/src/**/{kafka,messaging,projection,consumer,producer,event,outbox,client}/**"
  - "cowork-*/src/**/*{Projection,projection,Outbox,outbox,EventState,Tombstone,tombstone,AccessGuard}*.*"
  - "cowork-*/src/**/config/*Kafka*.*"
  - "cowork-*/src/**/*.client.ts"
  - "cowork-applet/conf/{application.conf,surreal/schema.surql}"
  - "cowork-*/internal/**/{kafka,projection,relay,client}/**"
  - "cowork-*/internal/**/*{projection,outbox}*.go"
  - "cowork-*/internal/health/readiness.go"
  - "cowork-voice/internal/{config,infra/channel}/**"
  - "cowork-authorization/internal/{repository/refresh_token_repository.go,service/auth_service.go,service/event_service.go}"
  - "cowork-user/src/{Kafka/**,Users/Accounts.cs}"
  - "**/db/migration/**/*{kafka,projection,outbox,checkpoint,quarantine,event_state,tombstone}*.sql"
  - "cowork-*/src/main/resources/application*.yml"
  - "deploy/{production/**,nomad/**,runtime/**}"
---

# Kafka Projections

## Contracts

- Name new topics `<domain>[.<resource>...].<state|command|result|event>.v<major>`, with lowercase kebab-case segments. Keep environment and consumer names out of topics. Preserve deployed names unless the wire contract changes.
- Version the topic when changing serialized keys, identity, partition routing, or the payload in an incompatible way. Keep partition count stable within a compacted state version. A consumer fallback cannot migrate retained keys.
- Provision snapshot-backed state topics with compact retention before producers start. Provision a `-dlt` only when a consumer uses one; state projections quarantine in their own store.
- Keep producer, consumer, snapshot marker, application configuration, and provisioning references consistent. Consumer group changes alone do not rebuild projection data.

## Publication

- Commit owner mutations and their records in one transactional outbox. Prevent completion markers from overtaking uncommitted lower outbox sequences.
- State records carry stable entity keys and source mutation versions. Snapshots retain those versions and deletion history; do not replace durable deletion events with Kafka null tombstones. Define equal-version handling.
- For snapshot-backed state topics, publish full snapshots at startup and periodically. Hold an ownership-safe lock for each aggregate's entire snapshot run across replicas and use a unique `snapshotId`.
- Emit a completion marker for every partition through the ordered outbox. Derived snapshots must wait for the upstream projections that affect that aggregate. Keep these dependencies acyclic; exclude action-only streams from snapshot readiness.

## Recovery and Readiness

- Action consumers resume from their Kafka group offset. Make their effects safe to repeat if the process stops after a write succeeds but before the offset is committed.
- Store each projection's `(group, topic, partition, next_offset)` with its applied data, in one transaction where supported. Before resuming from a checkpoint, verify the topic identity (broker UUID where available), retained offset range, and dataset identity. `cowork-user` starts each assignment at the earliest retained offset and replays under a new lease.
- Commit the next offset after the required processing succeeds. Commits may be batched per partition up to the first unfinished record. Keep pending commits and retries scoped to the assignment that produced them and discard them on ownership loss.
- On assignment, publish each projection partition's validated starting offset to Kafka even if it is idle. cowork's lag alerts read the broker's group offset, which can still reflect an earlier run until this position is published. Use the projection's own recovery policy to choose that starting offset.
- Chat compares each active dataset's document count against its last observed count at startup and periodically, and treats a suspicious drop the same as a cleared collection.
- Hold readiness and Consul service health until checkpoints reach startup high-watermarks and valid snapshot markers. Continue checking current high-watermarks. Chat keeps an already-ready stream ready until it fails to reach, within 30 s, the high-watermark seen when the lag began. Consumers keep running per-record socket side effects during that grace, so skip them for snapshot records that change nothing. Projection-dependent APIs return `503` while catch-up or continuity checks fail.
- Malformed state records latch the projection unready until explicit repair/rebuild or a distinct full-snapshot recovery restores the gap. A single completion marker cannot clear the latch. Action-only poison records may advance after successful quarantine; transient storage failures must not advance offsets.
- If continuity cannot be proved, fence old workers and rebuild affected projections and checkpoints. Replacing owner data or Kafka can remove deletion history; rebuild dependent stores together and preserve consumer-owned fields.
- Data preservation is an operator choice. When preserving it, account for pending outbox records and retain deletion history before replacing topics. Retire old topics only after their producers stop and replacement consumers are ready.
