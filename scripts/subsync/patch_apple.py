# In a checkout that is thrown away: says what each step of listening does.
import pathlib
p=pathlib.Path('Sources/Shared/Player/SubtitleSync.swift'); s=p.read_text()
def sub(a,b):
    global s; assert s.count(a)==1,a; s=s.replace(a,b)
sub("        guard let start = player.writeLoaded(from: piece.from, to: piece.to, path: film.path) else { return nil }\n        play(film, into: sound)\n",
"""        let t0 = Date(), begun = player.writeLoaded(from: piece.from, to: piece.to, path: film.path), t1 = Date()
        print("SUBSYNC piece", piece, "starts", begun ?? -1, "written in", Int(t1.timeIntervalSince(t0) * 1000), "ms,", ((try? Data(contentsOf: film).count) ?? 0) / 1000, "kB")
        guard let start = begun else { return nil }
        play(film, into: sound)
        let t2 = Date(); defer { print("SUBSYNC   sound in", Int(t2.timeIntervalSince(t1) * 1000), "ms, voices in", Int(Date().timeIntervalSince(t2) * 1000), "ms") }
""")
sub("    private func found(_ a: String, _ fit: SubtitleFit, _ position: Double) {\n","    private func found(_ a: String, _ fit: SubtitleFit, _ position: Double) {\n        print(\"SUBSYNC FOUND\", fit, \"at\", position)\n")
p.write_text(s)
p=pathlib.Path('Sources/Shared/Player/SyncPlan.swift'); s=p.read_text()
sub(".match(times).flatMap { Self.sure(",".match(times).flatMap { print(\"SUBSYNC   best after\", seconds, $0); return Self.sure(")
p.write_text(s)
