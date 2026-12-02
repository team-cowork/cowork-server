---
paths:
  - "cowork-applet/app/**/{kafka,projection}/**"
  - "cowork-applet/app/**/*Projection*.scala"
  - "cowork-*/src/**/{kafka,messaging,projection,consumer,producer,event,outbox,client}/**"
  - "cowork-*/src/**/*{Projection,projection,Outbox,outbox,EventState,Tombstone,tombstone,AccessGuard}*.*"
  - "cowork-*/src/**/config/*Kafka*.*"
  - "cowork-*/src/**/*.client.ts"
  - "cowork-*/internal/**/{kafka,projection,relay,client}/**"
  - "cowork-*/internal/**/*{projection,outbox}*.go"
  - "cowork-*/internal/health/readiness.go"
  - "cowork-voice/internal/{config,infra/channel}/**"
  - "cowork-authorization/internal/{repository/refresh_token_repository.go,service/auth_service.go,service/event_service.go}"
  - "cowork-user/src/{Kafka/**,Users/Accounts.cs}"
  - "**/db/migration/**/*{kafka,projection,outbox,checkpoint,quarantine,event_state,tombstone}*.sql"
  - "cowork-*/src/main/resources/application*.yml"
  - "deploy/{production/**,nomad/**,runtime/**}"
  - "deploy/**/*.sh"
---

# Kafka Projections

## Contracts

- Name new topics `<domain>[.<resource>...].<state|command|result|event>.v<major>`, with lowercase kebab-case segments. Keep environment and consumer names out of topics. Preserve deployed names unless the wire contract changes.
- Serialized keys, identity, partition routing, and incompatible payload changes require a new topic version. Keep partition count stable within a compacted state version. A consumer fallback cannot migrate retained keys.
- Provision snapshot-backed state topics with compact retention before producers start. Provision a `-dlt` only when a consumer uses one; state projections quarantine in their own store.
- Keep producer, consumer, snapshot marker, application configuration, and provisioning references consistent. Consumer group changes alone do not rebuild projection data.

## Publication

- Commit owner mutations and their records in one transactional outbox. Prevent completion markers from overtaking uncommitted lower outbox sequences.
- State records carry stable entity keys and source mutation versions. Snapshots retain those versions and deletion history; do not replace durable deletion events with Kafka null tombstones. Define equal-version handling.
- Publish full snapshots at startup and periodically. Serialize each aggregate's entire snapshot run across replicas with an ownership-safe lock; use a unique `snapshotId`.
- Emit a completion marker for every partition through the ordered outbox. Derived snapshots must wait for the upstream projections that affect that aggregate. Keep these dependencies acyclic; exclude action-only streams from snapshot readiness.

## Recovery and Readiness

- Action consumers resume from Kafka group offsets. Projections persist `(group, topic, partition, next_offset)` with the applied data, in one transaction where supported. Verify the topic UUID, retained offset range, and dataset identity before restoring a projection checkpoint.
- Publish the next offset after the required writes succeed. Clients may batch the processed prefix per partition or periodically commit explicitly stored offsets. Never publish an offset solely because the client fetched a record.
- On assignment, publish the validated starting position of each assigned projection partition even when idle. Bind pending commits and retries to the assignment that produced them. On reassignment, restore the new owner's position from its recovery store.
- Use broker topic UUIDs where available. Chat also compares each active dataset's document count against its last observed count, both at startup and periodically, and treats a suspicious drop the same as a cleared collection.
- Hold readiness and Consul service health until checkpoints reach startup high-watermarks and valid snapshot markers. Continue checking current high-watermarks. Chat keeps an already-ready stream ready until it fails to reach, within 30 s, the high-watermark seen when the lag began. Consumers keep running per-record socket side effects during that grace, so skip them for snapshot records that change nothing. Projection-dependent APIs return `503` while catch-up or continuity checks fail.
- Malformed state records latch the projection unready until explicit repair/rebuild or a distinct full-snapshot recovery restores the gap. A single completion marker cannot clear the latch. Action-only poison records may advance after successful quarantine; transient storage failures must not advance offsets.
- If continuity cannot be proved, fence old workers and rebuild affected projections and checkpoints. Replacing owner data or Kafka can remove deletion history; rebuild dependent stores together and preserve consumer-owned fields.
- Data preservation is an operator choice. When preserving it, account for pending outbox records and retain deletion history before replacing topics. Retire old topics only after their producers stop and replacement consumers are ready.
