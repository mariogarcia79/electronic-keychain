// Admin panel. Everything is rendered with textContent: no data is ever interpreted as HTML. (UI text is Spanish.)
(function () {
  'use strict';
  var csrf = '';
  var $ = function (id) { return document.getElementById(id); };

  function el(tag, attrs, children) {
    var e = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === 'text') e.textContent = attrs[k];
      else if (k === 'cls') e.className = attrs[k];
      else if (k === 'onclick') e.addEventListener('click', attrs[k]);
      else e.setAttribute(k, attrs[k]);
    });
    (children || []).forEach(function (c) { if (c) e.appendChild(c); });
    return e;
  }

  function when(ms) { return ms ? new Date(ms).toLocaleString('es-ES', { dateStyle: 'short', timeStyle: 'short' }) : '—'; }
  function size(n) { return n < 1024 ? n + ' B' : n < 1048576 ? (n / 1024).toFixed(1) + ' KB' : (n / 1048576).toFixed(1) + ' MB'; }

  var MESSAGES = {
    UNAUTHORIZED: 'Contraseña o código incorrectos', RATE_LIMITED: 'Demasiados intentos. Espera unos minutos.',
    FORBIDDEN: 'No permitido', CONFLICT: 'No se puede hacer en el estado actual', BAD_REQUEST: 'Datos no válidos',
    TOO_LARGE: 'Archivo demasiado grande', QUOTA: 'Sin espacio en el servidor', NOT_FOUND: 'Ya no existe',
  };

  function api(method, path, body, headers) {
    var h = Object.assign({ 'X-CSRF-Token': csrf }, headers || {});
    var opts = { method: method, headers: h, credentials: 'same-origin', cache: 'no-store' };
    if (body !== undefined) {
      if (body instanceof ArrayBuffer) { opts.body = body; h['Content-Type'] = 'application/octet-stream'; }
      else { opts.body = JSON.stringify(body); h['Content-Type'] = 'application/json'; }
    }
    return fetch('/admin/api' + path, opts).then(function (r) {
      if (r.status === 401 && path !== '/login') { showLogin(); throw new Error('UNAUTHORIZED'); }
      if (r.status === 204) return null;
      return r.json().then(function (j) {
        if (!r.ok) throw new Error((j && j.error) || 'ERROR');
        return j;
      });
    });
  }

  function toast(msg, bad) {
    var t = $('toast');
    t.textContent = msg;
    t.className = 'toast' + (bad ? ' bad' : '');
    t.hidden = false;
    clearTimeout(toast.timer);
    toast.timer = setTimeout(function () { t.hidden = true; }, 4000);
  }
  function failed(e) { if (e.message !== 'UNAUTHORIZED') toast(MESSAGES[e.message] || 'Error: ' + e.message, true); }

  function showLogin() { $('app').hidden = true; $('login').hidden = false; $('password').focus(); }
  function showApp() { $('login').hidden = true; $('app').hidden = false; refresh(); }

  $('login-form').addEventListener('submit', function (ev) {
    ev.preventDefault();
    $('login-error').hidden = true;
    api('POST', '/login', { password: $('password').value, totp: $('totp').value.trim() }).then(function (r) {
      csrf = r.csrf;
      $('password').value = ''; $('totp').value = '';
      showApp();
    }).catch(function (e) {
      $('login-error').textContent = MESSAGES[e.message] || 'No se pudo entrar';
      $('login-error').hidden = false;
      $('totp').value = '';
    });
  });

  $('logout').addEventListener('click', function () {
    api('POST', '/logout').finally(function () { csrf = ''; showLogin(); });
  });

  // --- Tabs ------------------------------------------------------------------------------------------
  var current = 'users';
  $('tabs').addEventListener('click', function (ev) {
    var b = ev.target.closest('button[data-tab]');
    if (!b) return;
    current = b.getAttribute('data-tab');
    document.querySelectorAll('#tabs button').forEach(function (x) { x.classList.toggle('active', x === b); });
    document.querySelectorAll('[data-panel]').forEach(function (p) { p.hidden = p.getAttribute('data-panel') !== current; });
    refresh();
  });

  function act(label, cls, fn, ask) {
    return el('button', { text: label, cls: 'small ' + (cls || ''), type: 'button', onclick: function () {
      if (ask && !window.confirm(ask)) return;
      fn().then(function () { toast('Hecho'); refresh(); }).catch(failed);
    } });
  }

  function key(label, value) {
    return el('details', { cls: 'key' }, [el('summary', { text: label }), el('code', { text: value })]);
  }

  function renderUsers(list) {
    var box = $('users');
    box.replaceChildren();
    var pending = list.filter(function (u) { return u.status === 'pending'; }).length;
    $('pending-badge').textContent = pending;
    $('pending-badge').hidden = !pending;
    if (!list.length) box.appendChild(el('p', { cls: 'hint', text: 'Todavía no hay cuentas.' }));
    list.sort(function (a, b) { return (a.status === 'pending' ? 0 : 1) - (b.status === 'pending' ? 0 : 1) || b.createdAt - a.createdAt; });
    list.forEach(function (u) {
      var id = encodeURIComponent(u.id);
      var badge = u.recoveryOf ? 'recuperación de ' + u.recoveryOf.name : { pending: 'pendiente', active: 'activa', disabled: 'desactivada' }[u.status];
      var actions = [];
      if (u.status === 'pending') {
        actions.push(act(u.recoveryOf ? 'Aprobar cambio de móvil' : 'Aprobar', 'primary', function () { return api('POST', '/users/' + id + '/approve'); },
          u.recoveryOf ? 'La cuenta de ' + u.recoveryOf.name + ' pasará a este móvil. Se cerrarán sus sesiones y tendrá que volver a enlazar con su pareja. ¿Seguro?' : null));
        actions.push(act('Rechazar', 'danger', function () { return api('POST', '/users/' + id + '/reject'); }, '¿Rechazar esta solicitud?'));
      } else {
        actions.push(act('Cerrar sesiones', '', function () { return api('POST', '/users/' + id + '/revoke-sessions'); }));
        actions.push(u.status === 'active'
          ? act('Desactivar', '', function () { return api('POST', '/users/' + id + '/disable'); }, '¿Desactivar a ' + u.name + '?')
          : act('Activar', '', function () { return api('POST', '/users/' + id + '/enable'); }));
        actions.push(act('Borrar', 'danger', function () { return api('DELETE', '/users/' + id); }, 'Se borrará la cuenta de ' + u.name + ' y su pareja. ¿Seguro?'));
      }
      box.appendChild(el('article', { cls: 'card item ' + u.status }, [
        el('div', { cls: 'row' }, [el('h3', { text: u.name }), el('span', { cls: 'pill ' + u.status, text: badge })]),
        el('p', { cls: 'mono', text: 'Huella ' + u.fingerprint }),
        el('p', { cls: 'meta', text: 'Alta ' + when(u.createdAt) + ' · visto ' + when(u.lastSeenAt) + ' · ' + u.sessions + ' sesiones' +
          (u.partner ? ' · pareja: ' + u.partner.name : '') }),
        key('Clave de firma', u.signPub), key('Clave de pareja (ECDH)', u.dhPub),
        el('div', { cls: 'actions' }, actions),
      ]));
    });
  }

  function renderCouples(list) {
    var box = $('couples');
    box.replaceChildren();
    if (!list.length) box.appendChild(el('p', { cls: 'hint', text: 'No hay parejas.' }));
    list.forEach(function (c) {
      box.appendChild(el('article', { cls: 'card item' }, [
        el('div', { cls: 'row' }, [el('h3', { text: c.inviter.name + ' ♥ ' + c.invitee.name }),
          el('span', { cls: 'pill ' + (c.active ? 'active' : 'pending'), text: c.active ? 'confirmada' : 'sin confirmar' })]),
        el('p', { cls: 'meta', text: 'Desde ' + when(c.createdAt) + ' · regalos en el servidor: ' + c.pendingGifts }),
        el('div', { cls: 'actions' }, [act('Deshacer', 'danger', function () { return api('DELETE', '/couples/' + encodeURIComponent(c.id)); },
          'Tendrán que volver a enlazarse. ¿Seguro?')]),
      ]));
    });
  }

  function renderReleases(list) {
    var box = $('releases');
    box.replaceChildren();
    if (!list.length) box.appendChild(el('p', { cls: 'hint', text: 'Nada publicado todavía.' }));
    list.forEach(function (r) {
      box.appendChild(el('article', { cls: 'card item' }, [
        el('div', { cls: 'row' }, [el('h3', { text: (r.kind === 'app' ? 'App ' : 'Firmware ') + r.version }), el('span', { cls: 'pill', text: String(r.versionCode) })]),
        el('p', { cls: 'meta', text: r.file + ' · ' + size(r.size) + ' · ' + when(r.publishedAt) }),
        el('p', { cls: 'mono', text: 'SHA-256 ' + r.sha256 }),
        el('div', { cls: 'actions' }, [act('Retirar', 'danger', function () {
          return api('DELETE', '/releases/' + r.kind + '/' + r.versionCode);
        }, '¿Retirar esta publicación? Quien no la haya descargado ya no la recibirá.')]),
      ]));
    });
  }

  function renderSessions(r) {
    var box = $('sessions');
    box.replaceChildren();
    r.sessions.forEach(function (s) {
      var mine = s.id === r.current;
      box.appendChild(el('article', { cls: 'card item' }, [
        el('div', { cls: 'row' }, [el('h3', { text: s.ip }), mine ? el('span', { cls: 'pill active', text: 'esta' }) : null]),
        el('p', { cls: 'meta', text: 'Entró ' + when(s.createdAt) + ' · último uso ' + when(s.lastUsedAt) + ' · caduca ' + when(s.expiresAt) }),
        mine ? null : el('div', { cls: 'actions' }, [act('Cerrar', 'danger', function () { return api('DELETE', '/sessions/' + encodeURIComponent(s.id)); })]),
      ]));
    });
  }

  function renderAudit(list) {
    var box = $('audit');
    box.replaceChildren();
    list.forEach(function (e) {
      box.appendChild(el('div', { cls: 'line' }, [
        el('time', { text: when(e.at) }), el('b', { text: e.action }),
        el('span', { text: [e.actor, e.target, e.detail].filter(Boolean).join(' · ') }),
      ]));
    });
  }

  function renderStats(s) {
    var box = $('stats');
    box.replaceChildren(
      el('div', {}, [el('b', { text: String(s.users) }), el('span', { text: 'cuentas' })]),
      el('div', {}, [el('b', { text: String(s.pending) }), el('span', { text: 'pendientes' })]),
      el('div', {}, [el('b', { text: String(s.couples) }), el('span', { text: 'parejas' })]),
      el('div', {}, [el('b', { text: size(s.storageBytes) }), el('span', { text: 'de ' + size(s.storageMaxBytes) })])
    );
  }

  function refresh() {
    api('GET', '/stats').then(renderStats).catch(failed);
    api('GET', '/users').then(function (r) { renderUsers(r.users); fillGiftUsers(r.users); }).catch(failed);
    if (current === 'couples') api('GET', '/couples').then(function (r) { renderCouples(r.couples); }).catch(failed);
    if (current === 'releases') api('GET', '/releases').then(function (r) { renderReleases(r.releases); }).catch(failed);
    if (current === 'sessions') api('GET', '/sessions').then(renderSessions).catch(failed);
    if (current === 'audit') api('GET', '/audit?limit=200').then(function (r) { renderAudit(r.entries); }).catch(failed);
  }

  // --- Test gift --------------------------------------------------------------------------------------
  var giftKind = 'image', giftBits = null, giftImage = null;
  var GM = window.GiftMaker;

  function fillGiftUsers(list) {
    var sel = $('gift-to'), keep = sel.value;
    sel.replaceChildren();
    list.filter(function (u) { return u.status === 'active'; }).forEach(function (u) {
      sel.appendChild(el('option', { value: u.id, text: u.name + (u.partner ? ' (pareja de ' + u.partner.name + ')' : '') }));
    });
    if (keep) sel.value = keep;
  }

  function grayFromCanvas(c) {
    var d = c.getContext('2d').getImageData(0, 0, GM.W, GM.H).data, g = new Float32Array(GM.W * GM.H);
    for (var i = 0; i < g.length; i++) g[i] = (0.299 * d[i * 4] + 0.587 * d[i * 4 + 1] + 0.114 * d[i * 4 + 2]) / 255;
    return g;
  }

  function renderGift() {
    var work = document.createElement('canvas');
    work.width = GM.W; work.height = GM.H;
    var ctx = work.getContext('2d');
    ctx.fillStyle = '#000'; ctx.fillRect(0, 0, GM.W, GM.H);
    if (giftKind === 'image') {
      if (!giftImage) { giftBits = null; drawPreview(); return; }
      var s = Math.min(GM.W / giftImage.width, GM.H / giftImage.height);
      var w = giftImage.width * s, h = giftImage.height * s;
      ctx.drawImage(giftImage, (GM.W - w) / 2, (GM.H - h) / 2, w, h);
    } else {
      var text = $('gift-text').value.trim();
      if (!text) { giftBits = null; drawPreview(); return; }
      var size = Number($('gift-size').value);
      ctx.fillStyle = '#fff'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
      ctx.font = 'bold ' + size + 'px sans-serif';
      var words = text.split(/\s+/), lines = [], line = '';
      words.forEach(function (wd) {
        var t = line ? line + ' ' + wd : wd;
        if (ctx.measureText(t).width > GM.W - 4 && line) { lines.push(line); line = wd; } else line = t;
      });
      if (line) lines.push(line);
      var lh = size * 1.1, top = GM.H / 2 - (lines.length - 1) * lh / 2;
      lines.forEach(function (l, i) { ctx.fillText(l, GM.W / 2, top + i * lh, GM.W - 2); });
    }
    var dither = giftKind === 'image' && $('gift-dither').checked;
    giftBits = GM.toMono(grayFromCanvas(work), dither ? 'dither' : 'threshold', $('gift-invert').checked);
    drawPreview();
  }

  function drawPreview() {
    var ctx = $('gift-preview').getContext('2d'), img = ctx.createImageData(GM.W, GM.H);
    for (var y = 0; y < GM.H; y++) for (var x = 0; x < GM.W; x++) {
      var on = giftBits && (giftBits[y * 16 + (x >> 3)] & (0x80 >> (x & 7))), i = (y * GM.W + x) * 4;
      img.data[i] = on ? 120 : 0; img.data[i + 1] = on ? 200 : 0; img.data[i + 2] = on ? 255 : 0; img.data[i + 3] = 255;
    }
    ctx.putImageData(img, 0, 0);
  }

  $('gift-kind').addEventListener('click', function (ev) {
    var b = ev.target.closest('button[data-kind]');
    if (!b) return;
    giftKind = b.getAttribute('data-kind');
    document.querySelectorAll('#gift-kind button').forEach(function (x) { x.classList.toggle('active', x === b); });
    $('gift-image-box').hidden = giftKind !== 'image';
    $('gift-text-box').hidden = giftKind !== 'text';
    renderGift();
  });
  $('gift-image').addEventListener('change', function () {
    var f = $('gift-image').files[0];
    if (!f) { giftImage = null; renderGift(); return; }
    createImageBitmap(f).then(function (bmp) { giftImage = bmp; renderGift(); }).catch(function () { toast('No se puede leer la imagen', true); });
  });
  ['gift-text', 'gift-size', 'gift-dither', 'gift-invert'].forEach(function (id) { $(id).addEventListener('input', renderGift); });

  function pemToDer(pem) {
    var b64 = pem.replace(/-----(BEGIN|END) PRIVATE KEY-----/g, '').replace(/\s+/g, '');
    var bin = atob(b64), out = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }
  function hex(buf) { return Array.from(new Uint8Array(buf)).map(function (b) { return b.toString(16).padStart(2, '0'); }).join(''); }

  $('gift-form').addEventListener('submit', function (ev) {
    ev.preventDefault();
    var to = $('gift-to').value, keyFile = $('gift-key').files[0];
    if (!to || !giftBits || !keyFile) { toast('Elige destinatario, contenido y clave', true); return; }
    var name = giftKind === 'text' ? $('gift-text').value.trim().slice(0, 20) : 'Regalo';
    var content = GM.encodeStatic(name, giftBits), giftId = GM.randomId(), subtle = window.crypto.subtle;
    keyFile.text().then(function (pem) {
      return subtle.importKey('pkcs8', pemToDer(pem), { name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign']);
    }).then(function (key) {
      return subtle.digest('SHA-256', content).then(function (h) {
        var msg = new TextEncoder().encode(GM.adminGiftMessage(giftId, to, hex(h)));
        return subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, key, msg);
      });
    }).then(function (sig) {
      var env = GM.buildEnvelope(GM.p1363ToDer(new Uint8Array(sig)), content);
      return api('POST', '/users/' + encodeURIComponent(to) + '/gifts', env.buffer.slice(env.byteOffset, env.byteOffset + env.byteLength), { 'X-Gift-Id': giftId });
    }).then(function () {
      toast('Regalo enviado. Llegará en la próxima consulta de su app (15 min como mucho).');
    }).catch(function (e) {
      if (e && e.name === 'DataError') toast('Esa no es la clave de publicación (PEM PKCS#8)', true);
      else failed(e);
    });
  });

  $('release-form').addEventListener('submit', function (ev) {
    ev.preventDefault();
    var file = $('release-file').files[0], sig = $('release-json').files[0];
    if (!file || !sig) return;
    Promise.all([file.arrayBuffer(), sig.text()]).then(function (v) {
      var bytes = new TextEncoder().encode(v[1]);
      var bin = '';
      bytes.forEach(function (b) { bin += String.fromCharCode(b); });
      return api('PUT', '/releases', v[0], { 'X-Release': btoa(bin) });
    }).then(function (r) {
      toast('Publicado ' + r.kind + ' ' + r.version + '. Se ha avisado a todos.');
      $('release-form').reset();
      refresh();
    }).catch(failed);
  });

  // On load: is there a session?
  fetch('/admin/api/session', { credentials: 'same-origin', cache: 'no-store' }).then(function (r) {
    if (!r.ok) return showLogin();
    return r.json().then(function (j) { csrf = j.csrf; showApp(); });
  }).catch(showLogin);
  setInterval(function () { if (!$('app').hidden && document.visibilityState === 'visible') refresh(); }, 60000);
})();
