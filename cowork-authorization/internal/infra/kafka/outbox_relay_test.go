package kafka

import (
	"context"
	"database/sql"
	"database/sql/driver"
	"errors"
	"testing"
)

type releaseFailDriver struct{ conn *releaseFailConn }

func (d *releaseFailDriver) Open(string) (driver.Conn, error) { return d.conn, nil }

type releaseFailConn struct{ closed bool }

func (c *releaseFailConn) Prepare(string) (driver.Stmt, error) {
	return nil, errors.New("not supported")
}
func (c *releaseFailConn) Close() error              { c.closed = true; return nil }
func (c *releaseFailConn) Begin() (driver.Tx, error) { return nil, errors.New("not supported") }
func (c *releaseFailConn) QueryContext(context.Context, string, []driver.NamedValue) (driver.Rows, error) {
	return nil, errors.New("connection lost")
}

func TestReleaseOutboxLockDiscardsConnectionWhenReleaseFails(t *testing.T) {
	fake := &releaseFailConn{}
	sql.Register("release-fail", &releaseFailDriver{conn: fake})
	db, err := sql.Open("release-fail", "")
	if err != nil {
		t.Fatalf("sql.Open() error = %v", err)
	}
	defer func() { _ = db.Close() }()
	conn, err := db.Conn(context.Background())
	if err != nil {
		t.Fatalf("db.Conn() error = %v", err)
	}

	releaseOutboxLock(conn)
	_ = conn.Close()

	if !fake.closed {
		t.Fatal("connection returned to pool after RELEASE_LOCK failure, want discarded")
	}
}
