package com.gamemodstudio.feature.runner

/**
 * Generates the non-intrusive Live WASM RAM Modding bridge (`window.__GMS_MOD__`)
 * for Browser Woditor (WOLF RPG) & Emscripten WASM games running in WebView.
 *
 * Safety & Performance Guarantees:
 * - Injected on-demand via `WebView.evaluateJavascript` after page load (never edits Browser Woditor `index.html`).
 * - Auto-locates WOLF RPG's contiguous C++ `std::vector<int32_t>` normal-variable array inside
 *   `window.Module.HEAP8.buffer` by matching `SysDatabase.project` vector size signatures (`/__gms/wolf_meta.json`).
 * - Re-resolves the live vector pointer on every read/write so Save-Load reallocations never write stale memory.
 * - Provides a universal bounded `Int32` RAM Scanner (`ramScan` / `ramNarrow` / `ramWrite` / `ramPin` / `ramToggleFreeze`)
 *   for CDataBase stats (Energy, Vigor, Affection) or non-WOLF WASM games.
 * - Zero `setInterval` polling: starts a single guarded `requestAnimationFrame` ONLY while at least one
 *   variable/switch/RAM address is actively frozen, and cancels it immediately when unfrozen.
 */
object MToolWasmBridgeScript {

    fun generate(wolfMetaUrl: String = "/__gms/wolf_meta.json"): String = """
        (function() {
            if (window.__GMS_MOD__ && window.__GMS_HOOK_INSTALLED__) return;
            if (window.__GMS_WASM_BRIDGE__) return;
            window.__GMS_WASM_BRIDGE__ = true;

            let __wolfMeta = { vectorSizes: [], moneyVarIndex: -1, vars: [] };
            let __wolfMetaLoaded = false;
            let __wolfStructIdx = -1;
            let __lastHeapBuffer = null;
            let __cachedHeapI32 = null;
            let __lastFreezeTickMs = 0;

            const __varSnapshot = new Map();
            const __frozenVars = new Map();
            const __frozenSwitches = new Map();
            const __frozenRam = new Map();
            const __pinnedRam = new Map();
            let __ramCandidates = new Int32Array(0);
            let __rafId = null;

            const MAX_RAM_CANDIDATES = 50000;
            const MIN_SAFE_BYTE_OFFSET = 4096;

            function loadWolfMeta() {
                if (__wolfMetaLoaded) return;
                if (typeof fetch !== 'function') return;
                fetch('$wolfMetaUrl')
                    .then(r => r.ok ? r.json() : null)
                    .then(obj => {
                        if (obj && Array.isArray(obj.vectorSizes)) {
                            __wolfMeta = obj;
                            __wolfMetaLoaded = true;
                            locateWolfVectors(true);
                        }
                    })
                    .catch(() => {});
            }

            function getHeapI32() {
                const m = window.Module;
                if (!m || !m.HEAP8 || !m.HEAP8.buffer) return null;
                const buf = m.HEAP8.buffer;
                if (buf.byteLength < 65536) return null;
                if (__lastHeapBuffer !== buf || !__cachedHeapI32) {
                    __lastHeapBuffer = buf;
                    __cachedHeapI32 = new Int32Array(buf);
                    __wolfStructIdx = -1;
                }
                return __cachedHeapI32;
            }

            function isValidAlignedAddr(byteAddr, byteLen) {
                return Number.isFinite(byteAddr) &&
                    byteAddr >= MIN_SAFE_BYTE_OFFSET &&
                    byteAddr + 4 <= byteLen &&
                    (byteAddr & 3) === 0;
            }

            function locateWolfVectors(force) {
                const i32 = getHeapI32();
                if (!i32) return false;
                const sizes = __wolfMeta && Array.isArray(__wolfMeta.vectorSizes) ? __wolfMeta.vectorSizes : [];
                if (sizes.length === 0 || sizes[0] <= 0) return false;
                const byteLen = i32.buffer.byteLength;
                const checkCount = Math.min(sizes.length, 6);

                if (!force && __wolfStructIdx >= 0 && __wolfStructIdx + checkCount * 3 <= i32.length) {
                    let stillValid = true;
                    for (let k = 0; k < checkCount; k++) {
                        const b = i32[__wolfStructIdx + k * 3];
                        const e = i32[__wolfStructIdx + k * 3 + 1];
                        const c = i32[__wolfStructIdx + k * 3 + 2];
                        if (!isValidAlignedAddr(b, byteLen) || (e - b) !== sizes[k] * 4 || c < e || c > byteLen || (c & 3) !== 0) {
                            stillValid = false;
                            break;
                        }
                    }
                    if (stillValid) return true;
                }

                __wolfStructIdx = -1;
                const targetBytes0 = sizes[0] * 4;
                const limit = i32.length - checkCount * 3;
                for (let i = 1024; i < limit; i++) {
                    const b0 = i32[i];
                    if (b0 < MIN_SAFE_BYTE_OFFSET || b0 >= byteLen || (b0 & 3) !== 0) continue;
                    const e0 = i32[i + 1];
                    if ((e0 - b0) !== targetBytes0) continue;
                    const c0 = i32[i + 2];
                    if (c0 < e0 || c0 > byteLen || (c0 & 3) !== 0) continue;

                    let ok = true;
                    for (let k = 1; k < checkCount; k++) {
                        const bk = i32[i + k * 3];
                        const ek = i32[i + k * 3 + 1];
                        const ck = i32[i + k * 3 + 2];
                        if (!isValidAlignedAddr(bk, byteLen) || (ek - bk) !== sizes[k] * 4 || ck < ek || ck > byteLen || (ck & 3) !== 0) {
                            ok = false;
                            break;
                        }
                    }
                    if (ok) {
                        __wolfStructIdx = i;
                        return true;
                    }
                }
                return false;
            }

            function resolveV0Idx() {
                const i32 = getHeapI32();
                if (!i32) return null;
                if (!locateWolfVectors(false)) return null;
                const b0 = i32[__wolfStructIdx];
                const e0 = i32[__wolfStructIdx + 1];
                const count = (e0 - b0) >> 2;
                if (count <= 0 || !isValidAlignedAddr(b0, i32.buffer.byteLength)) return null;
                return { i32: i32, v0Idx: b0 >> 2, count: count };
            }

            function ensureSnapshot(ctx) {
                if (__varSnapshot.size > 0 || !ctx) return;
                for (let id = 0; id < ctx.count; id++) {
                    __varSnapshot.set(id, ctx.i32[ctx.v0Idx + id]);
                }
            }

            function ensureFreezeLoop() {
                const activeCount = __frozenVars.size + __frozenSwitches.size + __frozenRam.size;
                if (activeCount === 0) {
                    if (__rafId !== null && typeof cancelAnimationFrame === 'function') {
                        cancelAnimationFrame(__rafId);
                        __rafId = null;
                    }
                    return;
                }
                if (__rafId !== null) return;
                const tick = function() {
                    if (__frozenVars.size + __frozenSwitches.size + __frozenRam.size === 0) {
                        __rafId = null;
                        return;
                    }
                    const now = (typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now();
                    if (__lastFreezeTickMs === 0 || (now - __lastFreezeTickMs) >= 150) {
                        __lastFreezeTickMs = now;
                        const ctx = (__frozenVars.size > 0 || __frozenSwitches.size > 0) ? resolveV0Idx() : null;
                        if (ctx) {
                            for (const [id, val] of __frozenVars.entries()) {
                                if (id >= 0 && id < ctx.count) ctx.i32[ctx.v0Idx + id] = val | 0;
                            }
                            for (const [id, val] of __frozenSwitches.entries()) {
                                if (id >= 0 && id < ctx.count) ctx.i32[ctx.v0Idx + id] = val ? 1 : 0;
                            }
                        }
                        if (__frozenRam.size > 0) {
                            const i32 = getHeapI32();
                            if (i32) {
                                const byteLen = i32.buffer.byteLength;
                                for (const [byteAddr, val] of __frozenRam.entries()) {
                                    if (isValidAlignedAddr(byteAddr, byteLen)) {
                                        i32[byteAddr >> 2] = val | 0;
                                    }
                                }
                            }
                        }
                    }
                    if (typeof requestAnimationFrame === 'function') {
                        __rafId = requestAnimationFrame(tick);
                    } else {
                        __rafId = null;
                    }
                };
                if (typeof requestAnimationFrame === 'function') {
                    __rafId = requestAnimationFrame(tick);
                }
            }

            function getVarMeta(id) {
                const list = __wolfMeta && Array.isArray(__wolfMeta.vars) ? __wolfMeta.vars : [];
                return (id >= 0 && id < list.length) ? list[id] : null;
            }

            function countSwitches(ctx) {
                if (!ctx) return 0;
                let n = 0;
                for (let id = 0; id < ctx.count; id++) {
                    const meta = getVarMeta(id);
                    const cur = ctx.i32[ctx.v0Idx + id];
                    if ((meta && meta.isSwitchHint) || cur === 0 || cur === 1 || __frozenSwitches.has(id)) {
                        n++;
                    }
                }
                return n;
            }

            loadWolfMeta();

            window.__GMS_MOD__ = {
                setWolfMeta: function(metaObj) {
                    if (metaObj && Array.isArray(metaObj.vectorSizes)) {
                        __wolfMeta = metaObj;
                        __wolfMetaLoaded = true;
                        __wolfStructIdx = -1;
                        return locateWolfVectors(true);
                    }
                    return false;
                },
                reanchorWolf: function() {
                    __wolfStructIdx = -1;
                    if (!__wolfMetaLoaded) loadWolfMeta();
                    return locateWolfVectors(true);
                },
                getCapabilities: function() {
                    if (!__wolfMetaLoaded) loadWolfMeta();
                    const i32 = getHeapI32();
                    const wasmReady = !!i32;
                    const ctx = wasmReady ? resolveV0Idx() : null;
                    const anchored = !!ctx;
                    const moneyIdx = (__wolfMeta && typeof __wolfMeta.moneyVarIndex === 'number') ? __wolfMeta.moneyVarIndex : -1;
                    const gold = (ctx && moneyIdx >= 0 && moneyIdx < ctx.count) ? ctx.i32[ctx.v0Idx + moneyIdx] : 0;
                    return JSON.stringify({
                        isRpgMaker: false,
                        supportsLiveVars: anchored,
                        supportsRamScan: wasmReady,
                        wolfAnchored: anchored,
                        engineVersion: anchored ? 'WOLF WASM' : (wasmReady ? 'WASM' : 'WEB'),
                        gold: gold,
                        noClip: false,
                        godMode: false,
                        oneHitKill: false,
                        speed: 1,
                        liveTranslate: true,
                        dictSize: 0,
                        frozenVarCount: __frozenVars.size,
                        frozenSwitchCount: __frozenSwitches.size,
                        varCount: ctx ? ctx.count : 0,
                        switchCount: countSwitches(ctx),
                        ramCandidateCount: __ramCandidates.length,
                        ramPinnedCount: __pinnedRam.size,
                        mapId: 0,
                        playerX: 0,
                        playerY: 0
                    });
                },
                setGold: function(amount) {
                    const ctx = resolveV0Idx();
                    const moneyIdx = (__wolfMeta && typeof __wolfMeta.moneyVarIndex === 'number') ? __wolfMeta.moneyVarIndex : -1;
                    if (!ctx || moneyIdx < 0 || moneyIdx >= ctx.count) return false;
                    const safeVal = Math.max(0, Math.min(999999999, Number(amount) | 0));
                    ctx.i32[ctx.v0Idx + moneyIdx] = safeVal;
                    if (__frozenVars.has(moneyIdx)) __frozenVars.set(moneyIdx, safeVal);
                    return true;
                },
                captureVarSnapshot: function() {
                    __varSnapshot.clear();
                    const ctx = resolveV0Idx();
                    if (!ctx) return 0;
                    for (let id = 0; id < ctx.count; id++) {
                        __varSnapshot.set(id, ctx.i32[ctx.v0Idx + id]);
                    }
                    return __varSnapshot.size;
                },
                listVariables: function(query, onlyNamed, onlyChanged, limit) {
                    const ctx = resolveV0Idx();
                    if (!ctx) return '[]';
                    ensureSnapshot(ctx);
                    const q = String(query || '').trim().toLowerCase();
                    const maxItems = Math.max(10, Math.min(400, Number(limit) || 200));
                    const out = [];
                    for (let id = 0; id < ctx.count; id++) {
                        const meta = getVarMeta(id);
                        const rawName = meta && meta.rawName ? String(meta.rawName) : '';
                        const dispName = meta && meta.name ? String(meta.name) : ('Biến #' + id);
                        const cur = ctx.i32[ctx.v0Idx + id];
                        const prev = __varSnapshot.has(id) ? __varSnapshot.get(id) : cur;
                        const changed = cur !== prev;
                        const frozen = __frozenVars.has(id);
                        if (onlyChanged && !changed && !frozen) continue;
                        if (onlyNamed && !rawName && !changed && !frozen && q.length === 0) continue;
                        if (q.length > 0) {
                            const hay = (id + ' ' + dispName + ' ' + rawName + ' ' + cur).toLowerCase();
                            if (!hay.includes(q)) continue;
                        }
                        out.push({
                            id: id,
                            name: dispName,
                            value: String(cur),
                            prevValue: String(prev),
                            changed: changed,
                            frozen: frozen
                        });
                        if (out.length >= maxItems) break;
                    }
                    return JSON.stringify(out);
                },
                setVariable: function(id, value) {
                    const ctx = resolveV0Idx();
                    const vid = Number(id) | 0;
                    if (!ctx || vid < 0 || vid >= ctx.count) return false;
                    const parsed = Number(String(value).trim());
                    if (!Number.isFinite(parsed)) return false;
                    const intVal = parsed | 0;
                    ctx.i32[ctx.v0Idx + vid] = intVal;
                    if (__frozenVars.has(vid)) __frozenVars.set(vid, intVal);
                    return true;
                },
                toggleFreezeVariable: function(id, value) {
                    const vid = Number(id) | 0;
                    if (__frozenVars.has(vid)) {
                        __frozenVars.delete(vid);
                        ensureFreezeLoop();
                        return false;
                    }
                    const ctx = resolveV0Idx();
                    if (!ctx || vid < 0 || vid >= ctx.count) return false;
                    const parsed = (value !== undefined && value !== null && String(value).trim() !== '')
                        ? (Number(value) | 0)
                        : ctx.i32[ctx.v0Idx + vid];
                    __frozenVars.set(vid, parsed);
                    ctx.i32[ctx.v0Idx + vid] = parsed;
                    ensureFreezeLoop();
                    return true;
                },
                listSwitches: function(query, onlyNamed, onlyOn, limit) {
                    const ctx = resolveV0Idx();
                    if (!ctx) return '[]';
                    const q = String(query || '').trim().toLowerCase();
                    const maxItems = Math.max(10, Math.min(400, Number(limit) || 200));
                    const out = [];
                    for (let id = 0; id < ctx.count; id++) {
                        const meta = getVarMeta(id);
                        const rawName = meta && meta.rawName ? String(meta.rawName) : '';
                        const dispName = meta && meta.name ? String(meta.name) : ('Cờ #' + id);
                        const cur = ctx.i32[ctx.v0Idx + id];
                        const isSwitchLike = (meta && meta.isSwitchHint) || cur === 0 || cur === 1 || __frozenSwitches.has(id);
                        if (!isSwitchLike && q.length === 0) continue;
                        const val = cur !== 0;
                        const frozen = __frozenSwitches.has(id);
                        if (onlyOn && !val && !frozen) continue;
                        if (onlyNamed && !rawName && !val && !frozen && q.length === 0) continue;
                        if (q.length > 0) {
                            const hay = (id + ' ' + dispName + ' ' + rawName).toLowerCase();
                            if (!hay.includes(q)) continue;
                        }
                        out.push({
                            id: id,
                            name: dispName,
                            value: val,
                            frozen: frozen
                        });
                        if (out.length >= maxItems) break;
                    }
                    return JSON.stringify(out);
                },
                setSwitch: function(id, value) {
                    const ctx = resolveV0Idx();
                    const sid = Number(id) | 0;
                    if (!ctx || sid < 0 || sid >= ctx.count) return false;
                    const v = value ? 1 : 0;
                    ctx.i32[ctx.v0Idx + sid] = v;
                    if (__frozenSwitches.has(sid)) __frozenSwitches.set(sid, v);
                    return true;
                },
                toggleFreezeSwitch: function(id, value) {
                    const sid = Number(id) | 0;
                    if (__frozenSwitches.has(sid)) {
                        __frozenSwitches.delete(sid);
                        ensureFreezeLoop();
                        return false;
                    }
                    const ctx = resolveV0Idx();
                    if (!ctx || sid < 0 || sid >= ctx.count) return false;
                    const v = (value !== undefined && value !== null) ? (value ? 1 : 0) : (ctx.i32[ctx.v0Idx + sid] !== 0 ? 1 : 0);
                    __frozenSwitches.set(sid, v);
                    ctx.i32[ctx.v0Idx + sid] = v;
                    ensureFreezeLoop();
                    return true;
                },
                ramScan: function(targetValue) {
                    const i32 = getHeapI32();
                    const target = Number(String(targetValue).trim());
                    if (!i32 || !Number.isFinite(target)) return JSON.stringify({ total: 0, entries: [] });
                    const iv = target | 0;
                    const hits = [];
                    const startIdx = MIN_SAFE_BYTE_OFFSET >> 2;
                    for (let i = startIdx; i < i32.length; i++) {
                        if (i32[i] === iv) {
                            hits.push(i * 4);
                            if (hits.length >= MAX_RAM_CANDIDATES) break;
                        }
                    }
                    __ramCandidates = Int32Array.from(hits);
                    return window.__GMS_MOD__.ramReadAll();
                },
                ramNarrow: function(targetValue) {
                    const i32 = getHeapI32();
                    const target = Number(String(targetValue).trim());
                    if (!i32 || !Number.isFinite(target) || __ramCandidates.length === 0) {
                        return window.__GMS_MOD__.ramScan(targetValue);
                    }
                    const iv = target | 0;
                    const byteLen = i32.buffer.byteLength;
                    const kept = [];
                    for (let k = 0; k < __ramCandidates.length; k++) {
                        const addr = __ramCandidates[k];
                        if (isValidAlignedAddr(addr, byteLen) && i32[addr >> 2] === iv) {
                            kept.push(addr);
                        }
                    }
                    __ramCandidates = Int32Array.from(kept);
                    return window.__GMS_MOD__.ramReadAll();
                },
                ramReadAll: function() {
                    const i32 = getHeapI32();
                    if (!i32) return JSON.stringify({ total: 0, entries: [] });
                    const byteLen = i32.buffer.byteLength;
                    const entries = [];
                    const seen = new Set();
                    for (const [addr, label] of __pinnedRam.entries()) {
                        if (isValidAlignedAddr(addr, byteLen)) {
                            seen.add(addr);
                            entries.push({
                                addr: addr,
                                value: i32[addr >> 2],
                                label: label || ('0x' + addr.toString(16)),
                                pinned: true,
                                frozen: __frozenRam.has(addr)
                            });
                        }
                    }
                    const maxShow = Math.min(__ramCandidates.length, 40);
                    for (let k = 0; k < maxShow; k++) {
                        const addr = __ramCandidates[k];
                        if (seen.has(addr) || !isValidAlignedAddr(addr, byteLen)) continue;
                        entries.push({
                            addr: addr,
                            value: i32[addr >> 2],
                            label: 'RAM 0x' + addr.toString(16).toUpperCase(),
                            pinned: false,
                            frozen: __frozenRam.has(addr)
                        });
                    }
                    return JSON.stringify({ total: __ramCandidates.length, entries: entries });
                },
                ramWrite: function(byteAddr, value) {
                    const i32 = getHeapI32();
                    const addr = Number(byteAddr) | 0;
                    const parsed = Number(String(value).trim());
                    if (!i32 || !Number.isFinite(parsed) || !isValidAlignedAddr(addr, i32.buffer.byteLength)) return false;
                    const iv = parsed | 0;
                    i32[addr >> 2] = iv;
                    if (__frozenRam.has(addr)) __frozenRam.set(addr, iv);
                    return true;
                },
                ramPin: function(byteAddr, label) {
                    const addr = Number(byteAddr) | 0;
                    const i32 = getHeapI32();
                    if (!i32 || !isValidAlignedAddr(addr, i32.buffer.byteLength)) return false;
                    __pinnedRam.set(addr, String(label || ('RAM 0x' + addr.toString(16).toUpperCase())));
                    return true;
                },
                ramUnpin: function(byteAddr) {
                    const addr = Number(byteAddr) | 0;
                    __pinnedRam.delete(addr);
                    __frozenRam.delete(addr);
                    ensureFreezeLoop();
                    return true;
                },
                ramToggleFreeze: function(byteAddr, value) {
                    const addr = Number(byteAddr) | 0;
                    if (__frozenRam.has(addr)) {
                        __frozenRam.delete(addr);
                        ensureFreezeLoop();
                        return false;
                    }
                    const i32 = getHeapI32();
                    if (!i32 || !isValidAlignedAddr(addr, i32.buffer.byteLength)) return false;
                    const iv = (value !== undefined && value !== null && String(value).trim() !== '')
                        ? (Number(value) | 0)
                        : i32[addr >> 2];
                    __frozenRam.set(addr, iv);
                    if (!__pinnedRam.has(addr)) {
                        __pinnedRam.set(addr, 'RAM 0x' + addr.toString(16).toUpperCase());
                    }
                    i32[addr >> 2] = iv;
                    ensureFreezeLoop();
                    return true;
                },
                ramReset: function() {
                    __ramCandidates = new Int32Array(0);
                    return true;
                },
                dispatchVirtualKey: function(key, code, keyCode, rpgInputName, isDown) {
                    const evName = isDown ? 'keydown' : 'keyup';
                    const ev = new KeyboardEvent(evName, {
                        key: key, code: code, keyCode: keyCode, which: keyCode,
                        bubbles: true, cancelable: true
                    });
                    try {
                        Object.defineProperty(ev, 'keyCode', { get: function() { return keyCode; } });
                        Object.defineProperty(ev, 'which', { get: function() { return keyCode; } });
                    } catch (_) {}
                    window.dispatchEvent(ev);
                    document.dispatchEvent(ev);
                    const c = document.querySelector('canvas');
                    if (c) c.dispatchEvent(ev);
                    return true;
                }
            };
        })();
    """.trimIndent()
}
