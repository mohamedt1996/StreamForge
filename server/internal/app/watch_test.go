package app

import (
	"testing"
	"time"
)

func TestWatchTogether(t *testing.T) {
	e := newTestEnv(t)
	host := e.setupAdmin()
	e.createUser(host.Token, "sam", nil)
	guest := e.login("sam", "password-sam", "android")
	movie := map[string]any{"type": "movie", "title": "Big Buck Bunny", "year": 2008, "imdbId": "tt1254207"}

	var room, got watchView
	e.expect(e.do("POST", "/api/watch", host.Token, map[string]any{"item": movie, "positionMs": 60_000, "paused": false}), 201).json(t, &room)
	if len(room.Members) != 1 || !room.ByYou || room.PositionMs != 60_000 {
		t.Fatalf("created room: %+v", room)
	}

	// The guest joins a while later, typing the code loosely, and gets the position as it is now.
	e.clock.Advance(10 * time.Second)
	loose := room.Code[:3] + room.Code[4:]
	e.expect(e.do("GET", "/api/watch/"+loose, guest.Token, nil), 200).json(t, &got)
	if len(got.Members) != 2 || got.ByYou || got.StateRev != room.StateRev || got.PositionMs < 70_000 || got.PositionMs > 73_000 {
		t.Fatalf("joined room: %+v", got)
	}

	// A pause by the guest reaches the waiting host at once.
	done := make(chan watchView, 1)
	go func() {
		var v watchView
		e.do("GET", "/api/watch/"+room.Code+"?rev="+itoa(got.Rev)+"&wait=20", host.Token, nil).json(t, &v)
		done <- v
	}()
	time.Sleep(100 * time.Millisecond)
	e.expect(e.do("POST", "/api/watch/"+room.Code, guest.Token, map[string]any{"positionMs": 75_000, "paused": true}), 200)
	select {
	case v := <-done:
		if !v.Paused || v.PositionMs != 75_000 || v.By != "sam" || v.ByYou || v.StateRev != room.StateRev+1 || v.Item.ImdbID != "tt1254207" {
			t.Fatalf("host saw %+v", v)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("the long poll didn't answer")
	}
	e.clock.Advance(time.Minute)
	e.expect(e.do("GET", "/api/watch/"+room.Code, host.Token, nil), 200).json(t, &got)
	if got.PositionMs != 75_000 {
		t.Fatalf("a paused room moved to %d", got.PositionMs)
	}

	// The guest leaves; the host goes quiet and the room ends.
	e.expect(e.do("DELETE", "/api/watch/"+room.Code, guest.Token, nil), 204)
	e.expect(e.do("GET", "/api/watch/"+room.Code, host.Token, nil), 200).json(t, &got)
	if len(got.Members) != 1 {
		t.Fatalf("after leaving: %+v", got.Members)
	}
	e.clock.Advance(2 * time.Minute)
	e.app.watch.cleanup(e.app.now())
	e.clock.Advance(16 * time.Minute)
	e.app.watch.cleanup(e.app.now())
	e.expect(e.do("GET", "/api/watch/"+room.Code, host.Token, nil), 404)
}

func TestWatchTogetherRejects(t *testing.T) {
	e := newTestEnv(t)
	host := e.setupAdmin()
	post := func(body map[string]any) resp { return e.do("POST", "/api/watch", host.Token, body) }
	e.expect(e.do("POST", "/api/watch", "", map[string]any{}), 401)
	e.expect(post(map[string]any{"positionMs": 0}), 400)
	e.expect(post(map[string]any{"item": map[string]any{"type": "movie", "title": "No ids"}}), 400)
	e.expect(post(map[string]any{"item": map[string]any{"type": "movie", "title": "x", "imdbId": "tt1/../x"}}), 400)
	e.expect(post(map[string]any{"item": map[string]any{"type": "series", "title": "x", "tmdbId": 1396}}), 400)
	e.expect(post(map[string]any{"item": map[string]any{"type": "movie", "title": "x", "tmdbId": 1}, "positionMs": -1}), 400)
	for i := 0; i < 10; i++ {
		e.expect(e.do("GET", "/api/watch/AAA-AAA", host.Token, nil), 404)
	}
	e.expect(e.do("GET", "/api/watch/AAA-AAA", host.Token, nil), 429)
}
