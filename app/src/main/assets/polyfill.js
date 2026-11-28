/*
 * TraeTools 通用 polyfill（针对旧版 Android WebView / 旧 Chrome）
 * 只做 API 补齐，无法补齐语法层面的新特性（如可选链）。
 * 全部使用 ES5 语法编写，保证在旧引擎中也能被解析。
 */
(function () {
  'use strict';
  var g = typeof window !== 'undefined' ? window : this;
  if (g.__TraeToolsPolyfill) {
    return;
  }

  if (g.globalThis === undefined) {
    try {
      Object.defineProperty(g, 'globalThis', { value: g });
    } catch (e) {
      g.globalThis = g;
    }
  }

  var hasOwn = Object.prototype.hasOwnProperty;
  function def(obj, name, fn) {
    if (obj && !obj[name]) {
      try {
        Object.defineProperty(obj, name, {
          value: fn, writable: true, configurable: true, enumerable: false
        });
      } catch (e) {
        obj[name] = fn;
      }
    }
  }

  /* ---------------- Object ---------------- */
  def(Object, 'assign', function (target) {
    if (target == null) throw new TypeError('Cannot convert undefined or null to object');
    var to = Object(target);
    for (var i = 1; i < arguments.length; i++) {
      var src = arguments[i];
      if (src == null) continue;
      for (var k in src) {
        if (hasOwn.call(src, k)) to[k] = src[k];
      }
    }
    return to;
  });
  def(Object, 'is', function (a, b) {
    if (a === b) return a !== 0 || 1 / a === 1 / b;
    return a !== a && b !== b;
  });
  def(Object, 'values', function (o) {
    var out = [];
    for (var k in o) if (hasOwn.call(o, k)) out.push(o[k]);
    return out;
  });
  def(Object, 'entries', function (o) {
    var out = [];
    for (var k in o) if (hasOwn.call(o, k)) out.push([k, o[k]]);
    return out;
  });
  def(Object, 'fromEntries', function (entries) {
    var o = {};
    for (var i = 0; i < entries.length; i++) o[entries[i][0]] = entries[i][1];
    return o;
  });
  def(Object, 'hasOwn', function (o, k) {
    return o != null && hasOwn.call(o, k);
  });
  def(Object, 'groupBy', function (items, fn) {
    var out = {};
    var arr = Array.from(items);
    for (var i = 0; i < arr.length; i++) {
      var k = fn(arr[i], i);
      var key = typeof k === 'symbol' ? k : String(k);
      if (!hasOwn.call(out, key)) out[key] = [];
      out[key].push(arr[i]);
    }
    return out;
  });

  /* ---------------- Array ---------------- */
  def(Array, 'from', function (arr, mapFn, thisArg) {
    if (arr == null) throw new TypeError('Array.from requires an array-like object');
    var out = [];
    if (typeof arr.length === 'number') {
      for (var i = 0; i < arr.length; i++) {
        out.push(mapFn ? mapFn.call(thisArg, arr[i], i) : arr[i]);
      }
    } else if (typeof Symbol !== 'undefined' && arr[Symbol.iterator]
        && typeof arr[Symbol.iterator] === 'function') {
      var it = arr[Symbol.iterator]();
      var step, idx = 0;
      while (!(step = it.next()).done) {
        out.push(mapFn ? mapFn.call(thisArg, step.value, idx++) : step.value);
      }
    }
    return out;
  });
  def(Array, 'of', function () {
    return Array.prototype.slice.call(arguments);
  });
  def(Array.prototype, 'find', function (fn, thisArg) {
    for (var i = 0; i < this.length; i++) {
      if (fn.call(thisArg, this[i], i, this)) return this[i];
    }
    return undefined;
  });
  def(Array.prototype, 'findIndex', function (fn, thisArg) {
    for (var i = 0; i < this.length; i++) {
      if (fn.call(thisArg, this[i], i, this)) return i;
    }
    return -1;
  });
  def(Array.prototype, 'includes', function (v, from) {
    var i = from | 0;
    if (i < 0) i = Math.max(0, this.length + i);
    for (; i < this.length; i++) {
      if (this[i] === v || (v !== v && this[i] !== this[i])) return true;
    }
    return false;
  });
  def(Array.prototype, 'fill', function (v, start, end) {
    var len = this.length;
    var s = start === undefined ? 0 : (start < 0 ? Math.max(0, len + start) : Math.min(len, start));
    var e = end === undefined ? len : (end < 0 ? Math.max(0, len + end) : Math.min(len, end));
    for (var i = s; i < e; i++) this[i] = v;
    return this;
  });
  def(Array.prototype, 'flat', function (depth) {
    var d = depth === undefined ? 1 : depth;
    function flat(arr, dep) {
      var out = [];
      for (var i = 0; i < arr.length; i++) {
        if (Array.isArray(arr[i]) && dep > 0) {
          out = out.concat(flat(arr[i], dep - 1));
        } else {
          out.push(arr[i]);
        }
      }
      return out;
    }
    return flat(this, d);
  });
  def(Array.prototype, 'flatMap', function (fn, thisArg) {
    return this.map(fn, thisArg).flat();
  });
  def(Array.prototype, 'at', function (i) {
    var idx = Math.trunc(i) || 0;
    if (idx < 0) idx += this.length;
    return this[idx];
  });
  def(Array.prototype, 'findLast', function (fn, thisArg) {
    for (var i = this.length - 1; i >= 0; i--) {
      if (fn.call(thisArg, this[i], i, this)) return this[i];
    }
    return undefined;
  });
  def(Array.prototype, 'findLastIndex', function (fn, thisArg) {
    for (var i = this.length - 1; i >= 0; i--) {
      if (fn.call(thisArg, this[i], i, this)) return i;
    }
    return -1;
  });
  def(Array.prototype, 'toReversed', function () {
    return this.slice().reverse();
  });
  def(Array.prototype, 'toSorted', function (cmp) {
    return this.slice().sort(cmp);
  });
  def(Array.prototype, 'toSpliced', function () {
    var a = this.slice();
    a.splice.apply(a, arguments);
    return a;
  });
  def(Array.prototype, 'with', function (index, value) {
    var a = this.slice();
    var i = Math.trunc(index) || 0;
    if (i < 0) i += a.length;
    if (i < 0 || i >= a.length) throw new RangeError('Invalid index');
    a[i] = value;
    return a;
  });
  def(Array, 'fromAsync', function (items, mapFn, thisArg) {
    return new Promise(function (resolve, reject) {
      var out = [];
      var idx = 0;
      function step(it) {
        // 同步迭代器的 next() 返回 {value,done} 而非 Promise，需统一包装
        return Promise.resolve(it.next()).then(function (r) {
          if (r.done) return out;
          return Promise.resolve(mapFn ? mapFn.call(thisArg, r.value, idx++) : r.value)
            .then(function (v) {
              out.push(v);
              return step(it);
            });
        });
      }
      Promise.resolve(items).then(function (src) {
        if (src != null && typeof src[Symbol.asyncIterator] === 'function') {
          return step(src[Symbol.asyncIterator]());
        }
        return step(Array.from(src)[Symbol.iterator]());
      }).then(resolve, reject);
    });
  });
  if (!Array.prototype.group) {
    Array.prototype.group = function (fn, thisArg) {
      var out = {};
      for (var i = 0; i < this.length; i++) {
        var k = fn.call(thisArg, this[i], i, this);
        var key = typeof k === 'symbol' ? k : String(k);
        if (!hasOwn.call(out, key)) out[key] = [];
        out[key].push(this[i]);
      }
      return out;
    };
  }
  def(Array.prototype, 'groupToMap', function (fn, thisArg) {
    var out = new Map();
    for (var i = 0; i < this.length; i++) {
      var k = fn.call(thisArg, this[i], i, this);
      var list = out.get(k);
      if (!list) {
        list = [];
        out.set(k, list);
      }
      list.push(this[i]);
    }
    return out;
  });

  /* ---------------- String ---------------- */
  def(String.prototype, 'includes', function (s, pos) {
    return this.indexOf(s, pos || 0) !== -1;
  });
  def(String.prototype, 'startsWith', function (s, pos) {
    var p = pos || 0;
    return this.substring(p, p + s.length) === s;
  });
  def(String.prototype, 'endsWith', function (s, len) {
    var l = len === undefined ? this.length : len;
    return this.substring(l - s.length, l) === s;
  });
  def(String.prototype, 'repeat', function (n) {
    var s = '';
    for (var i = 0; i < n; i++) s += this;
    return s;
  });
  def(String.prototype, 'trimStart', function () {
    return this.replace(/^[\s\uFEFF\u00A0]+/, '');
  });
  def(String.prototype, 'trimEnd', function () {
    return this.replace(/[\s\uFEFF\u00A0]+$/, '');
  });
  def(String.prototype, 'padStart', function (len, pad) {
    var s = String(this);
    var p = pad === undefined ? ' ' : String(pad);
    while (s.length < len) s = p + s;
    return s;
  });
  def(String.prototype, 'padEnd', function (len, pad) {
    var s = String(this);
    var p = pad === undefined ? ' ' : String(pad);
    while (s.length < len) s = s + p;
    return s;
  });
  def(String.prototype, 'replaceAll', function (find, rep) {
    if (find instanceof RegExp) {
      return this.replace(new RegExp(find.source, 'g' + (find.ignoreCase ? 'i' : '') + (find.multiline ? 'm' : '')), rep);
    }
    return this.split(find).join(rep);
  });
  def(String.prototype, 'at', function (i) {
    var idx = Math.trunc(i) || 0;
    if (idx < 0) idx += this.length;
    return this.charAt(idx);
  });
  def(String.prototype, 'isWellFormed', function () { return true; });
  def(String.prototype, 'toWellFormed', function () { return String(this); });

  def(Number, 'isNaN', function (v) { return typeof v === 'number' && v !== v; });
  def(Number, 'isFinite', function (v) { return typeof v === 'number' && isFinite(v); });
  def(Number, 'isInteger', function (v) { return typeof v === 'number' && isFinite(v) && Math.floor(v) === v; });
  def(Math, 'trunc', function (v) { return v < 0 ? Math.ceil(v) : Math.floor(v); });
  def(Math, 'sign', function (v) { v = +v; return v === 0 || v !== v ? v : (v > 0 ? 1 : -1); });

  /* ---------------- Promise 扩展 ---------------- */
  if (g.Promise) {
    def(Promise.prototype, 'finally', function (fn) {
      var P = this.constructor;
      return this.then(function (v) {
        return P.resolve(fn()).then(function () { return v; });
      }, function (e) {
        return P.resolve(fn()).then(function () { throw e; });
      });
    });
    def(Promise, 'allSettled', function (list) {
      return Promise.all(list.map(function (p) {
        return Promise.resolve(p).then(function (v) {
          return { status: 'fulfilled', value: v };
        }, function (e) {
          return { status: 'rejected', reason: e };
        });
      }));
    });
    def(Promise, 'any', function (list) {
      return new Promise(function (resolve, reject) {
        var arr = Array.from(list);
        var errors = [];
        var left = arr.length;
        if (!left) {
          reject(makeAggregateError([], 'All promises were rejected'));
          return;
        }
        arr.forEach(function (p, i) {
          Promise.resolve(p).then(resolve, function (e) {
            errors[i] = e;
            if (--left === 0) reject(makeAggregateError(errors, 'All promises were rejected'));
          });
        });
      });
    });
    def(Promise, 'withResolvers', function () {
      var resolve, reject;
      var promise = new Promise(function (res, rej) {
        resolve = res;
        reject = rej;
      });
      return { promise: promise, resolve: resolve, reject: reject };
    });
  }

  function makeAggregateError(errors, message) {
    var err = new Error(message);
    err.name = 'AggregateError';
    err.errors = errors;
    return err;
  }
  if (typeof g.AggregateError === 'undefined') {
    g.AggregateError = function (errors, message) {
      return makeAggregateError(errors, message);
    };
  }

  /* ---------------- 定时 / 微任务 ---------------- */
  def(g, 'queueMicrotask', function (fn) {
    if (g.Promise) {
      Promise.resolve().then(fn);
    } else {
      setTimeout(fn, 0);
    }
  });
  def(g, 'requestIdleCallback', function (fn) {
    return setTimeout(function () {
      fn({ didTimeout: false, timeRemaining: function () { return 50; } });
    }, 1);
  });
  def(g, 'cancelIdleCallback', function (id) { clearTimeout(id); });

  /* ---------------- 新版 Web API ---------------- */
  if (g.Map && !g.Map.groupBy) {
    g.Map.groupBy = function (items, fn) {
      var out = new g.Map();
      var arr = Array.from(items);
      for (var i = 0; i < arr.length; i++) {
        var k = fn(arr[i], i);
        var list = out.get(k);
        if (!list) {
          list = [];
          out.set(k, list);
        }
        list.push(arr[i]);
      }
      return out;
    };
  }
  if (g.URL && !g.URL.canParse) {
    g.URL.canParse = function (url, base) {
      try {
        return !!new g.URL(url, base);
      } catch (e) {
        return false;
      }
    };
  }
  if (g.AbortSignal) {
    if (!g.AbortSignal.timeout) {
      g.AbortSignal.timeout = function (ms) {
        var c = new g.AbortController();
        setTimeout(function () { c.abort(); }, ms);
        return c.signal;
      };
    }
    if (!g.AbortSignal.prototype.throwIfAborted) {
      Object.defineProperty(g.AbortSignal.prototype, 'throwIfAborted', {
        value: function () {
          if (this.aborted) {
            throw this.reason !== undefined
              ? this.reason
              : new g.DOMException('This operation was aborted', 'AbortError');
          }
        }, writable: true, configurable: true
      });
    }
    if (!g.AbortSignal.abort) {
      g.AbortSignal.abort = function (reason) {
        var c = new g.AbortController();
        c.abort(reason);
        return c.signal;
      };
    }
    if (g.AbortController && !('reason' in g.AbortSignal.prototype)) {
      var origAbort = g.AbortController.prototype.abort;
      g.AbortController.prototype.abort = function (reason) {
        try { this.signal.__ttAbortReason = reason; } catch (e) {}
        return origAbort.apply(this, arguments);
      };
      Object.defineProperty(g.AbortSignal.prototype, 'reason', {
        get: function () { return this.__ttAbortReason; }, configurable: true
      });
    }
    if (!g.AbortSignal.any) {
      g.AbortSignal.any = function (signals) {
        var c = new g.AbortController();
        var list = Array.from(signals || []);
        for (var i = 0; i < list.length; i++) {
          if (list[i].aborted) {
            c.abort();
            break;
          }
          (function (s) {
            s.addEventListener('abort', function () { c.abort(); });
          })(list[i]);
        }
        return c.signal;
      };
    }
  }
  if (!g.scheduler) {
    g.scheduler = {};
  }
  def(g.scheduler, 'postTask', function (fn, opts) {
    return new g.Promise(function (resolve, reject) {
      setTimeout(function () {
        try { resolve(fn()); } catch (e) { reject(e); }
      }, (opts && opts.delay) || 0);
    });
  });
  def(g.scheduler, 'yield', function () {
    return new g.Promise(function (resolve) { setTimeout(resolve, 0); });
  });

  /* ---------------- DOM ---------------- */
  var EP = g.Element && Element.prototype;
  if (EP) {
    def(EP, 'matches', EP.matches || EP.msMatchesSelector || EP.webkitMatchesSelector);
    def(EP, 'closest', function (sel) {
      var el = this;
      while (el && el.nodeType === 1) {
        if (el.matches(sel)) return el;
        el = el.parentElement || el.parentNode;
      }
      return null;
    });
    def(EP, 'remove', function () {
      if (this.parentNode) this.parentNode.removeChild(this);
    });
    def(EP, 'append', function () {
      for (var i = 0; i < arguments.length; i++) {
        var n = arguments[i];
        this.appendChild(typeof n === 'string' ? document.createTextNode(n) : n);
      }
    });
    def(EP, 'prepend', function () {
      for (var i = arguments.length - 1; i >= 0; i--) {
        var n = arguments[i];
        this.insertBefore(typeof n === 'string' ? document.createTextNode(n) : n, this.firstChild);
      }
    });
    def(EP, 'replaceWith', function () {
      var frag = document.createDocumentFragment();
      for (var i = 0; i < arguments.length; i++) {
        var n = arguments[i];
        frag.appendChild(typeof n === 'string' ? document.createTextNode(n) : n);
      }
      if (this.parentNode) this.parentNode.replaceChild(frag, this);
    });
    def(EP, 'replaceChildren', function () {
      while (this.firstChild) this.removeChild(this.firstChild);
      this.append.apply(this, arguments);
    });
    def(EP, 'checkVisibility', function () {
      return !!(this.offsetWidth || this.offsetHeight || this.getClientRects().length);
    });
    def(EP, 'toggleAttribute', function (name, force) {
      var has = this.hasAttribute(name);
      if (has && force !== true) {
        this.removeAttribute(name);
        return false;
      }
      if (!has && force !== false) {
        this.setAttribute(name, '');
        return true;
      }
      return has;
    });
  }
  if (g.NodeList) {
    def(NodeList.prototype, 'forEach', function (fn, thisArg) {
      for (var i = 0; i < this.length; i++) fn.call(thisArg, this[i], i, this);
    });
  }
  if (g.HTMLCollection) {
    def(HTMLCollection.prototype, 'forEach', function (fn, thisArg) {
      for (var i = 0; i < this.length; i++) fn.call(thisArg, this[i], i, this);
    });
  }
  if (g.HTMLElement && !g.HTMLElement.prototype.showPopover) {
    var togglePopover = function (el, show) {
      try {
        if (show) {
          el.setAttribute('data-tt-popover', 'open');
          el.style.display = '';
        } else {
          el.setAttribute('data-tt-popover', 'closed');
          el.style.display = 'none';
        }
        var ev;
        try {
          ev = new Event('toggle');
        } catch (e) {
          ev = document.createEvent('Event');
          ev.initEvent('toggle', false, false);
        }
        el.dispatchEvent(ev);
      } catch (e) {
      }
    };
    g.HTMLElement.prototype.showPopover = function () { togglePopover(this, true); };
    g.HTMLElement.prototype.hidePopover = function () { togglePopover(this, false); };
    g.HTMLElement.prototype.togglePopover = function (force) {
      var open = this.getAttribute('data-tt-popover') === 'open';
      var next = force === undefined ? !open : !!force;
      togglePopover(this, next);
      return next;
    };
  }
  if (g.Set) {
    def(g.Set.prototype, 'union', function (other) {
      var out = new g.Set(this);
      Array.from(other).forEach(function (v) { out.add(v); });
      return out;
    });
    def(g.Set.prototype, 'intersection', function (other) {
      var out = new g.Set();
      var o = new g.Set(other);
      this.forEach(function (v) { if (o.has(v)) out.add(v); });
      return out;
    });
    def(g.Set.prototype, 'difference', function (other) {
      var out = new g.Set();
      var o = new g.Set(other);
      this.forEach(function (v) { if (!o.has(v)) out.add(v); });
      return out;
    });
    def(g.Set.prototype, 'symmetricDifference', function (other) {
      var out = new g.Set();
      var o = new g.Set(other);
      this.forEach(function (v) { if (!o.has(v)) out.add(v); });
      o.forEach(function (v) { if (!this.has(v)) out.add(v); }, this);
      return out;
    });
    def(g.Set.prototype, 'isSubsetOf', function (other) {
      var o = new g.Set(other);
      var ok = true;
      this.forEach(function (v) { if (!o.has(v)) ok = false; });
      return ok;
    });
    def(g.Set.prototype, 'isSupersetOf', function (other) {
      var self = this;
      var ok = true;
      new g.Set(other).forEach(function (v) { if (!self.has(v)) ok = false; });
      return ok;
    });
    def(g.Set.prototype, 'isDisjointFrom', function (other) {
      var o = new g.Set(other);
      var ok = true;
      this.forEach(function (v) { if (o.has(v)) ok = false; });
      return ok;
    });
  }

  /* ---------------- CSS.escape ---------------- */
  if (g.CSS && !g.CSS.escape) {
    g.CSS.escape = function (s) {
      return String(s).replace(/([^\w-])/g, '\\$1');
    };
  }

  /* ---------------- fetch（无原生实现时用 XHR 兜底） ---------------- */
  if (!g.fetch && g.XMLHttpRequest && g.Promise) {
    g.fetch = function (input, init) {
      init = init || {};
      return new g.Promise(function (resolve, reject) {
        var url = typeof input === 'string' ? input : (input && input.url);
        var method = init.method || (input && input.method) || 'GET';
        var xhr = new g.XMLHttpRequest();
        xhr.open(method, url, true);
        try {
          if (init.credentials !== 'omit') xhr.withCredentials = true;
        } catch (e) {
        }
        if (init.headers) {
          for (var k in init.headers) {
            if (hasOwn.call(init.headers, k)) {
              try { xhr.setRequestHeader(k, init.headers[k]); } catch (e) { }
            }
          }
        }
        xhr.onload = function () {
          var resp = {
            ok: xhr.status >= 200 && xhr.status < 300,
            status: xhr.status,
            statusText: xhr.statusText,
            url: xhr.responseURL || url,
            headers: { get: function (n) { return xhr.getResponseHeader(n); } },
            text: function () { return g.Promise.resolve(xhr.responseText); },
            json: function () {
              return new g.Promise(function (res, rej) {
                try { res(JSON.parse(xhr.responseText)); } catch (e) { rej(e); }
              });
            },
            blob: function () { return g.Promise.resolve(xhr.response); }
          };
          resolve(resp);
        };
        xhr.onerror = function () { reject(new TypeError('Network request failed')); };
        xhr.ontimeout = function () { reject(new TypeError('Network request timeout')); };
        if (init.body !== undefined && init.body !== null) xhr.send(init.body);
        else xhr.send();
      });
    };
  }

  /* ---------------- AbortController 兜底 ---------------- */
  if (!g.AbortController) {
    g.AbortController = function () {
      var handlers = [];
      this.signal = { aborted: false, addEventListener: function (n, f) { if (n === 'abort') handlers.push(f); } };
      this.abort = function () {
        this.signal.aborted = true;
        for (var i = 0; i < handlers.length; i++) {
          try { handlers[i](); } catch (e) { }
        }
      };
    };
  }

  /* ---------------- structuredClone ---------------- */
  def(g, 'structuredClone', function (v) {
    return cloneAny(v, [], []);
  });
  function cloneAny(v, srcs, dsts) {
    if (v === null || typeof v !== 'object') return v;
    var i = srcs.indexOf(v);
    if (i >= 0) return dsts[i];
    if (v instanceof Date) return new Date(v.getTime());
    if (v instanceof RegExp) {
      return new RegExp(v.source, v.flags || '');
    }
    var out;
    if (typeof g.Map !== 'undefined' && v instanceof g.Map) {
      out = new g.Map();
      srcs.push(v);
      dsts.push(out);
      v.forEach(function (val, key) {
        out.set(cloneAny(key, srcs, dsts), cloneAny(val, srcs, dsts));
      });
      return out;
    }
    if (typeof g.Set !== 'undefined' && v instanceof g.Set) {
      out = new g.Set();
      srcs.push(v);
      dsts.push(out);
      v.forEach(function (val) { out.add(cloneAny(val, srcs, dsts)); });
      return out;
    }
    if (typeof g.ArrayBuffer !== 'undefined' && v instanceof g.ArrayBuffer) {
      return v.slice(0);
    }
    if (typeof g.ArrayBuffer !== 'undefined' && g.ArrayBuffer.isView && g.ArrayBuffer.isView(v)) {
      try { return new v.constructor(v); } catch (e) { return v; }
    }
    out = Array.isArray(v) ? [] : {};
    srcs.push(v);
    dsts.push(out);
    for (var k in v) {
      if (hasOwn.call(v, k)) out[k] = cloneAny(v[k], srcs, dsts);
    }
    return out;
  }

  /* ---------------- crypto.randomUUID ---------------- */
  if (g.crypto && !g.crypto.randomUUID) {
    g.crypto.randomUUID = function () {
      var b = new Uint8Array(16);
      if (g.crypto.getRandomValues) g.crypto.getRandomValues(b);
      else for (var i = 0; i < 16; i++) b[i] = Math.floor(Math.random() * 256);
      b[6] = (b[6] & 0x0f) | 0x40;
      b[8] = (b[8] & 0x3f) | 0x80;
      var h = [];
      for (var j = 0; j < 16; j++) h.push((b[j] + 0x100).toString(16).substr(1));
      return h.slice(0, 4).join('') + '-' + h.slice(4, 6).join('') + '-'
        + h.slice(6, 8).join('') + '-' + h.slice(8, 10).join('') + '-'
        + h.slice(10, 16).join('');
    };
  }

  /* ---------------- IntersectionObserver 简版 ---------------- */
  if (!g.IntersectionObserver) {
    g.IntersectionObserver = function (cb) {
      this._cb = cb;
      this._targets = [];
      var self = this;
      this._check = function () {
        for (var i = 0; i < self._targets.length; i++) {
          var t = self._targets[i];
          var r = t.getBoundingClientRect();
          var visible = r.bottom > 0 && r.top < (g.innerHeight || 1)
            && r.right > 0 && r.left < (g.innerWidth || 1);
          try {
            self._cb([{ target: t, isIntersecting: visible, intersectionRatio: visible ? 1 : 0, boundingClientRect: r }], self);
          } catch (e) { }
        }
      };
      this._timer = setInterval(this._check, 800);
    };
    g.IntersectionObserver.prototype.observe = function (el) {
      this._targets.push(el);
      setTimeout(this._check, 0);
    };
    g.IntersectionObserver.prototype.unobserve = function (el) {
      var i = this._targets.indexOf(el);
      if (i >= 0) this._targets.splice(i, 1);
    };
    g.IntersectionObserver.prototype.disconnect = function () {
      this._targets = [];
      clearInterval(this._timer);
    };
  }

  /* ---------------- ResizeObserver 简版 ---------------- */
  if (!g.ResizeObserver) {
    g.ResizeObserver = function (cb) {
      this._cb = cb;
      this._items = [];
      var self = this;
      this._timer = setInterval(function () {
        for (var i = 0; i < self._items.length; i++) {
          var it = self._items[i];
          var el = it.target;
          var w = el.offsetWidth;
          var h = el.offsetHeight;
          if (w !== it.w || h !== it.h) {
            it.w = w;
            it.h = h;
            try {
              self._cb([{ target: el, contentRect: { width: w, height: h, top: 0, left: 0, bottom: h, right: w } }], self);
            } catch (e) { }
          }
        }
      }, 500);
    };
    g.ResizeObserver.prototype.observe = function (el) {
      this._items.push({ target: el, w: -1, h: -1 });
    };
    g.ResizeObserver.prototype.unobserve = function (el) {
      for (var i = 0; i < this._items.length; i++) {
        if (this._items[i].target === el) {
          this._items.splice(i, 1);
          return;
        }
      }
    };
    g.ResizeObserver.prototype.disconnect = function () {
      this._items = [];
      clearInterval(this._timer);
    };
  }

  if (!Array.prototype.at) {
    Object.defineProperty(Array.prototype, 'at', {
      value: function (n) {
        n = Math.trunc(n) || 0;
        if (n < 0) n += this.length;
        return (n < 0 || n >= this.length) ? undefined : this[n];
      }, writable: true, configurable: true
    });
  }
  if (!String.prototype.at) {
    Object.defineProperty(String.prototype, 'at', {
      value: function (n) {
        n = Math.trunc(n) || 0;
        if (n < 0) n += this.length;
        return (n < 0 || n >= this.length) ? undefined : this.charAt(n);
      }, writable: true, configurable: true
    });
  }

  g.__TraeToolsPolyfill = 1;
})();
