package app

import (
	"context"
	"database/sql"
	"errors"
	"time"
)

// every runs fn first after `after`, then every interval, until the server stops.
func (a *App) every(after, interval time.Duration, fn func(ctx context.Context)) {
	a.wg.Add(1)
	go func() {
		defer a.wg.Done()
		t := time.NewTimer(after)
		defer t.Stop()
		for {
			select {
			case <-a.ctx.Done():
				return
			case <-t.C:
			}
			fn(a.ctx)
			t.Reset(interval)
		}
	}()
}

// background runs fn once without holding up the request; Close waits for it.
func (a *App) background(fn func(ctx context.Context)) {
	a.wg.Add(1)
	go func() {
		defer a.wg.Done()
		fn(a.ctx)
	}()
}

func (a *App) metaGet(key string) string {
	var v string
	if err := a.db.QueryRow(`SELECT value FROM meta WHERE key = ?`, key).Scan(&v); err != nil && !errors.Is(err, sql.ErrNoRows) {
		a.log.Printf("setting %s: %v", key, err)
	}
	return v
}

func (a *App) metaSet(key, value string) error {
	_, err := a.db.Exec(`INSERT INTO meta(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`, key, value)
	return err
}
