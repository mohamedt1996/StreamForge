"""Changes this checkout only, for the test in an emulator: releases come from the test's own server, waits are short, and the
emulator's processor is included. 'old' patches the updater before this work. Never merged."""
import pathlib, sys
A = pathlib.Path("android/app/src/main/java/com/mohamedt/streamforge"); SITE = "http://10.0.2.2:8099"
def sub(p, a, b):
    s = p.read_text(); assert a in s, (p, a); p.write_text(s.replace(a, b, 1))
U = A / "core/Updates.kt"
sub(U, "https://api.github.com/repos/mohamedt1996/StreamForge/releases/latest", SITE + "/latest")
if "old" not in sys.argv:
    sub(U, "https://github.com/mohamedt1996/StreamForge/releases/download/", SITE + "/dl/")
    sub(U, "CHECK_EVERY = HOUR", "CHECK_EVERY = 20_000L")
    sub(U, "LOOK_EVERY = 5 * MINUTE", "LOOK_EVERY = 5_000L")
    sub(U, "SNOOZE = 20 * HOUR", "SNOOZE = 60_000L")
    sub(U, "LEFT = MINUTE", "LEFT = 15_000L")
    sub(U, "LEFT_PAUSED = 30 * MINUTE", "LEFT_PAUSED = 60_000L")
    sub(U, "var state by mutableStateOf<State>(State.Idle); private set", "private var stateNow by mutableStateOf<State>(State.Idle)\n    var state: State get() = stateNow; private set(v) { if (v != stateNow) android.util.Log.i(\"UPD\", \"$v ready=$ready of ${available?.build}\"); stateNow = v }")
sub(A / "MainActivity.kt", '        setContent {\n', '''        intent.getStringExtra("play")?.let { url ->
            Player.play(this, PlaybackRequest(MediaItem("bench:film", MediaType.OTHER, "Film", origin = Origin("tmdb")), source = PlaybackSource("bench", SourceKind.Direct(url), "Film", provider = "Test")))
        }
        setContent {\n''')
sub(A / "MainActivity.kt", "        super.onNewIntent(intent)\n", '''        super.onNewIntent(intent)
        intent.getStringExtra("play")?.let { url ->
            Player.play(this, PlaybackRequest(MediaItem("bench:film", MediaType.OTHER, "Film", origin = Origin("tmdb")), source = PlaybackSource("bench", SourceKind.Direct(url), "Film", provider = "Test")))
        }
''')
g = pathlib.Path("android/app/build.gradle.kts")
sub(g, 'include("armeabi-v7a", "arm64-v8a")\n            isUniversalApk = true', 'include("x86", "x86_64")\n            isUniversalApk = false')
sub(g, 'excludes += setOf("lib/x86/**", "lib/x86_64/**")', '')
