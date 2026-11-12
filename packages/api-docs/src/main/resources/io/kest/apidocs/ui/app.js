/* Kest API docs: a single-file, dependency-free reference site and sandbox. */
(function () {
  'use strict';

  var BASE = document.body.dataset.base;
  var root = document.getElementById('app');

  // ---------- small helpers ----------
  var store = {
    get: function (k) { try { return localStorage.getItem(k); } catch (e) { return null; } },
    set: function (k, v) { try { localStorage.setItem(k, v); } catch (e) { /* private mode */ } }
  };

  /** h('div', {class: 'x', onclick: fn}, child, 'text', [more]) */
  function h(tag, attrs) {
    var node = document.createElement(tag);
    for (var k in (attrs || {})) {
      var v = attrs[k];
      if (v == null || v === false) continue;
      if (k === 'class') node.className = v;
      else if (k.slice(0, 2) === 'on') node.addEventListener(k.slice(2), v);
      else if (k === 'html') node.innerHTML = v;
      else if (k === 'value') node.value = v;
      else node.setAttribute(k, v === true ? '' : v);
    }
    for (var i = 2; i < arguments.length; i++) add(node, arguments[i]);
    return node;
  }
  function add(node, c) {
    if (c == null || c === false) return;
    if (Array.isArray(c)) { c.forEach(function (x) { add(node, x); }); return; }
    node.appendChild(typeof c === 'string' || typeof c === 'number' ? document.createTextNode(String(c)) : c);
  }
  function esc(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  function toast(msg) {
    var t = h('div', { class: 'toast', role: 'status' }, msg);
    document.body.appendChild(t);
    setTimeout(function () { t.remove(); }, 1600);
  }
  function copy(text) {
    var done = function () { toast('Copied'); };
    if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(text).then(done, fallback);
    else fallback();
    function fallback() {
      var ta = h('textarea', { style: 'position:fixed;opacity:0' }); ta.value = text; document.body.appendChild(ta); ta.select();
      try { document.execCommand('copy'); done(); } catch (e) { toast('Copy failed'); } ta.remove();
    }
  }

  // ---------- state ----------
  var spec = null, ops = [], opById = {}, schemas = {};
  var state = {
    token: store.get('kest.docs.token') || '',
    server: store.get('kest.docs.server') || location.origin,
    forms: {},        // per-operation sandbox input, kept while you browse
    results: {}       // per-operation last response
  };
  var els = {};

  // ---------- markdown (small, safe: everything is escaped first) ----------
  function inline(s) {
    s = esc(s);
    s = s.replace(/`([^`]+)`/g, '<code>$1</code>');
    s = s.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
    s = s.replace(/(^|[^*])\*([^*\s][^*]*)\*/g, '$1<em>$2</em>');
    s = s.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, function (m, text, url) {
      return /^(https?:|#|\/)/.test(url) ? '<a href="' + url + '">' + text + '</a>' : text;
    });
    return s;
  }
  function markdown(src) {
    var lines = String(src || '').replace(/\r/g, '').split('\n'), out = [], i = 0;
    function isTableSep(l) { return /^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$/.test(l || ''); }
    function cells(l) { return l.trim().replace(/^\||\|$/g, '').split('|').map(function (c) { return c.trim(); }); }
    while (i < lines.length) {
      var line = lines[i], m;
      if (/^```/.test(line)) {
        var buf = []; i++;
        while (i < lines.length && !/^```/.test(lines[i])) buf.push(lines[i++]);
        i++; out.push('<pre><code>' + esc(buf.join('\n')) + '</code></pre>'); continue;
      }
      if ((m = /^(#{1,4})\s+(.*)$/.exec(line))) { out.push('<h' + m[1].length + '>' + inline(m[2]) + '</h' + m[1].length + '>'); i++; continue; }
      if (/^\s*(-{3,}|\*{3,})\s*$/.test(line)) { out.push('<hr>'); i++; continue; }
      if (line.indexOf('|') >= 0 && isTableSep(lines[i + 1])) {
        var head = cells(line); i += 2; var rows = [];
        while (i < lines.length && lines[i].indexOf('|') >= 0 && lines[i].trim()) rows.push(cells(lines[i++]));
        out.push('<table><thead><tr>' + head.map(function (c) { return '<th>' + inline(c) + '</th>'; }).join('') + '</tr></thead><tbody>' +
          rows.map(function (r) { return '<tr>' + r.map(function (c) { return '<td>' + inline(c) + '</td>'; }).join('') + '</tr>'; }).join('') + '</tbody></table>');
        continue;
      }
      if (/^\s*>\s?/.test(line)) {
        var q = []; while (i < lines.length && /^\s*>\s?/.test(lines[i])) q.push(lines[i++].replace(/^\s*>\s?/, ''));
        out.push('<blockquote>' + markdown(q.join('\n')) + '</blockquote>'); continue;
      }
      if (/^\s*([-*+]|\d+\.)\s+/.test(line)) {
        var ordered = /^\s*\d+\./.test(line), items = [];
        while (i < lines.length && /^\s*([-*+]|\d+\.)\s+/.test(lines[i])) items.push(inline(lines[i++].replace(/^\s*([-*+]|\d+\.)\s+/, '')));
        out.push('<' + (ordered ? 'ol' : 'ul') + '>' + items.map(function (x) { return '<li>' + x + '</li>'; }).join('') + '</' + (ordered ? 'ol' : 'ul') + '>'); continue;
      }
      if (!line.trim()) { i++; continue; }
      var p = [];
      while (i < lines.length && lines[i].trim() && !/^(#{1,4}\s|```|\s*>|\s*([-*+]|\d+\.)\s+)/.test(lines[i]) && !(lines[i].indexOf('|') >= 0 && isTableSep(lines[i + 1]))) p.push(lines[i++]);
      out.push('<p>' + inline(p.join(' ')) + '</p>');
    }
    return out.join('\n');
  }
  function prose(src) { return h('div', { class: 'prose', html: markdown(src) }); }

  // ---------- examples from schemas ----------
  var SAMPLE_UUID = '3fa85f64-5717-4562-b3fc-2c963f66afa6';
  function exampleOf(t, seen) {
    seen = seen || [];
    if (!t) return null;
    switch (t.kind) {
      case 'string':
        if (t.format === 'uuid') return SAMPLE_UUID;
        if (t.format === 'date-time') return new Date().toISOString();
        if (t.format === 'date') return new Date().toISOString().slice(0, 10);
        if (t.format === 'byte') return 'AAAA';
        return 'string';
      case 'integer': return 0;
      case 'number': return t.format === 'decimal' ? 9.99 : 0;
      case 'boolean': return true;
      case 'enum': return t.values.length ? t.values[0] : 'string';
      case 'array': return [exampleOf(t.item, seen)];
      case 'map': return { key: exampleOf(t.item, seen) };
      case 'object': {
        var s = schemas[t.ref];
        if (!s || seen.indexOf(t.ref) >= 0) return {};
        var next = seen.concat([t.ref]), o = {};
        s.properties.forEach(function (p) {
          var v;
          if (p.example) { try { v = JSON.parse(p.example); } catch (e) { v = p.example; } } else v = exampleOf(p.type, next);
          o[p.name] = v;
        });
        return o;
      }
      default: return {};
    }
  }
  function scalarSample(p) {
    if (p.example) return p.example;
    var t = p.type;
    if (t.kind === 'string' && t.format === 'uuid') return SAMPLE_UUID;
    if (t.kind === 'integer') return '1';
    if (t.kind === 'enum') return t.values[0] || '';
    if (t.kind === 'boolean') return 'true';
    return '';
  }
  function pretty(v) { return JSON.stringify(v, null, 2); }

  // ---------- rendering pieces ----------
  function methodPill(m, big) { return h('span', { class: 'method ' + m + (big ? ' big' : '') }, m); }

  function typeLabel(t) {
    if (!t) return h('span', { class: 'field-type' }, 'void');
    var inner;
    switch (t.kind) {
      case 'object': inner = schemas[t.ref] ? h('a', { href: '#/model/' + t.ref }, t.ref) : t.ref; break;
      case 'array': inner = [typeLabel(t.item), '[]']; break;
      case 'map': inner = ['map<string, ', typeLabel(t.item), '>']; break;
      case 'enum': inner = 'enum'; break;
      default: inner = t.kind + (t.format ? ' <' + t.format + '>' : '');
    }
    return h('span', { class: 'field-type' }, inner, t.nullable ? ' | null' : '');
  }

  function refOf(t) {
    while (t && (t.kind === 'array' || t.kind === 'map')) t = t.item;
    return t && t.kind === 'object' && schemas[t.ref] ? t.ref : null;
  }

  function fieldRow(p, seen, opts) {
    opts = opts || {};
    var row = h('div', { class: 'field' },
      h('div', { class: 'field-head' },
        h('span', { class: 'field-name' }, p.name),
        typeLabel(p.type),
        opts.loc ? h('span', { class: 'loc' }, opts.loc) : null,
        p.required ? h('span', { class: 'req' }, 'required') : h('span', { class: 'opt' }, 'optional')),
      p.description ? h('div', { class: 'field-desc' }, p.description) : null,
      p.type.kind === 'enum' ? h('div', { class: 'constraints' }, p.type.values.map(function (v) { return h('span', { class: 'constraint' }, v); })) : null,
      p.constraints && p.constraints.length ? h('div', { class: 'constraints' }, p.constraints.map(function (c) { return h('span', { class: 'constraint', title: 'Validation rule' }, c); })) : null,
      p.example ? h('div', { class: 'field-example' }, 'e.g. ' + p.example) : null);
    var ref = refOf(p.type);
    if (ref && seen.indexOf(ref) < 0) {
      row.appendChild(h('details', { class: 'nested' }, h('summary', null, 'Show ' + ref + ' properties'), fieldsTable(schemas[ref].properties, seen.concat([ref]))));
    }
    return row;
  }
  function fieldsTable(props, seen) {
    if (!props.length) return h('div', { class: 'empty' }, 'No properties.');
    return h('div', { class: 'fields' }, props.map(function (p) { return fieldRow(p, seen); }));
  }

  function codeBlock(text, lang) {
    var pre = h('pre');
    if (lang === 'json') pre.innerHTML = highlightJson(text); else pre.textContent = text;
    return h('div', { class: 'codeblock' }, pre, h('button', { class: 'btn small copy', onclick: function () { copy(text); } }, 'Copy'));
  }
  function highlightJson(text) {
    return esc(text).replace(/("(\\u[a-fA-F0-9]{4}|\\[^u]|[^\\"])*"(\s*:)?|\b(true|false|null)\b|-?\d+(?:\.\d*)?(?:[eE][+\-]?\d+)?)/g, function (m) {
      var cls = 'tok-num';
      if (m.charAt(0) === '"') cls = /:$/.test(m) ? 'tok-key' : 'tok-str';
      else if (m === 'true' || m === 'false') cls = 'tok-bool';
      else if (m === 'null') cls = 'tok-null';
      return '<span class="' + cls + '">' + m + '</span>';
    });
  }

  function pathNode(path) {
    var parts = path.split(/(\{[^}]+\})/);
    return h('span', { class: 'path' }, parts.map(function (p) { return /^\{/.test(p) ? h('span', { class: 'var' }, p) : p; }));
  }

  // ---------- pages ----------
  function overviewPage() {
    var n = ops.length, models = Object.keys(schemas).length;
    var first = spec.pages[0];
    return h('div', { class: 'article' },
      h('div', { class: 'crumbs' }, 'Overview'),
      h('h1', null, spec.title, ' ', h('span', { class: 'badge' }, 'v' + spec.version)),
      spec.description ? h('p', { class: 'lead' }, spec.description) : null,
      h('div', { class: 'badges' },
        h('span', { class: 'badge' }, n + ' endpoints'), h('span', { class: 'badge' }, models + ' models'),
        h('a', { class: 'badge', href: BASE + '/openapi.json', target: '_blank', rel: 'noopener' }, 'OpenAPI 3 JSON ↗')),
      first ? h('p', null, h('a', { class: 'btn primary', href: '#/page/0' }, 'Start with ' + first.title + ' →')) : null,
      h('h2', null, 'Endpoints'),
      h('div', { class: 'cards' }, spec.tags.map(function (t) {
        return h('a', { class: 'card', href: '#/tag/' + encodeURIComponent(t.name) },
          h('div', { class: 't' }, t.name), t.description ? h('div', { class: 'd' }, t.description) : null,
          h('div', { class: 'n' }, t.operations.length + (t.operations.length === 1 ? ' endpoint' : ' endpoints')));
      })));
  }

  function tagPage(name) {
    var tag = spec.tags.filter(function (t) { return t.name === name; })[0];
    if (!tag) return notFound();
    return h('div', { class: 'article' },
      h('div', { class: 'crumbs' }, h('a', { href: '#/' }, 'Overview'), ' / ', tag.name),
      h('h1', null, tag.name), tag.description ? h('p', { class: 'lead' }, tag.description) : null,
      tag.operations.map(function (o) {
        return h('a', { class: 'opcard', href: '#/op/' + o.id }, methodPill(o.method), h('span', { class: 'p' }, o.path), h('span', { class: 's' }, o.summary));
      }));
  }

  function customPage(i) {
    var p = spec.pages[i];
    if (!p) return notFound();
    return h('div', { class: 'article' }, h('div', { class: 'crumbs' }, h('a', { href: '#/' }, 'Overview'), ' / ', p.title), prose(p.markdown));
  }

  function modelPage(name) {
    var s = schemas[name];
    if (!s) return notFound();
    return h('div', { class: 'article' },
      h('div', { class: 'crumbs' }, h('a', { href: '#/' }, 'Overview'), ' / Models / ', name),
      h('h1', null, name), s.description ? prose(s.description) : null,
      h('h2', null, 'Properties'), fieldsTable(s.properties, [name]),
      h('h2', null, 'Example'), codeBlock(pretty(exampleOf({ kind: 'object', ref: name })), 'json'));
  }

  function notFound() {
    return h('div', { class: 'article' }, h('h1', null, 'Not found'), h('p', { class: 'lead' }, 'That page does not exist. Use the sidebar or press Ctrl/⌘ K to search.'));
  }

  function opPage(op) {
    var groups = { path: [], query: [], header: [] };
    op.params.forEach(function (p) { (groups[p.in] || (groups[p.in] = [])).push(p); });
    var sections = [];
    [['path', 'Path parameters'], ['query', 'Query parameters'], ['header', 'Headers']].forEach(function (g) {
      if (!groups[g[0]].length) return;
      sections.push(h('h2', null, g[1]),
        h('div', { class: 'fields' }, groups[g[0]].map(function (p) {
          return fieldRow({ name: p.name, type: p.type, required: p.required, description: p.description, example: p.example, constraints: [] }, []);
        })));
    });
    if (op.body) {
      var ref = refOf(op.body.type);
      sections.push(h('h2', null, 'Request body'),
        h('p', null, 'JSON ', typeLabel(op.body.type), op.body.description ? ' — ' + op.body.description : ''),
        ref && op.body.type.kind === 'object' ? fieldsTable(schemas[ref].properties, [ref]) : null);
    }
    sections.push(h('h2', null, 'Responses'), op.responses.map(function (r, i) {
      var cls = 's' + String(r.status).charAt(0);
      return h('details', { class: 'resp', open: i === 0 },
        h('summary', null, h('span', { class: 'status ' + cls }, r.status), h('span', null, r.description), r.type ? typeLabel(r.type) : h('span', { class: 'field-type' }, 'no body')),
        r.type ? h('div', { class: 'resp-body' }, codeBlock(pretty(exampleOf(r.type)), 'json')) : null);
    }));

    var tag = '';
    spec.tags.forEach(function (t) { if (t.operations.indexOf(op) >= 0) tag = t.name; });
    return h('div', { class: 'article' },
      h('div', { class: 'crumbs' }, h('a', { href: '#/' }, 'Overview'), ' / ', h('a', { href: '#/tag/' + encodeURIComponent(tag) }, tag)),
      h('h1', null, op.summary || op.name),
      h('div', { class: 'badges' },
        op.deprecated ? h('span', { class: 'badge dep' }, 'Deprecated') : null,
        op.secured ? h('span', { class: 'badge lock' }, '🔒 Requires token') : h('span', { class: 'badge' }, 'Public'),
        op.roles.map(function (r) { return h('span', { class: 'badge role', title: 'Required role' }, 'role: ' + r); }),
        op.decorators.filter(function (d) { return d !== 'Public'; }).map(function (d) { return h('span', { class: 'badge deco', title: 'Decorator' }, '@' + d); })),
      h('div', { class: 'endpoint' }, methodPill(op.method, true), pathNode(op.path),
        h('button', { class: 'btn small', onclick: function () { copy(op.method + ' ' + op.path); } }, 'Copy')),
      op.description ? prose(op.description) : null,
      sections);
  }

  // ---------- sandbox ("Try it") ----------
  function formFor(op) {
    var f = state.forms[op.id];
    if (f) return f;
    f = { params: {}, body: op.body ? (op.body.example || pretty(exampleOf(op.body.type))) : '', sendToken: op.secured, lang: 'curl' };
    op.params.forEach(function (p) { f.params[p.name] = scalarSample(p); });
    return (state.forms[op.id] = f);
  }

  function buildRequest(op, f) {
    var path = op.path.replace(/\{([^}]+)\}/g, function (m, n) { return encodeURIComponent(f.params[n] || ''); });
    var qs = [];
    var headers = {};
    op.params.forEach(function (p) {
      var v = f.params[p.name];
      if (p.in === 'query' && v !== '' && v != null) qs.push(encodeURIComponent(p.name) + '=' + encodeURIComponent(v));
      if (p.in === 'header' && v !== '' && v != null) headers[p.name] = v;
    });
    var url = state.server.replace(/\/+$/, '') + path + (qs.length ? '?' + qs.join('&') : '');
    var body = null;
    if (op.body) { headers['Content-Type'] = 'application/json'; body = f.body; }
    if (f.sendToken && state.token) headers['Authorization'] = 'Bearer ' + state.token;
    return { method: op.method, url: url, headers: headers, body: body };
  }

  function snippet(lang, r) {
    var hk = Object.keys(r.headers);
    if (lang === 'curl') {
      var parts = ['curl -X ' + r.method + " '" + r.url + "'"];
      hk.forEach(function (k) { parts.push("  -H '" + k + ': ' + r.headers[k].replace(/'/g, "'\\''") + "'"); });
      if (r.body) parts.push("  -d '" + r.body.replace(/'/g, "'\\''") + "'");
      return parts.join(' \\\n');
    }
    if (lang === 'js') {
      var opts = ["  method: '" + r.method + "'"];
      if (hk.length) opts.push('  headers: ' + JSON.stringify(r.headers, null, 2).replace(/\n/g, '\n  '));
      if (r.body) opts.push('  body: JSON.stringify(' + (safeJson(r.body) || JSON.stringify(r.body)) + ')');
      return "const res = await fetch('" + r.url + "', {\n" + opts.join(',\n') + '\n});\nconsole.log(res.status, await res.json());';
    }
    var py = ['import requests', '', 'res = requests.request(', "    '" + r.method + "', '" + r.url + "'"];
    if (hk.length) py.push('    headers=' + JSON.stringify(r.headers).replace(/"/g, "'") + ',');
    if (r.body) py.push('    data=' + JSON.stringify(r.body).replace(/^"|"$/g, "'''").replace(/\\"/g, '"').replace(/\\n/g, '\n') + ',');
    py.push(')', 'print(res.status_code, res.text)');
    return py.join('\n');
  }
  function safeJson(s) { try { return JSON.stringify(JSON.parse(s), null, 2).replace(/\n/g, '\n  '); } catch (e) { return null; } }

  function tryItPanel(op) {
    var f = formFor(op);
    var snippetHost = h('div'), resultHost = h('div');

    function refreshSnippet() {
      var r = buildRequest(op, f);
      snippetHost.innerHTML = '';
      snippetHost.appendChild(h('div', { class: 'tabs' }, [['curl', 'cURL'], ['js', 'JavaScript'], ['py', 'Python']].map(function (t) {
        return h('button', { class: 'tab' + (f.lang === t[0] ? ' active' : ''), onclick: function () { f.lang = t[0]; refreshSnippet(); } }, t[1]);
      })));
      snippetHost.appendChild(codeBlock(snippet(f.lang, r), 'text'));
    }

    function input(p) {
      return h('div', { class: 'form-row' },
        h('label', null, p.name, h('span', { class: 'hint' }, p.in + (p.required ? ' · required' : ''))),
        h('input', { type: 'text', value: f.params[p.name] || '', placeholder: p.type.kind + (p.type.format ? ' <' + p.type.format + '>' : ''), autocomplete: 'off', spellcheck: 'false',
          oninput: function (e) { f.params[p.name] = e.target.value; refreshSnippet(); } }));
    }

    var sendBtn = h('button', { class: 'btn primary' }, 'Send request');
    sendBtn.addEventListener('click', function () { send(op, f, sendBtn, resultHost); });

    var panel = h('div', null,
      h('h3', null, 'Try it'),
      h('div', { class: 'panel' },
        h('h4', null, 'Request'),
        op.params.map(input),
        op.body ? h('div', { class: 'form-row' }, h('label', null, 'body', h('span', { class: 'hint' }, 'application/json')),
          h('textarea', { spellcheck: 'false', oninput: function (e) { f.body = e.target.value; refreshSnippet(); } }, f.body)) : null,
        h('div', { class: 'send-row' }, sendBtn,
          h('label', { class: 'check' }, h('input', { type: 'checkbox', checked: f.sendToken ? true : null, onchange: function (e) { f.sendToken = e.target.checked; refreshSnippet(); } }),
            state.token ? 'Send my token' : 'Send token (none set)')),
        !state.token && op.secured ? h('div', { class: 'note' }, 'This endpoint needs a token. Press ', h('a', { href: '#', onclick: function (e) { e.preventDefault(); authDialog(); } }, 'Authorize'), ' first.') : null,
        h('div', { class: 'note' }, 'Sends to ', h('code', null, state.server), ' from your browser.')),
      resultHost,
      h('div', { class: 'panel' }, h('h4', null, 'Code'), snippetHost));
    refreshSnippet();
    if (state.results[op.id]) renderResult(resultHost, state.results[op.id]);
    return panel;
  }

  function send(op, f, btn, host) {
    var r = buildRequest(op, f);
    btn.disabled = true; btn.textContent = 'Sending…';
    var started = performance.now();
    var init = { method: r.method, headers: r.headers };
    if (r.body != null && r.method !== 'GET') init.body = r.body;
    fetch(r.url, init).then(function (res) {
      return res.text().then(function (text) {
        var hdrs = []; res.headers.forEach(function (v, k) { hdrs.push(k + ': ' + v); });
        return { ok: true, status: res.status, statusText: res.statusText, ms: Math.round(performance.now() - started), text: text, headers: hdrs };
      });
    }).catch(function (err) {
      return { ok: false, error: String(err && err.message || err), ms: Math.round(performance.now() - started) };
    }).then(function (result) {
      state.results[op.id] = result;
      btn.disabled = false; btn.textContent = 'Send request';
      renderResult(host, result);
    });
  }

  function renderResult(host, res) {
    host.innerHTML = '';
    if (!res.ok) {
      host.appendChild(h('div', { class: 'panel' }, h('h4', null, 'Response'),
        h('div', { class: 'result-head' }, h('span', { class: 'status s5' }, 'Failed'), h('span', { class: 'time' }, res.ms + ' ms')),
        h('p', { class: 'note' }, 'The browser could not reach the server: ' + res.error + '. Check the server URL under Authorize, and CORS if the API is on another origin.')));
      return;
    }
    var body = res.text, lang = 'text';
    try { if (body) { body = JSON.stringify(JSON.parse(body), null, 2); lang = 'json'; } } catch (e) { /* not json */ }
    var cls = 's' + String(res.status).charAt(0);
    var hdrBox = h('div', { class: 'hdrs', style: 'display:none' }, res.headers.join('\n'));
    host.appendChild(h('div', { class: 'panel' }, h('h4', null, 'Response'),
      h('div', { class: 'result-head' },
        h('span', { class: 'status ' + cls }, res.status), h('span', null, res.statusText),
        h('button', { class: 'btn small ghost', onclick: function () { hdrBox.style.display = hdrBox.style.display === 'none' ? 'block' : 'none'; } }, 'Headers (' + res.headers.length + ')'),
        h('span', { class: 'time' }, res.ms + ' ms · ' + new Blob([res.text]).size + ' B')),
      hdrBox,
      body ? codeBlock(body, lang) : h('div', { class: 'empty' }, 'Empty body')));
  }

  // ---------- dialogs ----------
  function overlay(content, onClose) {
    var node = h('div', { class: 'overlay', onmousedown: function (e) { if (e.target === node) close(); } }, content);
    function close() { node.remove(); document.removeEventListener('keydown', onKey, true); if (onClose) onClose(); }
    function onKey(e) { if (e.key === 'Escape') { e.stopPropagation(); close(); } }
    document.addEventListener('keydown', onKey, true);
    document.body.appendChild(node);
    return close;
  }

  function authDialog() {
    var tok = h('input', { type: 'password', value: state.token, placeholder: 'Paste a bearer token', autocomplete: 'off', spellcheck: 'false' });
    var srv = h('input', { type: 'text', value: state.server, spellcheck: 'false' });
    var close;
    function save() {
      state.token = tok.value.trim(); state.server = (srv.value.trim() || location.origin);
      store.set('kest.docs.token', state.token); store.set('kest.docs.server', state.server);
      close(); refreshTopbar(); renderRoute();
      toast(state.token ? 'Token saved. It stays in this browser only.' : 'Token cleared');
    }
    close = overlay(h('div', { class: 'palette', style: 'padding:20px' },
      h('h2', { style: 'margin:0 0 4px' }, 'Authorize'),
      h('p', { class: 'note', style: 'margin:0 0 14px' }, 'Sent as ', h('code', null, 'Authorization: Bearer …'), ' by the sandbox. Stored in this browser only.'),
      h('div', { class: 'form-row' }, h('label', null, 'Bearer token'), tok),
      h('div', { class: 'form-row' }, h('label', null, 'Server URL', h('span', { class: 'hint' }, 'where requests are sent')), srv),
      h('div', { class: 'send-row', style: 'justify-content:flex-end' },
        h('button', { class: 'btn', onclick: function () { tok.value = ''; save(); } }, 'Clear token'),
        h('button', { class: 'btn primary', onclick: save }, 'Save'))));
    tok.focus();
    [tok, srv].forEach(function (i) { i.addEventListener('keydown', function (e) { if (e.key === 'Enter') save(); }); });
  }

  function searchDialog() {
    var items = [];
    spec.pages.forEach(function (p, i) { items.push({ kind: 'page', label: p.title, sub: 'Guide', hash: '#/page/' + i, hay: p.title + ' ' + p.markdown }); });
    spec.tags.forEach(function (t) { items.push({ kind: 'tag', label: t.name, sub: t.operations.length + ' endpoints', hash: '#/tag/' + encodeURIComponent(t.name), hay: t.name + ' ' + t.description }); });
    ops.forEach(function (o) { items.push({ kind: o.method, label: o.summary || o.name, sub: o.path, hash: '#/op/' + o.id, hay: [o.method, o.path, o.summary, o.description, o.tag, o.roles.join(' ')].join(' ') }); });
    Object.keys(schemas).forEach(function (n) { items.push({ kind: 'model', label: n, sub: 'Model', hash: '#/model/' + n, hay: n + ' ' + schemas[n].properties.map(function (p) { return p.name; }).join(' ') }); });

    var sel = 0, shown = [];
    var list = h('div', { class: 'results' });
    var box = h('input', { type: 'text', placeholder: 'Search endpoints, models and guides…', autocomplete: 'off', spellcheck: 'false' });
    var close = overlay(h('div', { class: 'palette' }, box, list));
    function go(item) { close(); location.hash = item.hash; }
    function draw() {
      var q = box.value.toLowerCase().split(/\s+/).filter(Boolean);
      shown = items.filter(function (it) { var hay = (it.label + ' ' + it.hay).toLowerCase(); return q.every(function (w) { return hay.indexOf(w) >= 0; }); }).slice(0, 40);
      if (sel >= shown.length) sel = 0;
      list.innerHTML = '';
      if (!shown.length) list.appendChild(h('div', { class: 'none' }, 'Nothing matches “' + box.value + '”'));
      shown.forEach(function (it, i) {
        list.appendChild(h('div', { class: 'result' + (i === sel ? ' sel' : ''), onmousedown: function (e) { e.preventDefault(); go(it); }, onmousemove: function () { if (sel !== i) { sel = i; draw(); } } },
          /^[A-Z]+$/.test(it.kind) ? methodPill(it.kind) : h('span', { class: 'kind' }, it.kind), h('span', null, it.label), h('span', { class: 'sub' }, it.sub)));
      });
      var cur = list.querySelector('.sel'); if (cur) cur.scrollIntoView({ block: 'nearest' });
    }
    box.addEventListener('input', function () { sel = 0; draw(); });
    box.addEventListener('keydown', function (e) {
      if (e.key === 'ArrowDown') { sel = Math.min(sel + 1, shown.length - 1); draw(); e.preventDefault(); }
      else if (e.key === 'ArrowUp') { sel = Math.max(sel - 1, 0); draw(); e.preventDefault(); }
      else if (e.key === 'Enter' && shown[sel]) go(shown[sel]);
    });
    draw(); box.focus();
  }

  // ---------- shell ----------
  function parseHash() {
    var m = /^#\/([^/]*)\/?(.*)$/.exec(location.hash || '');
    return m ? { kind: m[1] || 'home', arg: decodeURIComponent(m[2] || '') } : { kind: 'home', arg: '' };
  }

  function buildSidebar() {
    var nav = h('nav', { 'aria-label': 'Reference' });
    function item(hash, label, extra, cls) {
      return h('a', { class: 'nav-item' + (cls ? ' ' + cls : ''), href: hash, 'data-hash': hash, onclick: closeDrawer }, extra, h('span', { class: 'label' }, label));
    }
    function group(title, children) {
      var g = h('div', { class: 'nav-group' },
        h('div', { class: 'nav-title', onclick: function () { g.classList.toggle('closed'); } }, h('span', { class: 'chev' }, '▼'), title),
        h('div', { class: 'nav-items' }, children));
      return g;
    }
    nav.appendChild(h('div', { class: 'nav-group' }, h('div', { class: 'nav-items' }, item('#/', 'Overview'))));
    if (spec.pages.length) nav.appendChild(group('Guides', spec.pages.map(function (p, i) { return item('#/page/' + i, p.title); })));
    spec.tags.forEach(function (t) {
      nav.appendChild(group(t.name, t.operations.map(function (o) { return item('#/op/' + o.id, o.summary || o.name, methodPill(o.method), o.deprecated ? 'deprecated' : ''); })));
    });
    var names = Object.keys(schemas);
    if (names.length) { var g = group('Models', names.map(function (n) { return item('#/model/' + n, n); })); g.classList.add('closed'); nav.appendChild(g); }

    return h('aside', { class: 'sidebar', id: 'sidebar' },
      h('div', { class: 'brand' }, h('div', { class: 'logo' }, (spec.title || 'A').charAt(0).toUpperCase()),
        h('div', null, h('div', { class: 'name' }, spec.title), h('div', { class: 'ver' }, 'v' + spec.version))),
      h('button', { class: 'searchbtn', onclick: searchDialog }, '🔍 Search…', h('kbd', null, /Mac/.test(navigator.platform) ? '⌘K' : 'Ctrl K')),
      nav);
  }

  function closeDrawer() { var s = document.getElementById('sidebar'); if (s) s.classList.remove('open'); var sc = document.querySelector('.scrim'); if (sc) sc.remove(); }
  function openDrawer() {
    document.getElementById('sidebar').classList.add('open');
    document.body.appendChild(h('div', { class: 'scrim', onclick: closeDrawer }));
  }

  function refreshTopbar() {
    els.auth.textContent = state.token ? '🔓 Authorized' : '🔒 Authorize';
    els.auth.className = 'btn' + (state.token ? ' authed' : '');
    els.theme.textContent = document.documentElement.dataset.theme === 'dark' ? '☀' : '☾';
    els.server.textContent = state.server.replace(/^https?:\/\//, '');
  }

  function renderRoute() {
    var r = parseHash(), page, tryit = null;
    var op = r.kind === 'op' ? opById[r.arg] : null;
    switch (r.kind) {
      case 'op': page = op ? opPage(op) : notFound(); if (op) tryit = tryItPanel(op); break;
      case 'tag': page = tagPage(r.arg); break;
      case 'page': page = customPage(parseInt(r.arg, 10)); break;
      case 'model': page = modelPage(r.arg); break;
      case 'home': page = overviewPage(); break;
      default: page = notFound();
    }
    els.content.innerHTML = ''; els.content.appendChild(page);
    els.tryit.innerHTML = ''; if (tryit) els.tryit.appendChild(tryit);
    els.shell.classList.toggle('has-tryit', !!tryit);
    els.tryit.style.display = tryit ? '' : 'none';
    document.title = (op ? (op.summary || op.name) + ' · ' : r.kind === 'model' ? r.arg + ' · ' : '') + spec.title;

    var want = '#/' + (r.kind === 'home' ? '' : r.kind + '/' + (r.kind === 'tag' || r.kind === 'model' || r.kind === 'page' || r.kind === 'op' ? r.arg : ''));
    var active = null;
    document.querySelectorAll('.nav-item').forEach(function (a) {
      var on = a.getAttribute('data-hash') === want || (r.kind === 'tag' && false);
      a.classList.toggle('active', on); if (on) active = a;
    });
    if (active) { var g = active.closest('.nav-group'); if (g) g.classList.remove('closed'); active.scrollIntoView({ block: 'nearest' }); }
    window.scrollTo(0, 0); els.main.scrollTop = 0;
  }

  function mount() {
    els.sidebar = buildSidebar();
    els.content = h('div', { id: 'content' });
    els.tryit = h('aside', { class: 'tryit', 'aria-label': 'Try it' });
    els.auth = h('button', { class: 'btn', onclick: authDialog });
    els.theme = h('button', { class: 'btn ghost', 'aria-label': 'Toggle theme', onclick: function () {
      var next = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
      document.documentElement.dataset.theme = next; store.set('kest.docs.theme', next); refreshTopbar();
    } });
    els.server = h('span', { class: 'mono', style: 'font-size:12.5px;color:var(--text-faint)' });
    els.main = h('main', { class: 'main' },
      h('div', { class: 'topbar' },
        h('button', { class: 'btn ghost menu-btn', 'aria-label': 'Open menu', onclick: openDrawer }, '☰'),
        els.server, h('div', { class: 'spacer' }), els.theme, els.auth),
      els.content);
    els.shell = h('div', { class: 'shell' }, els.sidebar, els.main, els.tryit);
    root.innerHTML = ''; root.appendChild(els.shell);
    refreshTopbar();
    window.addEventListener('hashchange', renderRoute);
    document.addEventListener('keydown', function (e) {
      var tag = (e.target && e.target.tagName) || '';
      if ((e.key === 'k' && (e.metaKey || e.ctrlKey)) || (e.key === '/' && !/INPUT|TEXTAREA/.test(tag))) { e.preventDefault(); searchDialog(); }
    });
    renderRoute();
  }

  // ---------- boot ----------
  fetch(BASE + '/spec.json').then(function (r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); }).then(function (s) {
    spec = s; schemas = s.schemas;
    s.tags.forEach(function (t) { t.operations.forEach(function (o) { o.tag = t.name; ops.push(o); opById[o.id] = o; }); });
    mount();
  }).catch(function (e) {
    root.appendChild(h('div', { class: 'article' }, h('h1', null, 'Could not load the API description'), h('p', { class: 'lead' }, String(e && e.message || e))));
  });
})();
