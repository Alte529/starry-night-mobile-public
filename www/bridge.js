/* Starry Night —— 原生桥接层
 * 对接 Capacitor 原生插件：PlayerPlugin（播放控制/状态事件）、LibraryPlugin（曲库持久化/选文件）。
 * 无 Capacitor 环境（浏览器预览）时降级为纯静态占位，不报错。
 */
(function () {
  'use strict';

  var cap = window.Capacitor || null;
  var plugins = cap && cap.Plugins ? cap.Plugins : null;
  var Player = plugins ? plugins.PlayerPlugin : null;
  var Library = plugins ? plugins.LibraryPlugin : null;
  var native = !!(Player && Library);

  // ---- 状态 ----
  var tracks = [];
  var current = null;
  var currentIdx = -1;
  var repeatMode = 0; // 0 顺序 / 1 单曲循环
  var lrcLines = [];
  var pollTimer = null;
  var lastTrackId = null;

  // ---- DOM 引用 ----
  var $ = function (sel) { return document.querySelector(sel); };
  var list = $('#trackList');
  var stitle = $('.stitle');
  var sartist = $('.sartist');
  var lrcTrack = $('#lrcTrack');
  var lrcItems = [];
  var activeLrcIdx = -999;
  var tcur = $('.tcur');
  var tdur = $('.tdur');
  var pfill = $('.pfill');
  var phead = $('.phead');
  var trackCover = document.querySelector('.ring-deco');

  // ---- 工具 ----
  function fmt(ms) {
    if (!ms || ms < 0) ms = 0;
    var m = Math.floor(ms / 60000);
    var s = Math.floor((ms % 60000) / 1000);
    return (m < 10 ? '0' : '') + m + ':' + (s < 10 ? '0' : '') + s;
  }

  function escapeHtml(v) {
    return String(v == null ? '' : v).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  // ---- LRC 解析 ----
  function parseLrc(text) {
    if (!text) return [];
    var raw = [];
    String(text).split(/\r?\n/).forEach(function (line) {
      var tags = line.match(/\[\d+:\d+(?:\.\d+)?\]/g);
      if (!tags) return;
      var content = line.replace(/\[.*?\]/g, '').trim();
      if (!content) return;
      tags.forEach(function (tag) {
        var mm = tag.match(/\[(\d+):(\d+)(?:\.(\d+))?\]/);
        if (!mm) return;
        var t = +mm[1] * 60000 + +mm[2] * 1000 + (mm[3] ? +mm[3] * 100 : 0);
        raw.push({ t: t, text: content });
      });
    });
    raw.sort(function (a, b) { return a.t - b.t; });

    function hasKana(s) { return /[ぁ-んァ-ンー]/.test(s); }
    // 简体中文翻译行：含汉字且不含日文假名（日文原文含假名，英文原文为拉丁字母）
    function isTrans(s) { return /[一-龥]/.test(s) && !hasKana(s); }
    function isMeta(s) {
      if (/^(词|曲|编|译|监|作词|作曲|编曲)[:：]/.test(s)) return true;
      if (/享有|著作权|翻译作品/.test(s)) return true;
      if (/\s-\s/.test(s)) return true; // 标题 - 歌手（含/不含括号假名注释）
      return false;
    }

    var lines = [];
    var used = new Array(raw.length).fill(false);
    for (var i = 0; i < raw.length; i++) {
      if (used[i]) continue;
      var r = raw[i];
      if (isMeta(r.text)) { used[i] = true; continue; }
      if (isTrans(r.text)) {
        // 纯中文行：作为独立句（纯中文歌，或孤立翻译行）
        lines.push({ t: r.t, text: r.text, trans: '' });
        used[i] = true;
        continue;
      }
      // 原文行：按行序相邻配对紧随其后的中文翻译（译句时间戳可能晚数秒到数十秒，不按时间窗口）
      var trans = '';
      for (var j = i + 1; j < raw.length; j++) {
        if (used[j]) continue;
        if (isTrans(raw[j].text)) { trans = raw[j].text; used[j] = true; break; }
        break; // 下一条为另一原文即停
      }
      lines.push({ t: r.t, text: r.text, trans: trans });
      used[i] = true;
    }
    return lines;
  }

  function indexAt(pos) {
    if (!lrcLines.length) return -1;
    var idx = 0;
    for (var i = 0; i < lrcLines.length; i++) {
      if (lrcLines[i].t <= pos) idx = i; else break;
    }
    return idx;
  }

  function buildLrcTrack() {
    if (!lrcTrack) return;
    lrcTrack.innerHTML = '';
    lrcItems = [];
    lrcLines.forEach(function (line) {
      var item = document.createElement('div');
      item.className = 'lrc-item';
      var t = document.createElement('div');
      t.className = 'it-text';
      t.textContent = line.text || '';
      item.appendChild(t);
      // 仅外文原文带中文翻译；纯中文歌（trans 为空）不挂翻译行
      if (line.trans) {
        var tr = document.createElement('div');
        tr.className = 'it-trans';
        tr.textContent = line.trans;
        item.appendChild(tr);
      }
      lrcTrack.appendChild(item);
      lrcItems.push(item);
    });
  }

  function renderLrc(pos) {
    if (!lrcTrack) return;
    var idx = indexAt(pos);
    if (idx === activeLrcIdx) return;
    activeLrcIdx = idx;
    var N = lrcItems.length;
    for (var i = 0; i < N; i++) {
      lrcItems[i].classList.toggle('active', i === idx);
      // 仅显示当前句与前后各一句，更远的句子隐藏，避免溢出压到进度条
      lrcItems[i].style.visibility = Math.abs(i - idx) <= 1 ? 'visible' : 'hidden';
    }
    // 每句高 92px；轨道上移使当前句居中于 332px 高容器（容器中心 166）
    var itemH = 92;
    var offset = -(idx * itemH + itemH / 2);
    lrcTrack.style.transform = 'translateY(' + offset + 'px)';
  }

  // ---- 曲目列表渲染 ----
  function render() {
    if (!list) return;
    if (!tracks.length) {
      list.innerHTML = '<div class="trow"><div class="tmeta"><div class="ttitle">暂无曲目</div><div class="tartist">从右上角菜单导入歌曲</div></div></div>';
      return;
    }
    list.innerHTML = tracks.map(function (t, i) {
      var cover = t.coverData || '';
      var coverAttr = cover ? 'src="' + cover + '"' : 'src="' + PLACEHOLDER_COVER + '"';
      var dur = t.duration ? fmt(t.duration) : (t.duration || '--:--');
      return '<div class="trow" data-row="' + i + '" data-id="' + t.id + '">' +
        '<div class="tcover"><img ' + coverAttr + ' alt=""></div>' +
        '<div class="tmeta"><div class="ttitle">' + escapeHtml(t.title) + '</div>' +
        '<div class="tartist">' + escapeHtml(t.artist) + '</div></div>' +
        '<div class="tdur">' + dur + '</div></div>';
    }).join('');
    bindRowDrag();
  }

  // ---- 拖拽排序：长按拉起 ghost 浮层 → 实时跟手换位（边缘自动慢滚）→ 松手提交持久化 ----
  var suppressClick = false;
  var dragState = null;

  function stopEdgeScroll() {
    if (dragState) {
      if (dragState.raf) { cancelAnimationFrame(dragState.raf); dragState.raf = null; }
      dragState.edgeDir = 0;
    }
  }

  function edgeScrollLoop() {
    if (!dragState) return;
    if (dragState.edgeDir !== 0) {
      list.scrollTop += dragState.edgeDir * 1.4;
      dragState.raf = requestAnimationFrame(edgeScrollLoop);
    } else {
      dragState.raf = null;
    }
  }

  function rowUnder(y) {
    var rows = dragState.rows;
    for (var i = 0; i < rows.length; i++) {
      var r = rows[i];
      if (r === dragState.row) continue;
      var z = r.getBoundingClientRect();
      if (y >= z.top && y <= z.bottom) {
        return { id: r.getAttribute('data-id'), before: y < z.top + z.height / 2, el: r };
      }
    }
    return null;
  }

  function bindRowDrag() {
    if (!list) return;
    var rows = list.querySelectorAll('.trow');
    Array.prototype.forEach.call(rows, function (row) {
      var id = row.getAttribute('data-id');
      var startY = 0;
      var ghost = null;
      var rafPending = false;
      var pendingY = 0;

      function buildGhost() {
        ghost = row.cloneNode(true);
        ghost.classList.remove('dragging', 'sel');
        ghost.classList.add('drag-ghost');
        var lr = list.getBoundingClientRect();
        var rr = row.getBoundingClientRect();
        ghost.style.width = rr.width + 'px';
        ghost.style.left = (rr.left - lr.left) + 'px';
        ghost.style.top = (rr.top - lr.top) + 'px';
        row.parentNode.insertBefore(ghost, row);
        row.style.visibility = 'hidden';
      }

      function teardown() {
        if (ghost && ghost.parentNode) ghost.parentNode.removeChild(ghost);
        ghost = null;
        row.style.visibility = '';
        stopEdgeScroll();
      }

      function frame() {
        rafPending = false;
        if (!dragState) return;
        var y = pendingY;
        var lr = list.getBoundingClientRect();
        // 边缘自动滚动
        var zone = 72;
        if (y - lr.top < zone) dragState.edgeDir = -1;
        else if (lr.bottom - y < zone) dragState.edgeDir = 1;
        else dragState.edgeDir = 0;
        if (!dragState.raf) dragState.raf = requestAnimationFrame(edgeScrollLoop);
        // ghost 居中实时跟随指针
        if (ghost) {
          var gh = ghost.offsetHeight;
          ghost.style.top = (y - lr.top - gh / 2) + 'px';
        }
        // 命中目标行，原行实时让位
        var over = rowUnder(y);
        if (over && over.id !== id) {
          if (over.before) list.insertBefore(row, over.el);
          else list.insertBefore(row, over.el.nextSibling);
          dragState.rows = Array.prototype.slice.call(list.querySelectorAll('.trow'));
        }
      }

      function arm() {
        if (!dragState) return;
        dragState.armed = true;
        buildGhost();
        // 判定为拖拽后才锁定列表滚动；此前交还原生上下滚动
        list.classList.add('drag-locked');
        try { row.setPointerCapture(dragState.pointerId); } catch (e) {}
      }

      function onMove(ev) {
        if (!dragState) return;
        if (!dragState.armed) {
          if (Math.abs(ev.clientY - startY) > 10) {
            clearTimeout(dragState.armTimer); dragState.armTimer = null;
          }
          return;
        }
        if (Math.abs(ev.clientY - startY) > 4) dragState.moved = true;
        ev.preventDefault();
        pendingY = ev.clientY;
        if (!rafPending) { rafPending = true; requestAnimationFrame(frame); }
      }

      function onUp() {
        if (!dragState) return;
        window.removeEventListener('pointermove', onMove);
        window.removeEventListener('pointerup', onUp);
        window.removeEventListener('pointercancel', onUp);
        teardown();
        if (dragState.armed && dragState.moved) {
          suppressClick = true;
          commitReorder();
        }
        dragState = null;
      }

      row.addEventListener('pointerdown', function (ev) {
        if (ev.pointerType === 'mouse' && ev.button !== 0) return;
        // 拖拽热区限定：只有按住封面图才进入拖拽；歌名/歌手/空白处不触发，放行单击与原生滚动
        if (!ev.target.closest('.tcover')) return;
        // 不阻断默认行为：未判定为拖拽前交还原生上下滚动；arm 后才锁滚动
        startY = ev.clientY; pendingY = ev.clientY;
        dragState = {
          row: row, id: id, armed: false, moved: false,
          pointerId: ev.pointerId,
          armTimer: null, raf: null, edgeDir: 0,
          rows: Array.prototype.slice.call(list.querySelectorAll('.trow'))
        };
        dragState.armTimer = setTimeout(arm, 180);
        window.addEventListener('pointermove', onMove);
        window.addEventListener('pointerup', onUp);
        window.addEventListener('pointercancel', onUp);
      });
    });
  }

  function commitReorder() {
    if (!list) return;
    var rows = list.querySelectorAll('.trow');
    var ids = Array.prototype.map.call(rows, function (r) { return r.getAttribute('data-id'); });
    var byId = {};
    tracks.forEach(function (t) { byId[String(t.id)] = t; });
    var next = [], seen = {};
    ids.forEach(function (id) {
      if (byId[id] && !seen[id]) { next.push(byId[id]); seen[id] = 1; }
    });
    tracks.forEach(function (t) { if (!seen[String(t.id)]) next.push(t); });
    tracks = next;
    if (!native) { render(); return; }
    Library.reorderTracks({ ids: ids }).then(function (res) {
      if (res && res.tracks) tracks = res.tracks;
      render();
      syncQueue(-1);
      if (current) showTrack(current);
    }).catch(function () {
      // 重排被拒：回滚到磁盘真实顺序，避免前端顺序与索引不一致
      loadLibrary();
    });
  }

  function showTrack(t, idx) {
    if (!t) return;
    current = t;
    if (typeof idx === 'number' && idx >= 0) {
      currentIdx = idx;
    } else {
      currentIdx = -1;
      for (var i = 0; i < tracks.length; i++) {
        if (String(tracks[i].id) === String(t.id)) { currentIdx = i; break; }
      }
    }
    if (stitle) stitle.textContent = t.title || '未知曲目';
    if (sartist) sartist.textContent = t.artist || '';
    lrcLines = parseLrc(t.lyricText || '');
    buildLrcTrack();
    activeLrcIdx = -999;
    renderLrc(0);
    // 列表选中态
    Array.prototype.forEach.call(list.querySelectorAll('.trow'), function (r) { r.classList.remove('sel'); });
    var row = list.querySelector('[data-row="' + currentIdx + '"]');
    if (row) row.classList.add('sel');
  }

  function updateState(s) {
    if (!s) return;
    var playing = !!s.playing;
    // 主键图标：切换 playing 类，由 CSS 做 morph 过渡与呼吸发光
    var playBtn = document.querySelector('[data-key="play"]');
    if (playBtn) playBtn.classList.toggle('playing', playing);
    // 循环模式：回填上次状态并同步按钮高亮（0 顺序 / 1 单曲循环）
    if (typeof s.repeatMode === 'number') repeatMode = s.repeatMode === 1 ? 1 : 0;
    var repeatBtn = document.querySelector('[data-key="repeat"]');
    if (repeatBtn) repeatBtn.classList.toggle('on', repeatMode === 1);
    // 进度：原生曲目尚未就绪（时长/位置都为 0）时不写 00:00，避免启动时进度闪一下
    var pos = s.position || 0;
    var dur = s.duration || 0;
    if (dur > 0 || pos > 0) {
      if (tcur) tcur.textContent = fmt(pos);
      if (tdur) tdur.textContent = fmt(dur);
      var ratio = dur > 0 ? Math.min(100, (pos / dur) * 100) : 0;
      if (pfill) pfill.style.width = ratio + '%';
      if (phead) phead.style.left = ratio + '%';
      renderLrc(pos);
    }
  }

  // ---- 原生调用 ----
  function syncQueue(idx) {
    if (!native) return;
    Player.setQueue({ tracks: tracks, index: idx }).catch(function (e) { console.warn('setQueue failed', e); });
  }

  function updateStats() {
    if (!native) return;
    Library.stats().then(function (st) {
      var el = document.getElementById('libStats');
      if (!el) return;
      var count = (st && st.count) || 0;
      var mb = ((st && st.bytes) || 0) / 1048576;
      el.textContent = '曲目 ' + count + ' 首 · 占用空间 ' + (mb < 0.1 ? 0 : Math.round(mb * 10) / 10) + ' MB';
    }).catch(function () {});
  }

  // 内容就位后撤掉启动黑罩，平滑淡入；不依赖 rAF，避免 WebView 帧回调异常时黑罩残留
  function reveal() {
    var mask = document.getElementById('bootMask');
    if (!mask) return;
    mask.classList.add('hide');
    setTimeout(function () { if (mask.parentNode) mask.parentNode.removeChild(mask); }, 900);
  }

  async function loadLibrary() {
    if (!native) { reveal(); return; }
    try {
      // 曲库与会话状态并行拉取，避免串行往返拉长启动；就位后一次性渲染回填
      var libP = Library.getLibrary();
      var stateP = Player.getState();
      var res = await libP;
      var st = await stateP;
      tracks = (res && res.tracks) || [];
      render();
      applyRecovered(st);
      // 命令式往返已成功、bridge 握手完成，此时再登记事件监听，避免早期注册被吞
      registerEvents();
      updateStats();
      reveal();
    } catch (e) { console.warn('getLibrary failed', e); reveal(); }
  }

  // 启动回填：把服务重建时恢复的上次曲目在全量列表里定位回来，同步完整队列；保留进度/播放态
  function applyRecovered(st) {
    if (!native) return;
    if (st && st.track) {
      var recovered = st.track;
      // 只推完整队列、不切歌；原生对齐到恢复曲目并保留保存的进度/播放态
      Player.setQueue({ tracks: tracks, index: -1 });
      var idx = -1;
      for (var i = 0; i < tracks.length; i++) {
        if (String(tracks[i].id) === String(recovered.id)) { idx = i; break; }
      }
      if (idx < 0) idx = (typeof st.index === 'number' && st.index >= 0) ? st.index : 0;
      showTrack(recovered, idx);
      lastTrackId = recovered.id != null ? recovered.id : lastTrackId;
      updateState(st);
    } else {
      syncQueue(-1);
    }
  }

  // ---- 多曲库：列表 / 切换 / 新建 ----

  async function refreshLibraries() {
    if (!native) return;
    try {
      var res = await Library.listLibraries();
      var cur = res.currentId || '';
      var libs = res.libraries || [];
      var box = document.getElementById('libraryList');
      if (!box) return;
      if (!libs.length) { box.innerHTML = '<div class="m-info">暂无曲库，点击 + 新建</div>'; return; }
      box.innerHTML = libs.map(function (l) {
        var active = l.id === cur;
        return '<div class="m-row" data-lib-id="' + l.id + '">' +
          '<div><div class="m-label">' + escapeHtml(l.name) + (active ? ' · 当前' : '') + '</div>' +
          '<div class="m-sub">' + (l.count || 0) + ' 首</div></div>' +
          '<button class="m-btn" data-action="switchLib" data-lib-id="' + l.id + '">' + (active ? '使用中' : '切换') + '</button>' +
        '</div>';
      }).join('');
    } catch (e) { console.warn('listLibraries failed', e); }
  }

  async function switchLib(id) {
    if (!native || !id) return;
    try {
      await Library.switchLibrary({ id: id });
      await loadLibrary();
      refreshLibraries();
    } catch (e) { console.warn('switchLibrary failed', e); }
  }

  async function createLib() {
    if (!native) { flash('createLib'); return; }
    var input = document.getElementById('newLibraryName');
    var name = input ? input.value.trim() : '';
    if (!name) { flash('createLib'); return; }
    try {
      await Library.createLibrary({ name: name });
      if (window.closeModal) window.closeModal();
      await loadLibrary();
    } catch (e) { console.warn('createLibrary failed', e); }
  }

  function playTrack(t, idx) {
    if (!native || !t) return;
    if (idx == null) idx = tracks.indexOf(t);
    Player.setQueue({ tracks: tracks, index: idx }).then(function () { showTrack(t); }).catch(function (e) { console.warn('playTrack failed', e); });
  }

  // 命令式轮询兜底：事件通道在部分 ROM 上注册不可靠，定时拉原生状态驱动进度/按键/歌词/切歌刷新
  async function pollState() {
    if (!native) return;
    try {
      var st = await Player.getState();
      if (!st) return;
      updateState(st);
      var tid = st.track ? st.track.id : null;
      if (tid != null && String(tid) !== String(lastTrackId)) {
        lastTrackId = tid;
        showTrack(st.track);
      }
    } catch (e) { /* 忽略单次拉取失败，下一轮继续 */ }
  }

  function startPolling() {
    if (pollTimer != null) return;
    pollState();
    pollTimer = setInterval(pollState, 500);
  }

  function stopPolling() {
    if (pollTimer != null) { clearInterval(pollTimer); pollTimer = null; }
  }

  // ---- 事件订阅（可重入：先清旧监听再登记，避免长会话叠加；在 bridge 握手完成后调用最稳妥）----
  async function registerEvents() {
    if (!native) return;
    try { await Player.removeAllListeners(); } catch (e) { /* 无旧监听时忽略 */ }
    Player.addListener('onState', updateState);
    Player.addListener('onTrack', function (e) {
      if (!e || !e.track) return;
      // 同一首歌的重复回调（启动回填/进度刷新）不重置歌词与选中态，仅真正切歌时才刷新
      if (current && String(current.id) === String(e.track.id)) return;
      showTrack(e.track);
    });
    Player.addListener('onEnded', function () { updateState({ playing: false, position: 0, duration: 0 }); });
  }

  // ---- 轻提示：导入/挂载类操作的可见反馈（原先失败只进 console，界面毫无反应）----
  function toast(msg) {
    var el = document.getElementById('__toast');
    if (!el) {
      el = document.createElement('div');
      el.id = '__toast';
      el.style.cssText = 'position:fixed;left:50%;bottom:18%;transform:translateX(-50%);' +
        'max-width:760px;text-align:center;background:rgba(8,12,20,.92);color:#eaf6ff;' +
        'font-size:26px;line-height:1.35;padding:16px 28px;border-radius:20px;' +
        'box-shadow:0 8px 30px rgba(0,0,0,.45);z-index:99999;pointer-events:none;' +
        'opacity:0;transition:opacity .22s ease;';
      document.body.appendChild(el);
    }
    el.textContent = msg;
    el.style.opacity = '1';
    clearTimeout(el.__t);
    el.__t = setTimeout(function () { el.style.opacity = '0'; }, 1900);
  }
  // 原生 reject 的 message 常带 "xxx: 原因"，取冒号后更易懂
  function humanErr(e, fallback) {
    var m = (e && (e.message || e.errorMessage)) || '';
    if (!m) return fallback;
    var k = m.indexOf(':');
    return k >= 0 && k < m.length - 1 ? m.slice(k + 1).trim() : m;
  }

  // ---- 弹层动作 ----
  async function doAction(action, el) {
    if (action === 'cancel') { if (window.closeModal) window.closeModal(); return; }
    if (action === 'openNotifSettings') { if (native) Player.openNotificationSettings().catch(function () {}); return; }
    if (action === 'switchLib') { switchLib(el && el.dataset.libId); return; }
    if (action === 'createLib') { createLib(); return; }
    if (!native) { flash(action); return; }
    switch (action) {
      case 'pickAudio':
        try {
          var t = await Library.pickAudio();
          if (t) { tracks.push(t); render(); playTrack(t, tracks.length - 1); updateStats(); toast('已导入：' + (t.title || '曲目')); }
        } catch (e) { console.warn('pickAudio failed', e); toast(humanErr(e, '音频导入失败')); }
        break;
      case 'pickCover':
        if (!current) { toast('请先在列表中选一首歌'); return; }
        try {
          var updated = await Library.pickCover({ id: current.id });
          if (updated) {
            var i = tracks.indexOf(current);
            if (i < 0) { for (var i2 = 0; i2 < tracks.length; i2++) { if (String(tracks[i2].id) === String(updated.id)) { i = i2; break; } } }
            if (i >= 0) tracks[i] = updated;
            current = updated; render(); showTrack(updated);
            toast('封面已更新');
          }
        } catch (e) { console.warn('pickCover failed', e); toast(humanErr(e, '封面设置失败')); }
        break;
      case 'pickLrc':
        if (!current) { toast('请先在列表中选一首歌'); return; }
        try {
          var up = await Library.pickLrc({ id: current.id });
          if (up) {
            var j = tracks.indexOf(current);
            if (j < 0) { for (var j2 = 0; j2 < tracks.length; j2++) { if (String(tracks[j2].id) === String(up.id)) { j = j2; break; } } }
            if (j >= 0) tracks[j] = up;
            current = up; render(); showTrack(up);
            toast(up.lyricText ? '歌词已更新' : '歌词已选择，但内容为空');
          }
        } catch (e) { console.warn('pickLrc failed', e); toast(humanErr(e, '歌词设置失败')); }
        break;
      case 'pickFolder':
        try {
          var res = await Library.pickFolder();
          if (res && res.tracks && res.tracks.length) {
            res.tracks.forEach(function (t) { tracks.push(t); });
            render(); syncQueue(-1); updateStats();
            toast('已导入 ' + res.tracks.length + ' 首');
          }
        } catch (e) { console.warn('pickFolder failed', e); toast(humanErr(e, '文件夹导入失败')); }
        break;
      case 'validate':
        try {
          await Library.validate();
        } catch (e) { console.warn('validate failed', e); }
        break;
      default:
        flash(action);
    }
  }

  function flash(action) {
    var el = document.querySelector('[data-action="' + action + '"]');
    if (!el) return;
    el.classList.add('flash');
    setTimeout(function () { el.classList.remove('flash'); }, 300);
  }

  // ---- 全局点击委托（接管线框占位交互）----
  function onDocumentClick(e) {
    var keyEl = e.target.closest('[data-key]');
    if (keyEl) {
      var k = keyEl.dataset.key;
      if (k === 'play') { if (native) Player.togglePlay(); }
      else if (k === 'prev') { if (native) Player.prev(); }
      else if (k === 'next') { if (native) Player.next(); }
      else if (k === 'repeat') {
        repeatMode = repeatMode === 0 ? 1 : 0;
        keyEl.classList.toggle('on', repeatMode === 1);
        if (native) Player.setRepeat({ mode: repeatMode });
      } else if (k === 'spatial') {
        keyEl.classList.toggle('on');
      }
      return;
    }
    var row = e.target.closest('[data-row]');
    if (row) {
      if (suppressClick) { suppressClick = false; return; }
      var i = parseInt(row.dataset.row, 10);
      if (!isNaN(i) && tracks[i]) playTrack(tracks[i], i);
      return;
    }
    var act = e.target.closest('[data-action]');
    if (act) { doAction(act.dataset.action, act); }
  }

  // ---- 进度条点击跳转 ----
  function bindSeek() {
    var track = $('.ptrack');
    if (!track) return;
    track.addEventListener('click', function (e) {
      if (!native || !current) return;
      var rect = track.getBoundingClientRect();
      var ratio = Math.min(1, Math.max(0, (e.clientX - rect.left) / rect.width));
      Player.getState().then(function (st) {
        var dur = (st && st.duration) || 0;
        if (dur > 0) Player.seekTo({ position: Math.round(ratio * dur) });
      }).catch(function () {});
    });
  }

  // ---- 通知权限检查：已授权则移除提示条，被拒则补提示条 ----
  function refreshNotificationPermission() {
    if (!native || !Player.getNotificationPermission) return;
    Player.getNotificationPermission().then(function (st) {
      var bar = document.getElementById('notifBanner');
      if (st && st.granted) {
        if (bar) bar.remove();
        return;
      }
      if (!bar) showNotifBanner(st && st.neverAskAgain);
    }).catch(function () {});
  }

  function showNotifBanner(neverAskAgain) {
    if (document.getElementById('notifBanner')) return;
    var bar = document.createElement('div');
    bar.id = 'notifBanner';
    bar.style.cssText = 'position:fixed;left:24px;right:24px;bottom:120px;z-index:20;background:rgba(18,28,46,.95);border:1px solid rgba(255,255,255,.15);border-radius:24px;padding:24px 26px;display:flex;align-items:center;gap:18px;box-shadow:0 16px 40px rgba(0,0,0,.45);';
    var msg = document.createElement('div');
    msg.style.cssText = 'flex:1;color:#fff;font-size:26px;line-height:1.4;';
    msg.textContent = neverAskAgain
      ? '通知未开启，状态栏将不显示播放卡片，请在设置中允许通知。'
      : '通知权限尚未开启，开启后状态栏将显示播放卡片。';
    var btn = document.createElement('button');
    btn.dataset.action = 'openNotifSettings';
    btn.textContent = neverAskAgain ? '去开启' : '允许';
    btn.style.cssText = 'flex:none;background:#5b8def;color:#fff;border:none;border-radius:18px;padding:16px 26px;font-size:26px;';
    bar.appendChild(msg);
    bar.appendChild(btn);
    document.body.appendChild(bar);
  }

  // ---- 启动 ----
  function init() {
    loadLibrary();
    refreshNotificationPermission();
    bindSeek();
    startPolling();
    // 从系统通知设置返回 App 后复查权限：已授权则自动收起提示条
    document.addEventListener('visibilitychange', function () {
      if (!document.hidden) refreshNotificationPermission();
    });
    // 兜底：bridge 握手后再补登记一次，防止早期事件注册脱落；removeAllListeners 先清，不会叠加
    setTimeout(function () { registerEvents(); }, 1600);
    document.addEventListener('click', onDocumentClick);
    // 禁止长按选中文字/弹出复制菜单（输入框除外）
    document.addEventListener('selectstart', function (e) {
      if (!e.target.closest('.m-input')) e.preventDefault();
    });
    // 超时兜底：主流程异常时黑罩也必须撤掉，避免卡在黑屏
    setTimeout(reveal, 2500);
  }

  // 面板打开钩子：更换曲库时刷新库列表
  window.onPanelOpen = function (key) {
    if (key === 'library') refreshLibraries();
  };

  // 供原生返回前台（onResume）主动调用：复查通知权限并收起/补齐提示条
  window.refreshNotificationPermission = refreshNotificationPermission;

  // 音效开关：混响接原生；3D 环绕标准 API 无空间化能力，保留开关外观不接原生
  window.onEffectToggle = function (effect, on) {
    if (!native) return;
    if (effect === 'reverb') {
      Player.setReverb({ on: !!on }).catch(function () {});
    }
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
