package dev.hermeskotlin.ui.focusfeed

/** The frames of the feed's page that [inFrameScript] runs in. */
internal val IN_FRAME_SITES = setOf("https://www.youtube-nocookie.com", "https://www.youtube.com")

/**
 * Runs inside YouTube's frames on the feed's page, signed out as they are, and hears only the feed at [site]. The player:
 * keeps to the chosen quality, with the call YouTube's own menu makes, and leaves adverts out of what it reads while the
 * frame's address ends in `#ffads=1`. The chat of a finished stream: passes on the video's time. It answers no question
 * YouTube asks: where YouTube refuses to play, the page only gets to know.
 *
 * Page to frame: `{focus: quality, lines}` (0: YouTube chooses), `{focus: time, t}`.
 * Frame to page: `{focus: frame, ready: player|replay}`, `{focus: frame, refused: ads}`.
 */
internal fun inFrameScript(site: String): String = IN_FRAME.replace("SITE_ORIGIN", site.filter { it != '\'' && it != '\\' })

private const val IN_FRAME = """
(function () {
  if (window === window.top) return;
  var site = 'SITE_ORIGIN', host = location.hostname;
  function heard(take) {
    window.addEventListener('message', function (e) {
      if (e.origin === site && e.source === window.parent && e.data && typeof e.data === 'object' && e.data.focus) take(e.data);
    });
  }
  function say(what) { what.focus = 'frame'; window.parent.postMessage(what, site); }

  if (host === 'www.youtube-nocookie.com' && location.pathname.indexOf('/embed/') === 0) {
    var LINES = { highres: 4320, hd2160: 2160, hd1440: 1440, hd1080: 1080, hd720: 720, large: 480, medium: 360, small: 240, tiny: 144 };
    var want = null, set = '';
    var player = function () { var p = document.getElementById('movie_player'); return p && p.setPlaybackQualityRange && p.getAvailableQualityLevels ? p : null; };
    var hold = function () {
      var p = player(); if (!p || want === null) return;
      var id = (p.getVideoData && p.getVideoData() || {}).video_id || '';
      if (!want) { if (set) { p.setPlaybackQualityRange('auto', 'auto'); set = ''; } return; }
      var all = p.getAvailableQualityLevels().filter(function (q) { return LINES[q]; }); // from the best down
      if (!all.length) return;
      var pick = all.filter(function (q) { return LINES[q] <= want; })[0] || all[all.length - 1], key = id + '|' + pick;
      if (set !== key) { p.setPlaybackQualityRange(pick, pick); set = key; }
    };
    heard(function (m) { if (m.focus === 'quality') { want = Number(m.lines) || 0; hold(); } });
    setInterval(hold, 500);
    say({ ready: 'player' });

    // Adverts: what YouTube's answer says about them is taken out before its player reads it. '#ffads=0' leaves everything as it is.
    if (location.hash.indexOf('ffads=1') > 0) {
      var clean = function (o) {
        var r = o && typeof o === 'object' ? o.playerResponse && typeof o.playerResponse === 'object' ? o.playerResponse : o : null;
        if (r && r.playabilityStatus) ['adPlacements', 'adSlots', 'playerAds', 'adBreakHeartbeatParams'].forEach(function (k) { if (k in r) delete r[k]; });
        return o;
      };
      var parse = JSON.parse, json = Response.prototype.json;
      JSON.parse = function () { return clean(parse.apply(this, arguments)); };
      Response.prototype.json = function () { return json.apply(this, arguments).then(clean); };
      // YouTube refuses to play because of this: say so, and leave it at that.
      var told = false;
      setInterval(function () {
        var t = document.querySelector('.ytp-error, ytd-enforcement-message-view-model');
        if (!told && t && /ad ?block/i.test(t.textContent)) { told = true; say({ refused: 'ads' }); }
      }, 2000);
    }
  }

  // The chat of a stream that is over follows the time it is told; YouTube takes that from its own pages only.
  if (host === 'www.youtube.com' && location.pathname === '/live_chat_replay') {
    heard(function (m) { if (m.focus === 'time') window.postMessage({ 'yt-player-video-progress': Number(m.t) || 0 }, location.origin); });
    say({ ready: 'replay' });
  }
})();
"""
