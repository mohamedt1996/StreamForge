# Makes the app under test start a given film and say what it does. In a checkout that is thrown away.
import sys,pathlib,shutil
app=pathlib.Path(sys.argv[1]); K=app/'android/app/src/main/java/com/mohamedt/streamforge'
def sub(p,*rs):
    s=p.read_text()
    for a,b in rs: assert a in s,(p.name,a); s=s.replace(a,b,1)
    p.write_text(s)
shutil.copy(pathlib.Path(__file__).parent/'BenchActivity.kt',K/'BenchActivity.kt')
sub(app/'android/app/src/main/AndroidManifest.xml',('''        <activity
            android:name=".PlayerActivity"''','''        <activity android:name=".BenchActivity" android:exported="true" />
        <activity
            android:name=".PlayerActivity"'''))
LOG='android.util.Log.i("SUBSYNC", '
sub(K/'player/PlayerController.kt',('''.thenBy { it.lang })
''','''.thenBy { it.lang })
        addonSubtitles.firstOrNull { it.id == "bench" }?.let { delay(1500); loadAddonSubtitle(it) }
'''))
sub(K/'player/SubtitleSync.kt',
 ('''        if (now != address) turnTo(now)
''','''        if (now != address) { '''+LOG+'''"subtitle $now"); turnTo(now) }
        if (position.toInt() % 5 == 0) '''+LOG+'''"at %.1f state $state shift %+.2f delay ${mpv.string("sub-delay")} loaded ${loaded()?.ranges?.map { "%.0f-%.0f".format(it.start, it.endInclusive) }} dropped ${mpv.string("frame-drop-count")}/${mpv.string("decoder-frame-drop-count")}".format(position, shift))
'''),
 ('''            val start = mpv.writeLoaded(piece.from, piece.to, film.path) ?: return null
''','''            val t0 = System.nanoTime()
            val start = mpv.writeLoaded(piece.from, piece.to, film.path)
            val t1 = System.nanoTime(); '''+LOG+'''"piece %.1f-%.1f starts %s, written in %.0f ms, %.1f MB".format(piece.from, piece.to, start, (t1 - t0) / 1e6, film.length() / 1e6))
            if (start == null) return null
'''),
 ('''            return samples?.let { hearing.hear(start, it) }''','''            val t2 = System.nanoTime(); '''+LOG+'''"  sound in %.0f ms, %.1f s".format((t2 - t1) / 1e6, (samples?.size ?: 0) / 8000.0))
            val heard = samples?.let { hearing.hear(start, it) }
            '''+LOG+'''"  voices in %.0f ms, %.0f%% of it".format((System.nanoTime() - t2) / 1e6, (heard?.second?.average() ?: 0.0) * 100))
            return heard'''),
 ('''    private fun found(a: String, fit: SubtitleFit, position: Double) {
''','''    private fun found(a: String, fit: SubtitleFit, position: Double) {
        '''+LOG+'''"FOUND at %.1f: $fit delay here %+.2f".format(position, fit.delayAt(position)))
'''))
sub(K/'player/SyncPlan.kt',('''HeardVoices(start, voice).match(times)?.takeIf { sure(it, seconds) }''','''HeardVoices(start, voice).match(times)?.also { '''+LOG+'''"  best after $seconds s: shift %+.2f rate %.4f score %.2f lead %.2f".format(it.shift, it.rate, it.score, it.lead)) }?.takeIf { sure(it, seconds) }'''))
if len(sys.argv)>2 and sys.argv[2]=='tv': sub(K/'player/SubtitleSync.kt',('if (Perf.lowEnd(context)) SyncPlan(3e6) else SyncPlan()','SyncPlan(3e6)'),('if (Perf.lowEnd(context)) delay(1000)','delay(1000)'))
# The emulator's own processor type
sub(app/'android/app/build.gradle.kts',('include("armeabi-v7a", "arm64-v8a")','include("arm64-v8a", "x86_64")'),('excludes += setOf("lib/x86/**", "lib/x86_64/**")',''))
