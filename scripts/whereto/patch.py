"""Changes this checkout only: a link that opens a title's page, and the emulators' processors. Never merged."""
import pathlib
A = pathlib.Path("android/app/src/main/java/com/mohamedt/streamforge")
def sub(p, a, b):
    s = p.read_text(); assert a in s, (p, a); p.write_text(s.replace(a, b, 1))
sub(A / "library/DeepLink.kt", '        when (data.host) {\n', '        when (data.host) {\n            "bench" -> bench = data\n')
sub(A / "library/DeepLink.kt", '    var channelId by', '    var bench by mutableStateOf<Uri?>(null)\n    var channelId by')
sub(A / "MainActivity.kt", '    // Another profile starts on Home', '''    LaunchedEffect(DeepLink.bench) {
        val d = DeepLink.bench ?: return@LaunchedEffect
        DeepLink.bench = null
        val id = d.getQueryParameter("id")!!.toInt()
        nav.clear()
        nav.push(Screen.Detail(MediaItem("tmdb:bench:$id", if (d.getQueryParameter("kind") == "tv") MediaType.SERIES else MediaType.MOVIE,
            d.getQueryParameter("title")!!, null, tmdbId = id, origin = Origin("tmdb", id.toLong()))))
    }
    // Another profile starts on Home''')
g = pathlib.Path("android/app/build.gradle.kts")
sub(g, 'include("armeabi-v7a", "arm64-v8a")', 'include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")')
