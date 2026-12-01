package com.harmony.dsh;

/**
 * DshGlueJs — JS 胶水(与 EyeMouMind HarnessGlueJs.kt 逐位对齐, 协议唯一事实源)。
 * 三端 byte-identical: EVENT_GLUE / CONSOLE_SHIM / PROCESS_TAKEOVER / PROBE / BOOTSTRAP_CALL。
 */
public final class DshGlueJs {

    /** 上行事件队列 + drain(必须在 eval harness.js 之前注入)。 */
    public static final String EVENT_GLUE = """
            (function(){
              if (globalThis.__emmInstalled) return;
              globalThis.__emmInstalled = true;
              globalThis.__emmQueue = [];
              globalThis.__emmFetchSeq = 0;
              globalThis.__emmDeviceSeq = 0;
              globalThis.__emmPush = function(k, a, b, c){ globalThis.__emmQueue.push([k, a, b, c]); };
              globalThis.__harnessFetchStart = function(rj){
                var id = ++globalThis.__emmFetchSeq;
                globalThis.__emmPush('fetchStart', String(id), String(rj));
                return id;
              };
              globalThis.__harnessDeviceCall = function(rj){
                var id = ++globalThis.__emmDeviceSeq;
                globalThis.__emmPush('deviceCall', String(id), String(rj));
                return id;
              };
              globalThis.__harnessEmit = function(ej){ globalThis.__emmPush('emit', String(ej)); };
              globalThis.__harnessStdout = function(c){ globalThis.__emmPush('log', 'stdout', String(c)); };
              globalThis.__harnessStderr = function(c){ globalThis.__emmPush('log', 'stderr', String(c)); };
              globalThis.__harnessProcessExit = function(code){
                globalThis.__emmPush('log', 'stderr', '[engine] process.exit called');
              };
              globalThis.__harnessCallSettle = function(id, ok, json){
                globalThis.__emmPush('settle', String(id), ok ? '1' : '0', String(json));
              };
              globalThis.__emmDrain = function(){
                var q = globalThis.__emmQueue; globalThis.__emmQueue = [];
                return JSON.stringify(q);
              };
              globalThis.__emmTimerSeq = 0;
              globalThis.__emmTimers = {};
              globalThis.__harnessTimerFire = function(id){
                var fn = globalThis.__emmTimers[id];
                delete globalThis.__emmTimers[id];
                if (typeof fn === 'function') {
                  try { fn(); } catch (e) {
                    globalThis.__harnessStderr('[timer] ' + String((e && e.message) || e));
                  }
                }
              };
              globalThis.setTimeout = function(fn, ms){
                var id = ++globalThis.__emmTimerSeq;
                if (typeof fn !== 'function') return id;
                globalThis.__emmTimers[id] = fn;
                globalThis.__emmPush('timer', String(id), String(Number(ms) || 0));
                return id;
              };
              globalThis.clearTimeout = function(id){
                if (id === undefined || id === null) return;
                delete globalThis.__emmTimers[id];
                globalThis.__emmPush('timerCancel', String(id));
              };
              globalThis.__harnessFetchCancel = function(id){
                if (id === undefined || id === null) return;
                globalThis.__emmPush('fetchCancel', String(id));
              };
              globalThis.setInterval = globalThis.setTimeout;
              globalThis.clearInterval = globalThis.clearTimeout;
            })();
            """;

    /** console shim(QuickJS 无内建 console)。 */
    public static final String CONSOLE_SHIM = """
            (function(){
              if (typeof console === 'undefined') {
                var join = function(a){ return Array.prototype.slice.call(a).map(String).join(' ') + '\\n'; };
                globalThis.console = {
                  log: function(){ globalThis.__harnessStdout(join(arguments)); },
                  info: function(){ globalThis.__harnessStdout(join(arguments)); },
                  debug: function(){ globalThis.__harnessStdout(join(arguments)); },
                  warn: function(){ globalThis.__harnessStderr(join(arguments)); },
                  error: function(){ globalThis.__harnessStderr(join(arguments)); }
                };
              }
            })();
            """;

    /** eval harness.js 之后接管 process.stdout/stderr/exit。 */
    public static final String PROCESS_TAKEOVER = """
            (function(){
              if (typeof process === 'object' && process) {
                if (process.stdout) process.stdout.write = function(c){ globalThis.__harnessStdout(String(c)); return true; };
                if (process.stderr) process.stderr.write = function(c){ globalThis.__harnessStderr(String(c)); return true; };
                process.exit = function(code){ globalThis.__harnessProcessExit(code|0); };
              }
            })();
            """;

    /** createEngine 三重探测。 */
    public static final String PROBE = """
            (function(){
              try {
                if (typeof __HarnessBundle !== 'undefined') {
                  if (typeof globalThis.__HarnessBundle === 'undefined') {
                    globalThis.__HarnessBundle = __HarnessBundle;
                  }
                }
              } catch (_e) {}
              var direct = (typeof globalThis.createEngine === 'function');
              var ns = globalThis.__HarnessBundle;
              var viaNs = !!(ns && typeof ns.createEngine === 'function');
              if (viaNs) {
                var topKeys = Object.keys(ns);
                for (var i = 0; i < topKeys.length; i++) {
                  var k = topKeys[i];
                  if (globalThis[k] === undefined) {
                    try { globalThis[k] = ns[k]; } catch (_e) {}
                  }
                }
                if (typeof globalThis.createEngine !== 'function') {
                  globalThis.createEngine = ns.createEngine;
                }
              }
              var bareCreate = false;
              try { bareCreate = (typeof createEngine === 'function'); } catch (_e) {}
              if (bareCreate && typeof globalThis.createEngine !== 'function') {
                globalThis.createEngine = createEngine;
              }
              return JSON.stringify({
                direct: direct,
                viaNs: viaNs,
                bare: bareCreate,
                final: (typeof globalThis.createEngine === 'function')
              });
            })();
            """;

    /** __harnessCall 驱动器。 */
    public static final String BOOTSTRAP_CALL = """
            (function(){
              globalThis.__harnessEngineInstance = createEngine();
              globalThis.__harnessCallSeq = 0;
              globalThis.__harnessCall = function(funcName, jsonArgs) {
                var inst = globalThis.__harnessEngineInstance;
                if (!inst) return { sync: true, resultJson: JSON.stringify({ error: 'engine not initialized' }) };
                var fn = inst[funcName];
                if (typeof fn !== 'function') fn = globalThis[funcName];
                if (typeof fn !== 'function') return { sync: true, resultJson: JSON.stringify({ error: 'function not found: ' + funcName }) };
                var args = [];
                if (jsonArgs && jsonArgs.length > 0) args.push(JSON.parse(jsonArgs));
                var r;
                try { r = fn.apply(inst, args); }
                catch (e) { return { sync: true, resultJson: JSON.stringify({ error: String((e && e.message) || e) }) }; }
                if (r && typeof r.then === 'function') {
                  var callId = ++globalThis.__harnessCallSeq;
                  r.then(function(v){
                    globalThis.__harnessCallSettle(callId, true, JSON.stringify(v === undefined ? null : v));
                  }, function(e){
                    globalThis.__harnessCallSettle(callId, false, String((e && e.message) || e));
                  });
                  return callId;
                }
                return { sync: true, resultJson: JSON.stringify(r === undefined ? null : r) };
              };
            })();
            """;

    private DshGlueJs() {}
}
