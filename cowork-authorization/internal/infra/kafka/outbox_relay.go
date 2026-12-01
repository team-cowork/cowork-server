package kafka

import (
	"context"
	"database/sql"
	"database/sql/driver"
	"errors"
	"log/slog"
	"time"

	"github.com/cowork/authorization/internal/monitoring"
)

const (
	outboxLockName       = "cowork-authorization:kafka-outbox"
	outboxBatchSize      = 100
	outboxRelayInterval  = time.Second
	outboxPublishTimeout = 10 * time.Second
	outboxErrorMaxRunes  = 8000
)

type outboxPublisher interface {
	PublishTo(ctx context.Context, topic string, key string, value []byte) error
	PublishToPartition(ctx context.Context, topic string, partition int, key string, value []byte) error
}

type outboxRecord struct {
	id        int64
	topic     string
	key       string
	payload   []byte
	partition *int
	webhook   bool
}

// OutboxRelay publishes committed rows in id order. A crash after Kafka accepts a
// message but before the row is deleted can redeliver it, so delivery is explicitly
// at-least-once and consumers must remain idempotent.
type OutboxRelay struct {
	db        *sql.DB
	publisher outboxPublisher
}

func NewOutboxRelay(db *sql.DB, publisher outboxPublisher) *OutboxRelay {
	return &OutboxRelay{db: db, publisher: publisher}
}

func (r *OutboxRelay) Run(ctx context.Context) {
	r.relayOnce(ctx)

	ticker := time.NewTicker(outboxRelayInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			r.relayOnce(ctx)
		}
	}
}

func (r *OutboxRelay) relayOnce(ctx context.Context) {
	conn, err := r.db.Conn(ctx)
	if err != nil {
		if ctx.Err() == nil {
			slog.Error("failed to acquire authorization outbox connection", "err", err)
		}
		return
	}
	defer func() { _ = conn.Close() }()

	locked, err := acquireOutboxLock(ctx, conn)
	if err != nil {
		if ctx.Err() == nil {
			slog.Error("failed to acquire authorization outbox lock", "err", err)
		}
		return
	}
	if !locked {
		return
	}
	defer releaseOutboxLock(conn)

	// Locking read is intentional: an ordinary consistent read can skip an
	// uncommitted lower auto-increment id and publish a later snapshot marker
	// first. The next-key lock makes the marker wait for the older producer tx.
	tx, err := conn.BeginTx(ctx, nil)
	if err != nil {
		if ctx.Err() == nil {
			slog.Error("failed to begin authorization outbox relay transaction", "err", err)
		}
		return
	}
	defer func() { _ = tx.Rollback() }()

	records, err := loadOutboxBatch(ctx, tx)
	if err != nil {
		if ctx.Err() == nil {
			slog.Error("failed to load authorization outbox", "err", err)
		}
		return
	}

	completedWebhooks := 0
	for _, record := range records {
		publishCtx, cancel := context.WithTimeout(ctx, outboxPublishTimeout)
		var err error
		if record.partition == nil {
			err = r.publisher.PublishTo(publishCtx, record.topic, record.key, record.payload)
		} else {
			err = r.publisher.PublishToPartition(
				publishCtx,
				record.topic,
				*record.partition,
				record.key,
				record.payload,
			)
		}
		cancel()
		if err != nil {
			if record.webhook {
				monitoring.RecordWebhookPublishFailure()
			}
			if ctx.Err() == nil {
				failure := err
				if record.webhook {
					failure = errors.New("webhook_publish_failed")
				}
				markOutboxFailure(ctx, tx, record.id, failure)
				if record.webhook {
					slog.Error("Failed to publish webhook outbox row")
				} else {
					slog.Error("failed to publish authorization outbox row", "id", record.id, "topic", record.topic, "err", err)
				}
			}
			if commitErr := tx.Commit(); commitErr != nil {
				if ctx.Err() == nil {
					slog.Error("Failed to commit authorization outbox failure state")
				}
			} else {
				monitoring.RecordWebhookPublished(completedWebhooks)
			}
			return
		}

		if _, err := tx.ExecContext(ctx, "DELETE FROM tb_kafka_outbox WHERE id = ?", record.id); err != nil {
			if ctx.Err() == nil {
				slog.Error("failed to delete published authorization outbox row", "id", record.id, "err", err)
			}
			return
		}
		if record.webhook {
			completedWebhooks++
		}
	}
	if err := tx.Commit(); err != nil {
		if ctx.Err() == nil {
			slog.Error("Failed to commit authorization outbox relay transaction")
		}
	} else {
		monitoring.RecordWebhookPublished(completedWebhooks)
	}
}

func acquireOutboxLock(ctx context.Context, conn *sql.Conn) (bool, error) {
	var acquired sql.NullInt64
	if err := conn.QueryRowContext(ctx, "SELECT GET_LOCK(?, 0)", outboxLockName).Scan(&acquired); err != nil {
		return false, err
	}
	return acquired.Valid && acquired.Int64 == 1, nil
}

func releaseOutboxLock(conn *sql.Conn) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()

	var released sql.NullInt64
	if err := conn.QueryRowContext(ctx, "SELECT RELEASE_LOCK(?)", outboxLockName).Scan(&released); err != nil {
		slog.Error("failed to release authorization outbox lock", "err", err)
		// 해제에 실패한 세션이 잠금을 쥔 채 풀로 돌아가지 않도록 물리 연결을 버린다.
		_ = conn.Raw(func(_ any) error { return driver.ErrBadConn })
		return
	}
	if !released.Valid || released.Int64 != 1 {
		slog.Warn("authorization outbox lock was not held while releasing it")
	}
}

func loadOutboxBatch(ctx context.Context, tx *sql.Tx) ([]outboxRecord, error) {
	rows, err := tx.QueryContext(
		ctx,
		`SELECT id, topic, partition_id, event_key, payload, source_event_id IS NOT NULL
		 FROM tb_kafka_outbox
		 ORDER BY id ASC
		 LIMIT ?
		 FOR UPDATE`,
		outboxBatchSize,
	)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()

	records := make([]outboxRecord, 0, outboxBatchSize)
	for rows.Next() {
		var record outboxRecord
		var partition sql.NullInt64
		if err := rows.Scan(&record.id, &record.topic, &partition, &record.key, &record.payload, &record.webhook); err != nil {
			return nil, err
		}
		if partition.Valid {
			value := int(partition.Int64)
			record.partition = &value
		}
		records = append(records, record)
	}
	return records, rows.Err()
}

func markOutboxFailure(ctx context.Context, tx *sql.Tx, id int64, publishErr error) {
	message := []rune(publishErr.Error())
	if len(message) > outboxErrorMaxRunes {
		message = message[:outboxErrorMaxRunes]
	}
	if _, err := tx.ExecContext(
		ctx,
		"UPDATE tb_kafka_outbox SET attempts = attempts + 1, last_error = ? WHERE id = ?",
		string(message),
		id,
	); err != nil {
		slog.Error("failed to record authorization outbox row failure", "id", id, "err", err)
	}
}
