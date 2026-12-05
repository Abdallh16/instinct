// AI agent page agent. Injected at document start into EVERY frame (WebViewCompat.addDocumentStartJavaScript).
// Frames talk to their parent with postMessage, so cross-origin iframes work. Results are polled by the app via window.__aiRes.
(function () {
  if (window.__aiLoaded) return;
  window.__aiLoaded = true;
  var refs = {}, nextId = 1, frames = [], pending = {}, gmap = {};
  window.__aiRes = window.__aiRes || {};
  // Closed-by-default internal copy buffer. While the agent itself presses a site's Copy button, copy calls are
  // captured here instead of reaching the phone's clipboard. Outside that window nothing is intercepted.
  var capOn = false;
  window.__aiClipBuf = null;
  function relayClip(t) {
    if (window.top === window) window.__aiClipBuf = t;
    else { try { window.top.postMessage({ __ai: 1, t: 'clip', text: t }, '*'); } catch (e) {} }
  }
  window.__aiSetCap = function (on) {
    capOn = !!on;
    var fs = document.querySelectorAll('iframe');
    for (var i = 0; i < fs.length; i++) { try { fs[i].contentWindow.postMessage({ __ai: 1, t: 'cap', on: capOn }, '*'); } catch (e) {} }
  };
  try {
    var CP = window.Clipboard && window.Clipboard.prototype;
    if (CP) {
      var ow = CP.writeText, owr = CP.write;
      CP.writeText = function (t) { if (capOn) { relayClip(String(t)); return Promise.resolve(); } return ow.apply(this, arguments); };
      if (owr) CP.write = function (items) {
        if (!capOn) return owr.apply(this, arguments);
        try {
          var it = items && items[0];
          if (it && it.types.indexOf('text/plain') >= 0) return it.getType('text/plain').then(function (b) { return b.text(); }).then(function (t) { relayClip(t); });
        } catch (e) {}
        return Promise.resolve();
      };
    }
    var oe = document.execCommand;
    document.execCommand = function (c) {
      var k = String(c).toLowerCase();
      if (capOn && (k === 'copy' || k === 'cut')) {
        var s = '', ae = document.activeElement;
        try {
          if (ae && (ae.tagName === 'TEXTAREA' || ae.tagName === 'INPUT') && ae.selectionEnd > ae.selectionStart) s = ae.value.substring(ae.selectionStart, ae.selectionEnd);
          else s = String(window.getSelection());
        } catch (x) {}
        relayClip(s);
        return true;
      }
      return oe.apply(document, arguments);
    };
  } catch (e) {}
  var SEL = 'a[href],button,input:not([type=hidden]),select,textarea,summary,iframe[src],[role=button],[role=link],[role=checkbox],[role=radio],[role=tab],[role=menuitem],[role=option],[role=switch],[role=combobox],[role=textbox],[contenteditable=""],[contenteditable=true],[onclick],[tabindex]:not([tabindex="-1"])';

  function visRect(el) {
    var r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return null;
    var cs = getComputedStyle(el);
    if (cs.visibility === 'hidden' || cs.display === 'none' || parseFloat(cs.opacity) === 0 || cs.pointerEvents === 'none') return null;
    if (r.bottom < 0 || r.right < 0 || r.top > innerHeight || r.left > innerWidth) return null;
    return r;
  }
  function trim(s, n) { s = (s || '').replace(/\s+/g, ' ').trim(); return s.length > n ? s.slice(0, n) + '...' : s; }
  // The accessible name, the way a screen reader computes it: this is what "click the Sign in button"
  // has to match, and it is what browser-use / Playwright agents key on.
  function labelOf(el) {
    var l = el.getAttribute('aria-label');
    if (!l) {
      var lb = el.getAttribute('aria-labelledby');
      if (lb) l = lb.split(/\s+/).map(function (id) { var n = (el.ownerDocument || document).getElementById(id); return n ? (n.innerText || n.textContent || '') : ''; }).join(' ');
    }
    if (!l && el.labels && el.labels.length) l = el.labels[0].innerText;
    if (!l && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA')) l = el.placeholder || el.name || el.id;
    if (!l) l = el.innerText || el.value || '';
    if (!l) l = el.title || el.alt || el.getAttribute('data-tooltip') || el.getAttribute('data-testid') || '';
    if (!l) { var img = el.querySelector && el.querySelector('img[alt],svg title,[aria-label]'); if (img) l = img.getAttribute('aria-label') || img.alt || img.textContent || ''; }
    if (!l && el.tagName === 'A') l = el.getAttribute('href');
    return trim(l, 70);
  }
  function roleOf(el) {
    var t = el.tagName, r = el.getAttribute('role');
    if (t === 'A') return 'link';
    if (t === 'BUTTON') return 'button';
    if (t === 'SELECT') return 'select';
    if (t === 'TEXTAREA') return 'textbox';
    if (t === 'INPUT') {
      var ty = (el.type || 'text').toLowerCase();
      if (ty === 'checkbox' || ty === 'radio') return ty;
      if (ty === 'submit' || ty === 'button' || ty === 'reset' || ty === 'image') return 'button';
      return ty === 'password' ? 'password' : 'textbox';
    }
    if (el.isContentEditable) return 'textbox';
    return r || 'clickable';
  }
  // Collect matches through open shadow roots too: modern editors (and AI Studio) put their fields inside them.
  function allMatches(sel, root, out, depth) {
    if (depth > 5 || out.length > 4000) return;
    var els = root.querySelectorAll(sel);
    for (var i = 0; i < els.length; i++) out.push(els[i]);
    var all = root.querySelectorAll('*');
    var n = Math.min(all.length, 3000);
    for (var j = 0; j < n; j++) {
      var sr = all[j].shadowRoot;
      if (sr) allMatches(sel, sr, out, depth + 1);
    }
  }
  function usable(el) {
    if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
    var r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    var cs = getComputedStyle(el);
    if (cs.visibility === 'hidden' || cs.display === 'none' || parseFloat(cs.opacity) === 0) return false;
    return true;
  }
  function localItems() {
    refs = {}; nextId = 1;
    var els = [];
    allMatches(SEL, document, els, 0);
    var t0 = Date.now(), cap = Math.min(els.length, 2000);
    var editables = [], others = [], seen = [];
    function push(el, role, label, r, off) {
      for (var k = 0; k < seen.length; k++) if (seen[k] !== el && seen[k].contains(el) && labelOf(seen[k]) === label) return;
      seen.push(el);
      var it = { role: role, label: label, rect: { x: r.left, y: r.top, w: r.width, h: r.height } };
      if (off) it.off = true;
      if (role === 'textbox' || role === 'password' || role === 'select') it.value = role === 'password' ? (el.value ? '(filled)' : '') : trim(el.value || '', 60);
      if (role === 'checkbox' || role === 'radio') it.checked = !!el.checked;
      (role === 'textbox' || role === 'password' || role === 'select' || el.isContentEditable ? editables : others).push({ el: el, it: it });
    }
    for (var i = 0; i < cap; i++) {
      if ((i & 31) === 31 && Date.now() - t0 > 900) break; // weak CPU / huge DOM: stop early with what we have
      var el = els[i];
      if (!usable(el)) continue;
      var role = roleOf(el), label = labelOf(el);
      if (el.tagName === 'IFRAME') {
        // A cross-origin frame (Google's sign-in button lives in one) cannot be read or scripted from here,
        // but it can still be tapped, so it is listed as a frame with its source host.
        var src = el.getAttribute('src') || '';
        var host = '';
        try { host = new URL(src, location.href).host; } catch (e) { host = src.slice(0, 40); }
        label = ((el.getAttribute('title') || '') + (host ? ' [' + host + ']' : '')).trim() || 'embedded frame';
        role = 'frame';
      }
      if (role === 'clickable' && !label) continue;
      var r = el.getBoundingClientRect();
      push(el, role, label, r, r.bottom < 0 || r.top > innerHeight);
    }
    // Fields first: a prompt box below the fold must never be crowded out by page links.
    var chosen = editables.slice(0, 25).concat(others.slice(0, Math.max(20, 80 - Math.min(25, editables.length))));
    var out = [];
    for (var c = 0; c < chosen.length; c++) {
      var key = 'e' + (nextId++);
      refs[key] = chosen[c].el;
      var item = chosen[c].it;
      item.key = key;
      out.push(item);
    }
    return out;
  }
  function request(win, msg, ms) {
    return new Promise(function (resolve) {
      var id = Math.random().toString(36).slice(2);
      pending[id] = function (d) { delete pending[id]; resolve(d); };
      msg.__ai = 1; msg.id = id;
      try { win.postMessage(msg, '*'); } catch (e) { delete pending[id]; resolve(null); return; }
      setTimeout(function () { if (pending[id]) { delete pending[id]; resolve(null); } }, ms);
    });
  }
  function snapshotLocal() {
    var items = localItems();
    frames = [];
    var fels = document.querySelectorAll('iframe,frame'), jobs = [];
    for (var i = 0; i < fels.length && frames.length < 8; i++) {
      var f = fels[i], r = visRect(f); if (!r) continue;
      var idx = frames.length; frames.push(f);
      (function (idx, f) {
        jobs.push(request(f.contentWindow, { t: 'snap' }, 900).then(function (res) {
          if (!res || !res.items) return;
          var r2 = f.getBoundingClientRect();
          res.items.forEach(function (it) {
            var x = it.rect.x + r2.left + f.clientLeft, y = it.rect.y + r2.top + f.clientTop;
            if (x > innerWidth || y > innerHeight || x + it.rect.w < 0 || y + it.rect.h < 0) return;
            it.rect.x = x; it.rect.y = y; it.key = 'c' + idx + ':' + it.key; it.frame = true;
            items.push(it);
          });
        }));
      })(idx, f);
    }
    return Promise.all(jobs).then(function () { return { items: items }; });
  }
  function center(el) {
    var r = el.getBoundingClientRect();
    return { x: r.left + r.width / 2, y: r.top + r.height / 2, w: r.width, h: r.height };
  }
  function setNative(el, v) {
    var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    var d = Object.getOwnPropertyDescriptor(proto, 'value');
    if (d && d.set) d.set.call(el, v); else el.value = v;
  }
  function actLocal(key, op, val) {
    var el = refs[key];
    if (!el || !el.isConnected) return { ok: false, err: 'stale' };
    try {
      if (op === 'locate') {
        el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
        var c = center(el), hit = true;
        try { var top = el.ownerDocument.elementFromPoint(c.x, c.y); hit = !!top && (top === el || el.contains(top) || top.contains(el)); } catch (e) {}
        var enabled = !(el.disabled || el.getAttribute('aria-disabled') === 'true');
        var cs = null; try { cs = getComputedStyle(el); } catch (e) {}
        var visible = !!cs && cs.visibility !== 'hidden' && cs.display !== 'none' && parseFloat(cs.opacity) !== 0;
        var stable = c.w >= 1 && c.h >= 1;
        return { ok: true, rect: c, hit: hit, enabled: enabled, visible: visible, stable: stable, role: roleOf(el), label: labelOf(el) };
      }
      if (op === 'jsclick') { el.scrollIntoView({ block: 'center' }); el.click(); return { ok: true }; }
      if (op === 'focus') { el.focus(); return { ok: true }; }
      if (op === 'settext') {
        el.scrollIntoView({ block: 'center' }); el.focus();
        var target = el;
        var inner = el.querySelector && el.querySelector('textarea,[contenteditable=""],[contenteditable=true]');
        var cur = '';
        function apply(node) {
          if (node.isContentEditable) {
            node.focus();
            try {
              var sel = window.getSelection(), range = document.createRange();
              range.selectNodeContents(node); sel.removeAllRanges(); sel.addRange(range);
              document.execCommand('insertText', false, val);
            } catch (e) {}
            var got = (node.innerText || '').trim();
            if (got !== val.trim()) {
              node.textContent = val;
              node.dispatchEvent(new InputEvent('input', { bubbles: true, data: val, inputType: 'insertText' }));
            }
          } else {
            setNative(node, ''); node.dispatchEvent(new Event('input', { bubbles: true }));
            setNative(node, val);
            node.dispatchEvent(new InputEvent('input', { bubbles: true, data: val, inputType: 'insertText' }));
            node.dispatchEvent(new Event('change', { bubbles: true }));
          }
          return node.isContentEditable ? (node.innerText || '') : (node.value || '');
        }
        cur = apply(target);
        if (cur.trim() !== val.trim() && inner && inner !== target) { target = inner; cur = apply(inner); }
        return { ok: true, matches: cur.trim() === val.trim(), used: target.tagName };
      }
      if (op === 'clear') { if (el.isContentEditable) el.textContent = ''; else setNative(el, ''); el.dispatchEvent(new Event('input', { bubbles: true })); return { ok: true }; }
      if (op === 'select') {
        if (el.tagName !== 'SELECT') return { ok: false, err: 'not a select' };
        var v = (val || '').trim().toLowerCase(), opt = null;
        for (var i = 0; i < el.options.length; i++) { var o = el.options[i]; if (o.value.toLowerCase() === v || o.text.trim().toLowerCase() === v) { opt = o; break; } }
        if (!opt) for (var j = 0; j < el.options.length; j++) if (el.options[j].text.toLowerCase().indexOf(v) >= 0) { opt = el.options[j]; break; }
        if (!opt) return { ok: false, err: 'option not found: ' + val + '. Options: ' + Array.prototype.map.call(el.options, function (x) { return x.text.trim(); }).slice(0, 25).join(' | ') };
        el.value = opt.value; el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true }));
        return { ok: true, chosen: opt.text.trim() };
      }
      if (op === 'paste') {
        el.scrollIntoView({ block: 'center' }); el.focus();
        var before = el.isContentEditable ? el.textContent : el.value;
        var ok = false;
        try { ok = document.execCommand('insertText', false, val); } catch (e) {}
        if (!ok) {
          if (el.isContentEditable) el.textContent = before + val; else setNative(el, before + val);
          el.dispatchEvent(new InputEvent('input', { bubbles: true, data: val, inputType: 'insertText' }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
        }
        var after = el.isContentEditable ? el.textContent : el.value;
        return { ok: true, inserted: after.length - before.length, length: after.length };
      }
      if (op === 'getvalue') return { ok: true, value: el.isContentEditable ? el.textContent : el.value };
      return { ok: false, err: 'unknown op' };
    } catch (e) { return { ok: false, err: String(e) }; }
  }
  function act(key, op, val) {
    var m = /^c(\d+):(.*)$/.exec(key);
    if (!m) return Promise.resolve(actLocal(key, op, val));
    var f = frames[+m[1]];
    if (!f || !f.isConnected) return Promise.resolve({ ok: false, err: 'stale' });
    try { f.scrollIntoView({ block: 'center', inline: 'center' }); } catch (e) {}
    return request(f.contentWindow, { t: 'act', key: m[2], op: op, val: val }, 2500).then(function (res) {
      if (!res) return { ok: false, err: 'frame did not answer' };
      if (res.rect) { var r2 = f.getBoundingClientRect(); res.rect.x += r2.left + f.clientLeft; res.rect.y += r2.top + f.clientTop; }
      return res;
    });
  }
  window.addEventListener('message', function (e) {
    var d = e.data;
    if (!d || d.__ai !== 1) return;
    if (d.t === 'res') { var p = pending[d.id]; if (p) p(d.data); return; }
    if (d.t === 'clip') { if (window.top === window) window.__aiClipBuf = d.text; return; }
    if (d.t === 'cap') { if (e.source === window.parent) window.__aiSetCap(d.on); return; }
    if (e.source !== window.parent || window.parent === window) return;
    var reply = function (data) { try { window.parent.postMessage({ __ai: 1, t: 'res', id: d.id, data: data }, '*'); } catch (x) {} };
    if (d.t === 'snap') snapshotLocal().then(reply);
    else if (d.t === 'act') act(d.key, d.op, d.val).then(reply);
  });

  // ---- large-text extraction ---------------------------------------------------------------
  function textOf(el) {
    if (!el) return '';
    if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') return el.value || '';
    var t = el.innerText;
    if (t === undefined || t === null) t = el.textContent || '';
    return t;
  }
  function clsOf(el) {
    var c = el.className;
    if (c && c.baseVal !== undefined) c = c.baseVal;
    return (c || '').toString().toLowerCase();
  }
  function codeScore(el) {
    var t = el.tagName, c = clsOf(el), s = 0;
    if (t === 'PRE' || t === 'TEXTAREA') s += 40;
    if (t === 'CODE') s += 20;
    if (c.indexOf('code') >= 0 || c.indexOf('highlight') >= 0 || c.indexOf('monaco') >= 0 || c.indexOf('ace_') >= 0 || c.indexOf('cm-') >= 0) s += 30;
    if (c.indexOf('editor') >= 0) s += 15;
    if (el.getAttribute('role') === 'textbox' || el.getAttribute('aria-multiline') === 'true') s += 10;
    return s;
  }
  function pickTextEl() {
    var best = null, bestScore = -1;
    var els = document.querySelectorAll('pre,code,textarea,[class*=code],[class*=highlight],[class*=editor],[class*=monaco],[class*=ace_],[class*=cm-],[role=textbox],[aria-multiline=true],main,article');
    for (var i = 0; i < els.length && i < 4000; i++) {
      var el = els[i], len = textOf(el).length;
      if (len < 20) continue;
      var score = codeScore(el) * 1000 + Math.min(len, 1000000) / 1000;
      if (score > bestScore) { bestScore = score; best = el; }
    }
    if (!best && document.body) best = document.body;
    return best;
  }
  function extractLocal(args) {
    var el = null, how = 'auto';
    if (args.ref) {
      var k = gmap[args.ref];
      if (!k) return { ok: false, err: 'unknown ref ' + args.ref + ' (take a fresh snapshot first)' };
      el = refs[k]; how = 'ref';
    } else if (args.selector) {
      try { el = document.querySelector(args.selector); } catch (e) { return { ok: false, err: 'bad selector' }; }
      how = 'selector';
    } else { el = pickTextEl(); }
    if (!el) return { ok: false, err: 'nothing to extract on this page' };
    var full = (args.mode === 'html') ? (el.outerHTML || '') : textOf(el);
    var off = Math.max(0, args.offset || 0), max = Math.max(1000, Math.min(args.max || 16000, 60000));
    return { ok: true, total: full.length, offset: off, text: full.slice(off, off + max), tag: el.tagName,
      cls: clsOf(el).slice(0, 80), how: how, lines: full ? full.split('\n').length : 0, truncated: off + max < full.length };
  }
  /** Small snapshot for the result of an action: no page text, at most [max] elements. */
  function briefLocal(max) {
    var items = localItems().slice(0, max || 40);
    var vv = window.visualViewport;
    return { ok: true, url: location.href, title: document.title, items: items,
      scrollY: Math.round(window.scrollY), docH: Math.round(Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0)), vh: innerHeight,
      vv: { w: vv ? vv.width : innerWidth, ox: vv ? vv.offsetLeft : 0, oy: vv ? vv.offsetTop : 0 }, brief: true,
      text: trim(document.body ? document.body.innerText : '', 700) };
  }
  function findLocal(query, limit) {
    var q = (query || '').toLowerCase();
    if (!q) return Promise.resolve({ ok: false, err: 'query is empty' });
    return snapshotLocal().then(function (r) {
      gmap = {};
      var n = 1;
      r.items.forEach(function (it) { it.n = n; gmap[n] = it.key; n++; });
      var hits = [];
      for (var i = 0; i < r.items.length && hits.length < (limit || 12); i++) {
        var it = r.items[i];
        if ((it.label || '').toLowerCase().indexOf(q) >= 0) hits.push(it);
      }
      var vv = window.visualViewport;
      return { ok: true, url: location.href, title: document.title, items: hits, totalItems: r.items.length,
        scrollY: Math.round(window.scrollY), docH: Math.round(document.documentElement.scrollHeight), vh: innerHeight,
        vv: { w: vv ? vv.width : innerWidth, ox: vv ? vv.offsetLeft : 0, oy: vv ? vv.offsetTop : 0 } };
    });
  }
  function blobText(url, off, max) {
    return fetch(url).then(function (r) { return r.text(); }).then(function (t) {
      return { ok: true, total: t.length, offset: off, text: t.slice(off, off + max), truncated: off + max < t.length };
    }).catch(function (e) { return { ok: false, err: 'blob read failed: ' + e }; });
  }
  // Remember blobs a page creates, so a blob: download can be read as text instead of being dropped.
  window.__aiBlobs = {};
  try {
    var origCreate = URL.createObjectURL;
    if (origCreate) URL.createObjectURL = function (b) {
      var u = origCreate.call(URL, b);
      try { window.__aiBlobs[u] = b; } catch (e) {}
      return u;
    };
  } catch (e) {}

  // Entry point used by the app (top frame only).
  window.__ai = {
    run: function (id, op, argsJson) {
      var args = {}; try { args = JSON.parse(argsJson || '{}'); } catch (e) {}
      var done = function (o) { window.__aiRes[id] = JSON.stringify(o); };
      try {
        if (op === 'snap') {
          snapshotLocal().then(function (res) {
            gmap = {};
            var n = 1;
            window.__aiMeta = {};
            res.items.forEach(function (it) { it.n = n; gmap[n] = it.key; window.__aiMeta[n] = { role: it.role, label: it.label || '' }; n++; });
            var vv = window.visualViewport;
            var doc = document.documentElement;
            done({
              ok: true, url: location.href, title: document.title, items: res.items,
              scrollY: Math.round(window.scrollY), docH: Math.round(Math.max(doc.scrollHeight, document.body ? document.body.scrollHeight : 0)), vh: innerHeight,
              vv: { w: vv ? vv.width : innerWidth, ox: vv ? vv.offsetLeft : 0, oy: vv ? vv.offsetTop : 0 },
              text: trim(document.body ? document.body.innerText : '', 3500)
            });
          });
        } else if (op === 'brief') {
          var b = briefLocal(args.max);
          gmap = {};
          var bn = 1;
          window.__aiMeta = {};
          b.items.forEach(function (it) { it.n = bn; gmap[bn] = it.key; window.__aiMeta[bn] = { role: it.role, label: it.label || '' }; bn++; });
          done(b);
        } else if (op === 'extract') {
          done(extractLocal(args));
        } else if (op === 'find') {
          findLocal(args.q, args.limit).then(done).catch(function (e) { done({ ok: false, err: String(e) }); });
        } else if (op === 'blobtext') {
          blobText(args.url, Math.max(0, args.offset || 0), Math.max(1000, Math.min(args.max || 16000, 60000))).then(done).catch(function (e) { done({ ok: false, err: String(e) }); });
        } else if (op === 'act') {
          var key = gmap[args.ref];
          var meta = (window.__aiMeta || {})[args.ref];
          // Self-healing: the page re-rendered and the element the ref pointed at is gone. Find the same
          // element again by role + accessible name instead of failing the step.
          var heal = function () {
            if (!meta || !meta.label) return null;
            var again = localItems();
            for (var q = 0; q < again.length; q++) {
              if (again[q].label === meta.label && (!meta.role || again[q].role === meta.role)) return again[q].key;
            }
            return null;
          };
          if (key) { var oldEl = refs[key]; if (oldEl && !oldEl.isConnected) { var hk0 = heal(); if (hk0) key = hk0; } }
          if (!key) { var hk1 = heal(); if (hk1) key = hk1; }
          if (!key) {
            // Self-healing: the page re-rendered and the refs moved. Find the same element by role + name.
            var meta = (window.__aiMeta || {})[args.ref];
            if (meta && meta.label) {
              var again = localItems();
              var pick = null;
              for (var q = 0; q < again.length; q++) {
                if (again[q].label === meta.label && (!meta.role || again[q].role === meta.role)) { pick = again[q]; break; }
              }
              if (pick) { key = pick.key; window.__aiHealed = true; }
            }
            if (!key) { done({ ok: false, err: 'unknown ref ' + args.ref + ' (refs only exist for the latest snapshot)' }); return; }
          }
          act(key, args.op, args.val).then(function (r) {
            var vv = window.visualViewport;
            r.vv = { w: vv ? vv.width : innerWidth, ox: vv ? vv.offsetLeft : 0, oy: vv ? vv.offsetTop : 0 };
            done(r);
          });
        } else done({ ok: false, err: 'unknown op' });
      } catch (e) { done({ ok: false, err: String(e) }); }
    }
  };
})();
