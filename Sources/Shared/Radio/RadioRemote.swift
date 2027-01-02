import Foundation

extension RemoteState {
    /// For the phone that controls this TV: it can give it stations, and sees the one that plays when no film does.
    @MainActor
    var withRadio: RemoteState {
        var s = self
        s.radio = true
        let radio = RadioPlayer.shared
        if s.player == nil, let station = radio.station {
            s.player = RemotePlaying(title: station.name, subtitle: radio.errorText ?? radio.song ?? station.detail, poster: station.pictureURL, live: true,
                                     paused: !radio.isPlaying, buffering: radio.isWaiting, next: radio.hasNext)
        }
        return s
    }
}
