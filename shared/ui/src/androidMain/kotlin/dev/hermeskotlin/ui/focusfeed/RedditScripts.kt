package dev.hermeskotlin.ui.focusfeed

/**
 * Keeps Reddit's site dark and to the point: its own top bar, ads, the prompts for its app and what only works signed
 * in (Join, Create Post) go, and so does the strip above a subreddit's name. Age checks, sign-in walls and "are you
 * human" pages are left alone. Runs before the page's own scripts and again whenever the page changes.
 */
internal const val REDDIT_LOOK_SCRIPT = """
(function() {
  if (window.__ffLook) { window.__ffLook(); return; }
  var css = [
    ':root, html, body { color-scheme: dark !important; background: #0f0f0f !important; color: #f1f1f1 !important;',
    '  --color-neutral-background: #0f0f0f !important; --color-neutral-background-strong: #0f0f0f !important;',
    '  --color-neutral-background-medium: #161618 !important; --color-neutral-background-weak: #161618 !important;',
    '  --color-neutral-background-hover: #222226 !important; --color-neutral-content: #f1f1f1 !important;',
    '  --color-neutral-content-strong: #ffffff !important; --color-neutral-content-weak: #a1a1aa !important;',
    '  --color-neutral-border: #27272a !important; --color-neutral-border-weak: #27272a !important;',
    '  --color-ui-canvas: #0f0f0f !important; }',
    'body { margin-top: 0 !important; padding-top: 0 !important; }',
    'shreddit-app { --shreddit-header-height: 0px !important; }'
  ].join('\n') + [
    'shreddit-header', 'reddit-header-small', 'reddit-header-large', 'shreddit-top-bar', 'header.v2', '#header-container',
    'shreddit-ad-post', 'shreddit-comments-page-ad', 'shreddit-comment-tree-ad', 'ad-event-tracker', '[promoted]', '.promotedlink',
    '[data-testid="ad-slot"]', '[data-before-content="advertisement"]', '[data-faceplate-tracking-context*=\'"promoted":true\']',
    'xpromo-app-selector', 'xpromo-bottom-sheet', '[id^="configured-xpromo-"]:not([id*="nsfw"])', 'a[href*="open_in_app"]',
    'faceplate-tracker[noun="get_app_button"]', 'shreddit-async-loader[bundlename*="app_selector"]',
    'shreddit-join-button', 'create-post-button', 'shreddit-subreddit-header-buttons', 'faceplate-tracker[noun="create_post"]',
    'a[href${'$'}="/submit"]', 'a[href*="/submit?"]',
    'shreddit-community-banner', '.community-banner', '[class*="community-banner"]', '[data-ff-off]'
  ].map(function(one) { return '\n' + one + ' { display: none !important; }'; }).join('');
  var words = /^(join|create( a)? post|(open|view|continue|read)( this)?( post)?( in| on)?( the)?( reddit)? app|(get|use|try|download)( the)?( reddit)? app)${'$'}/i;
  var written = 'shreddit-comment, [slot="text-body"], [slot="comment"], .md, form';
  var frames = /nsfw|mature|over.?18|age.?(check|gate|verif)/i;
  function off(e) { if (!e.hasAttribute('data-ff-off')) e.setAttribute('data-ff-off', ''); }
  function look() {
    var root = document.documentElement;
    if (!root) return;
    if (root.classList.contains('theme-light')) root.classList.remove('theme-light');
    if (!root.classList.contains('theme-dark')) root.classList.add('theme-dark');
    if (!document.getElementById('ff-look')) {
      var style = document.createElement('style');
      style.id = 'ff-look';
      style.textContent = css;
      (document.head || root).appendChild(style);
    }
    if (!document.body) return;
    var prompt = false;
    document.querySelectorAll('button, a, [role="button"]').forEach(function(e) {
      var text = e.textContent;
      if (text.length < 60 && words.test(text.replace(/\s+/g, ' ').trim()) && !e.closest(written)) {
        off(e);
        if (/app${'$'}/i.test(text.trim())) prompt = true;
      }
    });
    document.querySelectorAll('shreddit-experience-tree, div.prompt, shreddit-async-loader[bundlename*="xpromo"]').forEach(function(e) {
      if (frames.test(e.outerHTML)) e.removeAttribute('data-ff-off');
      else if (e.tagName !== 'DIV' || e.querySelector('[name="view-in-app-button"]')) { off(e); prompt = true; }
    });
    // An app prompt also holds the page still.
    if (prompt && document.body.style.overflow === 'hidden' && !document.querySelector('#blocking-modal, [id*="nsfw"], [bundlename*="nsfw"]')) {
      document.body.style.overflow = '';
    }
    // A strip across the top with nothing in it. One that fills later comes back.
    document.querySelectorAll('[data-ff-strip]').forEach(function(e) {
      if (e.textContent.trim() || e.querySelector('img, video')) { e.removeAttribute('data-ff-strip'); e.removeAttribute('data-ff-off'); }
    });
    if (window.scrollY < 10 && /^\/r\/[^\/]+\/?${'$'}/.test(location.pathname)) {
      document.querySelectorAll('main div, shreddit-app div').forEach(function(e) {
        var box = e.getBoundingClientRect();
        if (box.top > 220 || box.height < 24 || box.height > 220 || box.width < innerWidth * 0.85 || e.textContent.trim()) return;
        if (e.shadowRoot || e.querySelector('img, video, svg, input, button, a') || Array.prototype.some.call(e.querySelectorAll('*'), function(x) { return x.tagName.indexOf('-') > 0; })) return;
        e.setAttribute('data-ff-strip', '');
        off(e);
      });
    }
  }
  var due = 0;
  function soon() { if (!due) due = setTimeout(function() { due = 0; try { look(); } catch (e) {} }, 80); }
  window.__ffLook = soon;
  try { look(); } catch (e) {}
  new MutationObserver(soon).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'promoted'] });
})();
"""

/** One look at the page for [PageSettling]: the document, its address, how much there is, and what stands where. */
internal const val REDDIT_GLANCE_SCRIPT = """
(function() {
  try {
    if (!document.body || location.protocol.indexOf('http') !== 0) return '';
    var spots = [], columns = 5, rows = 20;
    for (var i = 0; i < columns * rows; i++) {
      var x = innerWidth * (i % columns + 0.5) / columns, y = innerHeight * (Math.floor(i / columns) + 0.5) / rows;
      var e = document.elementFromPoint(x, y), deep = 0;
      while (e && e.shadowRoot && deep++ < 12) {
        var inner = e.shadowRoot.elementFromPoint(x, y);
        if (!inner || inner === e) break;
        e = inner;
      }
      if (!e) { spots.push('-'); continue; }
      var box = e.getBoundingClientRect();
      spots.push([e.tagName, Math.round(box.left), Math.round(box.top), Math.round(box.width), Math.round(box.height), e.childElementCount, e.tagName === 'IMG' ? e.complete : ''].join());
    }
    var posts = document.querySelector('shreddit-post, shreddit-comment, article, [data-testid="search-post-unit"], [data-testid="post-container"]');
    var fill = posts ? 'Posts' : document.body.innerText.trim().length > 40 ? 'Text' : 'Blank';
    return [performance.timeOrigin, location.href, fill, spots.join(' ')].join('\n');
  } catch (e) { return ''; }
})()
"""

/** Stops what plays, also inside Reddit's own elements. */
internal const val REDDIT_QUIET_SCRIPT = "(function q(r){r.querySelectorAll('*').forEach(function(e){" +
    "if(e.pause)try{e.pause()}catch(x){}if(e.shadowRoot)q(e.shadowRoot)})})(document)"
