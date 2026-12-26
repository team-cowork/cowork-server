package liveroom

import (
	"context"
	"errors"
	"slices"
	"testing"
	"time"

	"github.com/livekit/protocol/livekit"

	kafkadomain "github.com/cowork/cowork-voice/internal/infra/kafka"
)

var recoveryNow = time.Unix(1700000000, 0).UTC()

func creatingSession(id string, age time.Duration) *Session {
	return &Session{
		SessionID: id,
		ChannelID: 123,
		RoomName:  "live-123-" + id,
		Status:    StatusActive,
		StartedAt: recoveryNow.Add(-age),
	}
}

func startedSession(id string, age time.Duration) *Session {
	session := creatingSession(id, age)
	session.TeamID = 456
	session.HostUserID = 42
	session.StartedEventSentAt = &session.StartedAt
	return session
}

func newTestStartRecovery(repo *fakeStartRecoveryRepo, rooms *fakeRoomLister) *StartRecovery {
	r := NewStartRecovery(repo, rooms)
	r.now = func() time.Time { return recoveryNow }
	return r
}

func TestStartRecovery(t *testing.T) {
	t.Run("유예 전 생성 중 세션은 방이 없어도 종료하지 않는다", func(t *testing.T) {
		t.Parallel()

		session := creatingSession("s1", startRecoveryGrace-time.Second)
		repo := &fakeStartRecoveryRepo{sessions: []*Session{session}}
		rooms := &fakeRoomLister{}

		ended, err := newTestStartRecovery(repo, rooms).Recover(context.Background())
		if err != nil {
			t.Fatalf("Recover() error = %v", err)
		}
		if ended != 0 || session.Status != StatusActive {
			t.Fatalf("ended = %d, status = %q, want 0 and active", ended, session.Status)
		}
		if rooms.calls != 0 {
			t.Fatalf("ListRooms() calls = %d, want 0", rooms.calls)
		}
	})

	t.Run("유예가 지났고 방이 없으면 종료한다", func(t *testing.T) {
		t.Parallel()

		session := creatingSession("s1", startRecoveryGrace+time.Second)
		repo := &fakeStartRecoveryRepo{sessions: []*Session{session}}
		rooms := &fakeRoomLister{}

		ended, err := newTestStartRecovery(repo, rooms).Recover(context.Background())
		if err != nil {
			t.Fatalf("Recover() error = %v", err)
		}
		if ended != 1 || session.Status != StatusEnded {
			t.Fatalf("ended = %d, status = %q, want 1 and ended", ended, session.Status)
		}
		if !slices.Equal(rooms.names, []string{"live-123-s1"}) {
			t.Fatalf("ListRooms() names = %v, want [live-123-s1]", rooms.names)
		}
	})

	t.Run("방이 있으면 종료하지 않는다", func(t *testing.T) {
		t.Parallel()

		present := creatingSession("s1", startRecoveryGrace+time.Second)
		absent := creatingSession("s2", startRecoveryGrace+time.Second)
		repo := &fakeStartRecoveryRepo{sessions: []*Session{present, absent}}
		rooms := &fakeRoomLister{present: []string{"live-123-s1"}}

		ended, err := newTestStartRecovery(repo, rooms).Recover(context.Background())
		if err != nil {
			t.Fatalf("Recover() error = %v", err)
		}
		if ended != 1 || present.Status != StatusActive || absent.Status != StatusEnded {
			t.Fatalf("ended = %d, present = %q, absent = %q", ended, present.Status, absent.Status)
		}
	})

	t.Run("방 조회가 실패하면 부재로 보지 않고 회차를 건너뛴다", func(t *testing.T) {
		t.Parallel()

		session := creatingSession("s1", startRecoveryGrace+time.Second)
		repo := &fakeStartRecoveryRepo{sessions: []*Session{session}}
		rooms := &fakeRoomLister{err: errors.New("livekit unavailable")}

		ended, err := newTestStartRecovery(repo, rooms).Recover(context.Background())
		if err == nil {
			t.Fatal("Recover() error = nil, want list error")
		}
		if ended != 0 || session.Status != StatusActive || repo.endCalls != 0 {
			t.Fatalf("ended = %d, status = %q, end calls = %d", ended, session.Status, repo.endCalls)
		}
	})

	t.Run("그사이 호스트가 입장했으면 조건부 종료가 no-op이다", func(t *testing.T) {
		t.Parallel()

		session := creatingSession("s1", startRecoveryGrace+time.Second)
		repo := &fakeStartRecoveryRepo{sessions: []*Session{session}}
		rooms := &fakeRoomLister{onList: func() {
			joinedAt := recoveryNow
			session.StartedEventSentAt = &joinedAt
		}}

		ended, err := newTestStartRecovery(repo, rooms).Recover(context.Background())
		if err != nil {
			t.Fatalf("Recover() error = %v", err)
		}
		if ended != 0 || session.Status != StatusActive || repo.endCalls != 1 {
			t.Fatalf("ended = %d, status = %q, end calls = %d", ended, session.Status, repo.endCalls)
		}
	})

	t.Run("반복·동시 복구는 한 번만 종료한다", func(t *testing.T) {
		t.Parallel()

		session := creatingSession("s1", startRecoveryGrace+time.Second)
		repo := &fakeStartRecoveryRepo{sessions: []*Session{session}}
		// 두 레플리카가 같은 후보를 읽은 뒤 각자 종료를 시도하는 경우.
		repo.staleFind = true
		replicaA := newTestStartRecovery(repo, &fakeRoomLister{})
		replicaB := newTestStartRecovery(repo, &fakeRoomLister{})

		total := 0
		for _, r := range []*StartRecovery{replicaA, replicaB, replicaA} {
			ended, err := r.Recover(context.Background())
			if err != nil {
				t.Fatalf("Recover() error = %v", err)
			}
			total += ended
		}
		if total != 1 || session.Status != StatusEnded {
			t.Fatalf("total ended = %d, status = %q, want 1 and ended", total, session.Status)
		}
	})

	t.Run("시작된 방송은 방이 두 번 연속 없으면 종료하고 LIVE_ENDED를 한 번 발행한다", func(t *testing.T) {
		t.Parallel()

		session := startedSession("s1", 10*time.Minute)
		repo := &fakeStartRecoveryRepo{sessions: []*Session{session}}
		recovery := newTestStartRecovery(repo, &fakeRoomLister{})

		for round, want := range []struct {
			ended  int
			status string
		}{{0, StatusActive}, {1, StatusEnded}, {0, StatusEnded}} {
			ended, err := recovery.Recover(context.Background())
			if err != nil {
				t.Fatalf("round %d: Recover() error = %v", round, err)
			}
			if ended != want.ended || session.Status != want.status {
				t.Fatalf("round %d: ended = %d, status = %q, want %d and %q", round, ended, session.Status, want.ended, want.status)
			}
		}

		if len(repo.events) != 1 {
			t.Fatalf("enqueued events = %d, want 1", len(repo.events))
		}
		event, ok := repo.events[0].(*kafkadomain.LiveEndedEvent)
		if !ok {
			t.Fatalf("event type = %T, want *LiveEndedEvent", repo.events[0])
		}
		want := kafkadomain.LiveEndedEvent{
			EventType:       kafkadomain.EventLiveEnded,
			SessionID:       "s1",
			ChannelID:       123,
			TeamID:          456,
			HostUserID:      42,
			DurationSeconds: 600,
			Timestamp:       recoveryNow.Format(time.RFC3339),
		}
		if *event != want {
			t.Fatalf("event = %+v, want %+v", *event, want)
		}
		if !slices.Equal(repo.cleaned, []string{"s1"}) {
			t.Fatalf("cleaned sessions = %v, want [s1]", repo.cleaned)
		}
	})

	t.Run("시작된 방송은 방 부재가 이어지지 않으면 종료하지 않는다", func(t *testing.T) {
		t.Parallel()

		for name, between := range map[string]fakeRoomLister{
			"방이 다시 생김": {present: []string{"live-123-s1"}},
			"방 조회 실패":  {err: errors.New("livekit unavailable")},
		} {
			t.Run(name, func(t *testing.T) {
				t.Parallel()

				session := startedSession("s1", 10*time.Minute)
				rooms := &fakeRoomLister{}
				recovery := newTestStartRecovery(&fakeStartRecoveryRepo{sessions: []*Session{session}}, rooms)

				for _, round := range []fakeRoomLister{{}, between, {}} {
					*rooms = round
					if _, err := recovery.Recover(context.Background()); !errors.Is(err, round.err) {
						t.Fatalf("Recover() error = %v, want %v", err, round.err)
					}
				}
				if session.Status != StatusActive {
					t.Fatalf("status = %q, want active", session.Status)
				}
			})
		}
	})
}

type fakeStartRecoveryRepo struct {
	sessions []*Session
	// staleFind=true이면 이미 종료된 세션도 반환해, 다른 레플리카가 먼저 종료한 경쟁을 흉내 낸다.
	staleFind bool
	endCalls  int
	events    []any
	cleaned   []string
}

func (f *fakeStartRecoveryRepo) FindActiveSessionsBefore(_ context.Context, before time.Time) ([]Session, error) {
	var result []Session
	for _, s := range f.sessions {
		if (f.staleFind || s.Status == StatusActive) && s.StartedAt.Before(before) {
			result = append(result, *s)
		}
	}
	return result, nil
}

func (f *fakeStartRecoveryRepo) EndCreatingSession(_ context.Context, sessionID string, endedAt time.Time) (bool, error) {
	f.endCalls++
	for _, s := range f.sessions {
		if s.SessionID == sessionID && creating(s) {
			s.Status = StatusEnded
			s.EndedAt = &endedAt
			return true, nil
		}
	}
	return false, nil
}

func (f *fakeStartRecoveryRepo) EndSessionAndEnqueue(_ context.Context, sessionID string, endedAt time.Time, event any, _ bool) (bool, error) {
	for _, s := range f.sessions {
		if s.SessionID == sessionID && s.Status == StatusActive {
			s.Status = StatusEnded
			s.EndedAt = &endedAt
			f.events = append(f.events, event)
			return true, nil
		}
	}
	return false, nil
}

func (f *fakeStartRecoveryRepo) CleanupOrphanViewers(_ context.Context, sessionID string, _ time.Time) (int64, error) {
	f.cleaned = append(f.cleaned, sessionID)
	return 0, nil
}

func creating(s *Session) bool {
	return s.Status == StatusActive && s.StartedEventSentAt == nil
}

type fakeRoomLister struct {
	present []string
	err     error
	onList  func()
	calls   int
	names   []string
}

func (f *fakeRoomLister) ListRooms(_ context.Context, req *livekit.ListRoomsRequest) (*livekit.ListRoomsResponse, error) {
	f.calls++
	f.names = req.GetNames()
	if f.onList != nil {
		f.onList()
	}
	if f.err != nil {
		return nil, f.err
	}
	res := &livekit.ListRoomsResponse{}
	for _, name := range f.present {
		res.Rooms = append(res.Rooms, &livekit.Room{Name: name})
	}
	return res, nil
}
