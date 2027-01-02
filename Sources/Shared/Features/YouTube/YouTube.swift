import Foundation

// YouTube beside Live TV. What YouTube's rules allow decides how this works: videos play only in its own
// embedded player, which also tells what a channel has; titles come from its oEmbed address. Its pages and
// its RSS feed (barred to apps in robots.txt) are never read, so a name like @nasa can be looked up only
// with a Google data key of one's own. Apple TV has no web view and so no player: it only carries the list.

/// Something followed on YouTube. The id says what it is, and is the same on every device.
struct YouTubeFollow: Codable, Hashable, Identifiable {
    enum Kind { case channel, playlist, video }

    var id: String
    var name = ""

    var kind: Kind {
        if YouTubeLink.isChannel(id) { return .channel }
        return YouTubeLink.isVideo(id) ? .video : .playlist
    }

    /// The list that the player opens: a channel's uploads are a playlist of their own.
    var list: String? {
        switch kind {
        case .channel: return "UU\(id.dropFirst(2))"
        case .playlist: return id
        case .video: return nil
        }
    }

    /// A channel's live streams, the newest first.
    var liveList: String? { kind == .channel ? "UULV\(id.dropFirst(2))" : nil }

    /// Its page on YouTube.
    var page: URL? {
        switch kind {
        case .channel: return URL(string: "https://www.youtube.com/channel/\(id)")
        case .playlist: return URL(string: "https://www.youtube.com/playlist?list=\(id)")
        case .video: return URL(string: "https://www.youtube.com/watch?v=\(id)")
        }
    }
}

/// What someone pasted or typed.
enum YouTubeLink: Equatable {
    case direct(String)
    /// A name that only Google's data service turns into a channel: the field is forHandle or forUsername.
    case named(field: String, name: String)

    private static func whole(_ text: String, _ pattern: String) -> Bool {
        text.range(of: "^(?:\(pattern))\\z", options: .regularExpression) != nil
    }

    static func isChannel(_ id: String) -> Bool { whole(id, "UC[A-Za-z0-9_-]{22}") }
    static func isVideo(_ id: String) -> Bool { whole(id, "[A-Za-z0-9_-]{11}") }
    static func isPlaylist(_ id: String) -> Bool { whole(id, "(PL|UU|FL|OL)[A-Za-z0-9_-]{10,62}") }
    /// Ids from other devices end up in a web page: nothing but the three known shapes gets in.
    static func isID(_ id: String) -> Bool { isChannel(id) || isVideo(id) || isPlaylist(id) }
    private static func isHandle(_ text: String) -> Bool { whole(text, "@[\\p{L}\\p{N}._·-]{3,60}") }

    static func parse(_ raw: String) -> YouTubeLink? {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if isChannel(text) { return .direct(text) }
        if isHandle(text) { return .named(field: "forHandle", name: text) }
        guard let url = URLComponents(string: text.contains("://") ? text : "https://" + text),
              ["http", "https"].contains(url.scheme?.lowercased() ?? ""), url.user == nil, url.password == nil,
              let host = url.host?.lowercased() else { return nil }
        let path = url.path.split(separator: "/").map(String.init)
        if host == "youtu.be" { return path.first.flatMap { isVideo($0) ? .direct($0) : nil } }
        guard ["youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "www.youtube-nocookie.com"].contains(host),
              let first = path.first else { return nil }
        let second = path.count > 1 ? path[1] : ""
        func query(_ name: String) -> String { url.queryItems?.first { $0.name == name }?.value ?? "" }
        func video(_ id: String) -> YouTubeLink? { isVideo(id) ? .direct(id) : nil }
        switch first {
        case "channel": return isChannel(second) ? .direct(second) : nil
        case "user": return (1...60).contains(second.count) ? .named(field: "forUsername", name: second) : nil
        case "playlist": return list(query("list"))
        case "embed" where second == "videoseries": return list(query("list"))
        case "watch": return video(query("v"))
        case "live", "shorts", "embed", "v": return video(second)
        default: return isHandle(first) ? .named(field: "forHandle", name: first) : nil
        }
    }

    /// A channel's own list of uploads is the channel. Mixes and private lists (RD…, WL, LL) belong to one person.
    private static func list(_ id: String) -> YouTubeLink? {
        let channel = "UC\(id.dropFirst(2))"
        if id.hasPrefix("UU"), isChannel(channel) { return .direct(channel) }
        return isPlaylist(id) ? .direct(id) : nil
    }
}

/// Names and titles, from the addresses that YouTube offers for that. Nothing of it is kept on the device.
@MainActor
@Observable
final class YouTubeInfo {
    static let shared = YouTubeInfo()

    struct Info: Equatable {
        var title = ""
        var author = ""
        var thumbnail: URL?
        /// Its owner lets it play on YouTube only.
        var elsewhere = false
    }

    struct Problem: LocalizedError {
        var errorDescription: String?
        init(_ text: String) { errorDescription = text }
    }

    private var known: [String: Info] = [:]
    @ObservationIgnored private var loading: Set<String> = []
    private init() {}

    func of(_ id: String) -> Info? { known[id] }

    /// The name to show: YouTube's newest, else the one it had when it was followed.
    func name(_ follow: YouTubeFollow) -> String {
        let info = known[follow.id]
        let now = follow.kind == .channel ? info?.author : info?.title
        if let now, !now.isEmpty { return now }
        return follow.name.isEmpty ? follow.id : follow.name
    }

    nonisolated static func thumbnail(_ video: String) -> URL? { URL(string: "https://i.ytimg.com/vi/\(video)/mqdefault.jpg") }

    nonisolated static func address(_ id: String) -> URL? {
        let page = YouTubeFollow(id: id).list.map { "https://www.youtube.com/playlist?list=" + $0 } ?? "https://www.youtube.com/watch?v=" + id
        var c = URLComponents(string: "https://www.youtube.com/oembed")
        c?.queryItems = [URLQueryItem(name: "format", value: "json"), URLQueryItem(name: "url", value: page)]
        return c?.url
    }

    /// For a row on screen: quiet when it fails.
    func load(_ id: String) async {
        guard known[id] == nil, YouTubeLink.isID(id), loading.insert(id).inserted else { return }
        defer { loading.remove(id) }
        let (status, info) = (try? await Self.fetch(id)) ?? (0, nil)
        // YouTube names no title for some, such as streams that haven't begun.
        if let info { known[id] = info } else if (400...499).contains(status), status != 429 { known[id] = Info(elsewhere: status == 401 || status == 403) }
    }

    private nonisolated static func fetch(_ id: String) async throws -> (status: Int, info: Info?) {
        struct Answer: Decodable { var title: String?; var author_name: String?; var thumbnail_url: String? }
        guard let url = address(id) else { return (0, nil) }
        let (data, response) = try await URLSession.shared.data(for: URLRequest(url: url, timeoutInterval: 15))
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else { return (status, nil) }
        let a = try JSONDecoder().decode(Answer.self, from: data)
        return (status, Info(title: a.title ?? "", author: a.author_name ?? "", thumbnail: a.thumbnail_url.flatMap(URL.init(string:))))
    }

    /// What the link or name stands for, checked with YouTube. Throws a Problem with words for the person.
    func find(_ raw: String) async throws -> YouTubeFollow {
        switch YouTubeLink.parse(raw) {
        case nil:
            throw Problem("That isn't a link to a YouTube channel, playlist or video.".localizedUI)
        case .named(let field, let name):
            return try await named(field, name)
        case .direct(let id):
            let (status, info) = try await Self.fetch(id)
            guard let info else {
                if status >= 500 { throw URLError(.badServerResponse) }
                throw Problem((status == 401 || status == 403 ? "Its owner lets it play on YouTube only." : "YouTube has nothing at this link.").localizedUI)
            }
            known[id] = info
            return YouTubeFollow(id: id, name: YouTubeLink.isChannel(id) ? info.author : info.title)
        }
    }

    private func named(_ field: String, _ name: String) async throws -> YouTubeFollow {
        struct Answer: Decodable {
            struct Item: Decodable { struct Snippet: Decodable { var title: String? }; var id: String; var snippet: Snippet? }
            var items: [Item]?
        }
        let key = AppSettings.shared.youtubeKey
        guard !key.isEmpty else {
            throw Problem("YouTube tells apps which channel has this name only with a Google data key. Paste the channel's ID instead, or a link to one of its playlists or live streams.".localizedUI)
        }
        var c = URLComponents(string: "https://www.googleapis.com/youtube/v3/channels")
        c?.queryItems = [URLQueryItem(name: "part", value: "snippet"), URLQueryItem(name: field, value: name)]
        guard let url = c?.url else { throw URLError(.badURL) }
        var request = URLRequest(url: url, timeoutInterval: 15)
        request.setValue(key, forHTTPHeaderField: "X-Goog-Api-Key") // not in the address: those end up in logs
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else {
            throw Problem(String(format: "Google didn't accept the YouTube data key (%@). Check it in Settings.".localizedUI, "\(status)"))
        }
        guard let item = try JSONDecoder().decode(Answer.self, from: data).items?.first, YouTubeLink.isChannel(item.id) else {
            throw Problem("YouTube has no channel with this name.".localizedUI)
        }
        return YouTubeFollow(id: item.id, name: item.snippet?.title ?? name)
    }
}

/// The page around YouTube's player (the same one as in the Android app). It tells the app, as JSON:
/// list (the ids of a list's videos, empty when it has none), state (YouTube's number, and the place in the
/// list), failed (YouTube didn't load).
enum YouTubePage {
    static func html(_ follow: YouTubeFollow, origin: String, post: String) -> String {
        guard YouTubeLink.isID(follow.id) else { return "" }
        let list = follow.list ?? "", video = follow.list == nil ? follow.id : ""
        return """
        <!doctype html><html><head>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <meta name="referrer" content="strict-origin-when-cross-origin">
        <style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{display:block;width:100%;height:100%;border:0}</style>
        </head><body><div id="p"></div>
        <script>
        var player=null,api=false,ready=false,loaded=false,round=0,list='\(list)',video='\(video)',timer=null,left=0;
        function post(m){try{\(post)(JSON.stringify(m));}catch(e){}}
        function onYouTubeIframeAPIReady(){api=true;make();}
        function make(){
          var mine=++round,vars={playsinline:1,enablejsapi:1,fs:1,origin:'\(origin)',widget_referrer:'\(origin)/'};
          ready=false;
          if(list){vars.listType='playlist';vars.list=list;}
          var o={width:'100%',height:'100%',playerVars:vars,events:{
            onReady:function(){if(mine===round){ready=loaded=true;ask();}},
            onStateChange:function(e){if(mine===round)post({t:'state',s:e.data,i:video?0:player.getPlaylistIndex()});},
            onError:function(){left=Math.min(left,8);}
          }};
          if(video)o.videoId=video;
          player=new YT.Player('p',o);
        }
        function tell(ids){clearInterval(timer);post({t:'list',list:list||null,ids:ids});}
        function ask(){
          if(video){tell([video]);return;}
          left=40;clearInterval(timer);
          timer=setInterval(function(){
            var ids=(player.getPlaylist&&player.getPlaylist())||[];
            if(ids.length||--left<0)tell(ids);
          },250);
        }
        // A new player for another list: after cuePlaylist, getPlaylist goes on naming the videos of the list before.
        function sfList(id){
          list=id;
          if(!api)return;
          clearInterval(timer);player.destroy();
          if(!document.getElementById('p')){var d=document.createElement('div');d.id='p';document.body.insertBefore(d,document.body.firstChild);}
          make();
        }
        function sfPlayAt(i){if(!ready)return;if(video)player.playVideo();else player.playVideoAt(i);}
        function sfPlay(){if(ready)player.playVideo();}
        function sfPause(){if(ready)player.pauseVideo();}
        function sfToggle(){if(!ready)return;var s=player.getPlayerState();if(s===1||s===3)player.pauseVideo();else player.playVideo();}
        function sfSeek(d){if(ready)player.seekTo(Math.max(0,player.getCurrentTime()+d),true);}
        function sfStep(d){if(ready&&!video){if(d>0)player.nextVideo();else player.previousVideo();}}
        function sfFocus(){document.getElementById('p').focus();}
        function sfBlur(){document.getElementById('p').blur();window.focus();}
        setTimeout(function(){if(!loaded)post({t:'failed'});},20000);
        </script>
        <script src="https://www.youtube.com/iframe_api" onerror="post({t:'failed'})"></script>
        </body></html>
        """
    }
}
