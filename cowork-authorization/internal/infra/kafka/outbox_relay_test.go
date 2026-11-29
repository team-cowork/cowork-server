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

// Connector를 쓰면 전역 sql.Register 없이 DB를 열 수 있어 -count=N 반복 실행에서도 panic이 나지 않는다.
func (d *releaseFailDriver) Connect(context.Context) (driver.Conn, error) { return d.conn, nil }
func (d *releaseFailDriver) Driver() driver.Driver                        { return d }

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
	db := sql.OpenDB(&releaseFailDriver{conn: fake})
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
