package liveroom

import (
	"context"
	"log/slog"
	"time"

	kafkadomain "github.com/cowork/cowork-voice/internal/infra/kafka"
)

type SessionFinisher interface {
	EndSessionAndEnqueue(ctx context.Context, sessionID string, endedAt time.Time, event any, enqueueOnlyIfStarted bool) (bool, error)
	CleanupOrphanViewers(ctx context.Context, sessionID string, now time.Time) (int64, error)
}

func FinishSession(ctx context.Context, repo SessionFinisher, session *Session, now time.Time) (bool, error) {
	ended, err := repo.EndSessionAndEnqueue(ctx, session.SessionID, now, &kafkadomain.LiveEndedEvent{
		EventType:       kafkadomain.EventLiveEnded,
		SessionID:       session.SessionID,
		ChannelID:       session.ChannelID,
		TeamID:          session.TeamID,
		HostUserID:      session.HostUserID,
		DurationSeconds: DurationSecondsSince(now, session.StartedAt),
		Timestamp:       now.Format(time.RFC3339),
	}, true)
	if err != nil || !ended {
		return false, err
	}

	count, err := repo.CleanupOrphanViewers(ctx, session.SessionID, now)
	if err != nil {
		slog.Error("failed to cleanup orphan viewers", "err", err)
	} else if count > 0 {
		slog.Info("orphan viewers cleaned up", "session_id", session.SessionID, "count", count)
	}
	return true, nil
}
