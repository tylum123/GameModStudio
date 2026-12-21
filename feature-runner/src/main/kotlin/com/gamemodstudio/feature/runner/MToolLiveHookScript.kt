package com.gamemodstudio.feature.runner

/**
 * Generates the zero-polling MTool Pro JS hook injected into RPG Maker MV/MZ `index.html`.
 *
 * Performance & safety guarantees:
 * - Zero `setInterval` or `requestAnimationFrame` string scans.
 * - Loads `/__gms/translations.json` once into an O(1) `Map<string, string>`.
 * - Patches RPG Maker text entry points (`Game_Message`, `Window_Base`, `Bitmap`).
 * - Syncs save payloads reliably via localStorage + `/__gms/saves/{slot}`.
 * - Event-driven live Variable/Switch freeze hooks (`Game_Variables.prototype.setValue`,
 *   `Game_Switches.prototype.setValue`) + live snapshot delta watch + Items/Party/Maps/Teleport
 *   + God Mode + One-Hit Kill + Save Anywhere + low-latency virtual gamepad key bridge.
 */
object MToolLiveHookScript {

    fun generate(
        translationJsonUrl: String = "/__gms/translations.json",
        initialLiveTranslate: Boolean = true
    ): String {
        val d = "$"
        return """
        (function() {
            if (window.__GMS_HOOK_INSTALLED__) return;
            window.__GMS_HOOK_INSTALLED__ = true;
            window.__GMS_LIVE_TRANSLATE__ = $initialLiveTranslate;
            window.__GMS_SPEED_MULT__ = 1;
            window.__GMS_GOD_MODE__ = false;
            window.__GMS_ONE_HIT_KILL__ = false;

            // Eliminate Android WebView Skia GPU->CPU readback stalls caused by RPG Maker MV/MZ
            // plugins (PictureCallCommon, DTextPicture, Bitmap.getAlphaPixel) calling getImageData().
            (function optimizeCanvas2dReadback() {
                if (typeof HTMLCanvasElement === 'undefined' || !HTMLCanvasElement.prototype) return;
                const origGetContext = HTMLCanvasElement.prototype.getContext;
                if (!origGetContext || origGetContext.__gmsOptimized) return;
                const wrapped = function(type, attrs) {
                    if (type === '2d') {
                        const nextAttrs = attrs ? Object.assign({}, attrs, { willReadFrequently: true }) : { willReadFrequently: true };
                        return origGetContext.call(this, type, nextAttrs);
                    }
                    return origGetContext.call(this, type, attrs);
                };
                wrapped.__gmsOptimized = true;
                HTMLCanvasElement.prototype.getContext = wrapped;
            })();

            // Safe NW.js / Node.js shim so PC RPG Maker MV/MZ plugins (Wataridori_AddFileSystem,
            // LL_ShutdownAlert, etc.) calling require('fs'/'path'/'nw.gui') or process.mainModule
            // never crash on Android WebView boot.
            (function installNwJsShim() {
                if (typeof window.nw === 'undefined') {
                    const noopWin = {
                        show: function() {}, hide: function() {}, close: function() {},
                        enterFullscreen: function() {}, leaveFullscreen: function() {},
                        toggleFullscreen: function() {}, resizeTo: function() {}, moveTo: function() {},
                        on: function() {}, once: function() {}, off: function() {},
                        removeListener: function() {}, removeAllListeners: function() {},
                        setResizable: function() {}, title: document.title || ''
                    };
                    window.nw = {
                        Window: { get: function() { return noopWin; } },
                        App: { argv: [], dataPath: '/saves', quit: function() {} }
                    };
                }
                if (typeof window.process === 'undefined') {
                    window.process = {
                        platform: 'android',
                        versions: { node: '16.0.0', nw: '0.48.0' },
                        env: {},
                        argv: [],
                        cwd: function() { return '/game/www'; },
                        mainModule: { filename: '/game/www/index.html' }
                    };
                } else if (!window.process.mainModule) {
                    window.process.mainModule = { filename: '/game/www/index.html' };
                }
                if (typeof window.require === 'undefined') {
                    const pathMod = {
                        sep: '/',
                        join: function() {
                            return Array.prototype.slice.call(arguments)
                                .filter(function(s) { return s != null && String(s).length > 0; })
                                .join('/')
                                .replace(/\/+/g, '/');
                        },
                        resolve: function() { return pathMod.join.apply(null, arguments); },
                        normalize: function(p) { return String(p || '').replace(/\\/g, '/').replace(/\/+/g, '/'); },
                        dirname: function(p) {
                            const s = String(p || '').replace(/\\/g, '/');
                            const idx = s.lastIndexOf('/');
                            return idx > 0 ? s.slice(0, idx) : '/';
                        },
                        basename: function(p) {
                            const s = String(p || '').replace(/\\/g, '/');
                            const idx = s.lastIndexOf('/');
                            return idx >= 0 ? s.slice(idx + 1) : s;
                        },
                        extname: function(p) {
                            const b = pathMod.basename(p);
                            const idx = b.lastIndexOf('.');
                            return idx > 0 ? b.slice(idx) : '';
                        }
                    };
                    const fsMod = {
                        existsSync: function() { return false; },
                        readdirSync: function() { return []; },
                        statSync: function() {
                            const err = new Error('ENOENT');
                            err.code = 'ENOENT';
                            throw err;
                        },
                        mkdirSync: function() {},
                        readFileSync: function() { return ''; },
                        writeFileSync: function() {},
                        appendFileSync: function() {},
                        unlinkSync: function() {}
                    };
                    const osMod = {
                        platform: function() { return 'android'; },
                        homedir: function() { return '/'; },
                        tmpdir: function() { return '/tmp'; }
                    };
                    window.require = function(mod) {
                        if (mod === 'nw.gui') return window.nw;
                        if (mod === 'path') return pathMod;
                        if (mod === 'fs') return fsMod;
                        if (mod === 'os') return osMod;
                        return {};
                    };
                }
            })();

            const __gmsMap = new Map();
            const __gmsFrozenVars = new Map();
            const __gmsFrozenSwitches = new Map();
            const __gmsVarSnapshot = new Map();
            let __gmsInternalWrite = false;

            fetch('$translationJsonUrl')
                .then(r => r.ok ? r.json() : {})
                .then(obj => {
                    for (const [k, v] of Object.entries(obj)) {
                        if (typeof v === 'string' && v.length > 0) __gmsMap.set(k, v);
                    }
                })
                .catch(() => {});

            function lookupTranslation(text) {
                if (!window.__GMS_LIVE_TRANSLATE__ || __gmsMap.size === 0 || typeof text !== 'string' || text.length <= 1) {
                    return text;
                }
                const direct = __gmsMap.get(text);
                if (direct !== undefined) return direct;
                if (text.indexOf('\n') !== -1) {
                    const joined = __gmsMap.get(text.replace(/\r\n/g, '\n'));
                    if (joined !== undefined) return joined;
                }
                return text;
            }

            function parseSmartValue(raw) {
                if (typeof raw === 'number' || typeof raw === 'boolean') return raw;
                const s = String(raw == null ? '' : raw).trim();
                if (s === '') return 0;
                if (s === 'true') return true;
                if (s === 'false') return false;
                const n = Number(s);
                return Number.isFinite(n) ? n : s;
            }

            function ensureVarSnapshot() {
                if (__gmsVarSnapshot.size > 0) return;
                if (typeof ${d}gameVariables === 'undefined' || !${d}gameVariables) return;
                const total = (typeof ${d}dataSystem !== 'undefined' && ${d}dataSystem && Array.isArray(${d}dataSystem.variables))
                    ? ${d}dataSystem.variables.length
                    : (Array.isArray(${d}gameVariables._data) ? ${d}gameVariables._data.length : 0);
                for (let id = 1; id < total; id++) {
                    __gmsVarSnapshot.set(id, String(${d}gameVariables.value(id)));
                }
            }

            function installHooks() {
                if (typeof Game_Message !== 'undefined' && !Game_Message.prototype.__gmsPatched) {
                    Game_Message.prototype.__gmsPatched = true;
                    const _add = Game_Message.prototype.add;
                    Game_Message.prototype.add = function(text) {
                        return _add.call(this, lookupTranslation(text));
                    };
                    const _setChoices = Game_Message.prototype.setChoices;
                    Game_Message.prototype.setChoices = function(choices, defaultType, cancelType) {
                        const mapped = Array.isArray(choices) ? choices.map(lookupTranslation) : choices;
                        return _setChoices.call(this, mapped, defaultType, cancelType);
                    };
                }

                if (typeof Window_Base !== 'undefined' && !Window_Base.prototype.__gmsPatched) {
                    Window_Base.prototype.__gmsPatched = true;
                    const _conv = Window_Base.prototype.convertEscapeCharacters;
                    Window_Base.prototype.convertEscapeCharacters = function(text) {
                        return _conv.call(this, lookupTranslation(text));
                    };
                }

                if (typeof Bitmap !== 'undefined' && !Bitmap.prototype.__gmsPatched) {
                    Bitmap.prototype.__gmsPatched = true;
                    const _drawText = Bitmap.prototype.drawText;
                    Bitmap.prototype.drawText = function(text, x, y, maxWidth, lineHeight, align) {
                        if (!window.__GMS_LIVE_TRANSLATE__ || __gmsMap.size === 0 || typeof text === 'number' || text == null) {
                            return _drawText.call(this, text, x, y, maxWidth, lineHeight, align);
                        }
                        return _drawText.call(this, lookupTranslation(String(text)), x, y, maxWidth, lineHeight, align);
                    };
                }

                if (typeof Game_Variables !== 'undefined' && !Game_Variables.prototype.__gmsFreezePatched) {
                    Game_Variables.prototype.__gmsFreezePatched = true;
                    const _setVar = Game_Variables.prototype.setValue;
                    Game_Variables.prototype.setValue = function(variableId, value) {
                        const id = Number(variableId);
                        if (!__gmsInternalWrite && __gmsFrozenVars.has(id)) {
                            return _setVar.call(this, id, __gmsFrozenVars.get(id));
                        }
                        return _setVar.call(this, variableId, value);
                    };
                }

                if (typeof Game_Switches !== 'undefined' && !Game_Switches.prototype.__gmsFreezePatched) {
                    Game_Switches.prototype.__gmsFreezePatched = true;
                    const _setSw = Game_Switches.prototype.setValue;
                    Game_Switches.prototype.setValue = function(switchId, value) {
                        const id = Number(switchId);
                        if (!__gmsInternalWrite && __gmsFrozenSwitches.has(id)) {
                            return _setSw.call(this, id, __gmsFrozenSwitches.get(id));
                        }
                        return _setSw.call(this, switchId, value);
                    };
                }

                if (typeof Game_Battler !== 'undefined' && !Game_Battler.prototype.__gmsGodPatched) {
                    Game_Battler.prototype.__gmsGodPatched = true;
                    const _gainHp = Game_Battler.prototype.gainHp;
                    if (typeof _gainHp === 'function') {
                        Game_Battler.prototype.gainHp = function(value) {
                            if (window.__GMS_GOD_MODE__ && typeof this.isActor === 'function' && this.isActor() && value < 0) {
                                return;
                            }
                            return _gainHp.call(this, value);
                        };
                    }
                    const _die = Game_Battler.prototype.die;
                    if (typeof _die === 'function') {
                        Game_Battler.prototype.die = function() {
                            if (window.__GMS_GOD_MODE__ && typeof this.isActor === 'function' && this.isActor()) {
                                this._hp = Math.max(1, this.mhp || 1);
                                return;
                            }
                            return _die.call(this);
                        };
                    }
                }

                if (typeof Game_Action !== 'undefined' && !Game_Action.prototype.__gmsOneHitPatched) {
                    Game_Action.prototype.__gmsOneHitPatched = true;
                    const _makeDmg = Game_Action.prototype.makeDamageValue;
                    if (typeof _makeDmg === 'function') {
                        Game_Action.prototype.makeDamageValue = function(target, critical) {
                            const base = _makeDmg.call(this, target, critical);
                            const subj = typeof this.subject === 'function' ? this.subject() : null;
                            if (
                                window.__GMS_ONE_HIT_KILL__ &&
                                subj && typeof subj.isActor === 'function' && subj.isActor() &&
                                target && typeof target.isEnemy === 'function' && target.isEnemy() &&
                                base > 0
                            ) {
                                return 999999;
                            }
                            return base;
                        };
                    }
                }

                if (typeof AudioManager !== 'undefined' && !AudioManager.__gmsAudioPatched) {
                    AudioManager.__gmsAudioPatched = true;
                    // Android Chromium WebView natively decodes OGG/Vorbis via WebAudio; RPG Maker MV's
                    // legacy !Utils.isMobileDevice() check forced .m4a/.rpgmvm, causing 404 silence on PC games.
                    AudioManager.audioFileExt = function() {
                        if (typeof WebAudio !== 'undefined' && typeof WebAudio.canPlayOgg === 'function' && WebAudio.canPlayOgg()) {
                            return '.ogg';
                        }
                        return '.m4a';
                    };
                    AudioManager.shouldUseHtml5Audio = function() { return false; };
                    const unlockAudio = function() {
                        try {
                            if (typeof WebAudio !== 'undefined' && WebAudio._context && WebAudio._context.state === 'suspended') {
                                WebAudio._context.resume();
                            }
                        } catch (_) {}
                    };
                    window.addEventListener('touchstart', unlockAudio, { passive: true });
                    window.addEventListener('pointerdown', unlockAudio, { passive: true });
                    window.addEventListener('keydown', unlockAudio, { passive: true });
                }

                if (typeof StorageManager !== 'undefined' && !StorageManager.__gmsPatched) {
                    StorageManager.__gmsPatched = true;
                    // Critical invariant: since window.require/process are shimmed for PC plugins,
                    // force StorageManager.isLocalMode() = false so MV/MZ saves use web storage cleanly.
                    StorageManager.isLocalMode = function() { return false; };
                    const _saveToLocal = StorageManager.saveToLocalFile;
                    if (typeof _saveToLocal === 'function') {
                        StorageManager.saveToLocalFile = function(savefileId, json) {
                            try { localStorage.setItem('GMS_SAVE_' + savefileId, json); } catch (_) {}
                            fetch('/__gms/saves/' + encodeURIComponent(String(savefileId)), {
                                method: 'POST',
                                headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
                                body: json
                            }).catch(() => {});
                        };
                    }
                    const _saveObject = StorageManager.saveObject;
                    if (typeof _saveObject === 'function') {
                        StorageManager.saveObject = function(saveName, object) {
                            try {
                                const serialized = JSON.stringify(object);
                                localStorage.setItem('GMS_SAVE_MZ_' + saveName, serialized);
                                fetch('/__gms/saves/' + encodeURIComponent(String(saveName)), {
                                    method: 'POST',
                                    headers: { 'Content-Type': 'application/json;charset=UTF-8' },
                                    body: serialized
                                }).catch(() => {});
                            } catch (_) {}
                            return _saveObject.call(this, saveName, object);
                        };
                    }
                }

                if (typeof SceneManager !== 'undefined' && !SceneManager.__gmsSpeedPatched) {
                    SceneManager.__gmsSpeedPatched = true;
                    // Hook updateScene (NEVER loop updateMain, because updateMain calls renderScene()
                    // and requestUpdate()/requestAnimationFrame(), which causes an exponential rAF fork-bomb freeze!).
                    const _updateScene = SceneManager.updateScene;
                    if (typeof _updateScene === 'function') {
                        SceneManager.updateScene = function() {
                            const mult = Math.max(1, Math.min(6, Number(window.__GMS_SPEED_MULT__) || 1));
                            _updateScene.call(this);
                            for (let i = 1; i < mult; i++) {
                                if (this._scene && !this._nextScene &&
                                    (typeof this.isCurrentSceneStarted !== 'function' || this.isCurrentSceneStarted())) {
                                    _updateScene.call(this);
                                } else {
                                    break;
                                }
                            }
                        };
                    }
                }
            }

            if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', installHooks);
            } else {
                installHooks();
            }
            window.addEventListener('load', installHooks);

            window.__GMS_MOD__ = {
                setLiveTranslate: function(enabled) {
                    window.__GMS_LIVE_TRANSLATE__ = Boolean(enabled);
                },
                getLiveState: function() {
                    return window.__GMS_MOD__.getCapabilities();
                },
                getCapabilities: function() {
                    installHooks();
                    const hasParty = typeof ${d}gameParty !== 'undefined' && !!${d}gameParty;
                    const hasVars = typeof ${d}gameVariables !== 'undefined' && !!${d}gameVariables;
                    const hasSw = typeof ${d}gameSwitches !== 'undefined' && !!${d}gameSwitches;
                    const hasSystem = typeof ${d}dataSystem !== 'undefined' && !!${d}dataSystem;
                    const isRpg = hasParty || hasVars || hasSw || hasSystem;
                    const engineVer = !isRpg ? 'WEB' : (typeof Utils !== 'undefined' && Utils.RPGMAKER_NAME ? String(Utils.RPGMAKER_NAME) : 'MV/MZ');
                    const varCount = hasSystem && Array.isArray(${d}dataSystem.variables) ? Math.max(0, ${d}dataSystem.variables.length - 1) : 0;
                    const switchCount = hasSystem && Array.isArray(${d}dataSystem.switches) ? Math.max(0, ${d}dataSystem.switches.length - 1) : 0;
                    const gold = hasParty ? Number(${d}gameParty.gold()) || 0 : 0;
                    const noClip = (typeof ${d}gamePlayer !== 'undefined' && ${d}gamePlayer) ? Boolean(${d}gamePlayer._through) : false;
                    const mapId = (typeof ${d}gameMap !== 'undefined' && ${d}gameMap && typeof ${d}gameMap.mapId === 'function') ? Number(${d}gameMap.mapId()) || 0 : 0;
                    const playerX = (typeof ${d}gamePlayer !== 'undefined' && ${d}gamePlayer) ? Number(${d}gamePlayer.x) || 0 : 0;
                    const playerY = (typeof ${d}gamePlayer !== 'undefined' && ${d}gamePlayer) ? Number(${d}gamePlayer.y) || 0 : 0;
                    return JSON.stringify({
                        isRpgMaker: isRpg,
                        engineVersion: engineVer,
                        gold: gold,
                        noClip: noClip,
                        godMode: Boolean(window.__GMS_GOD_MODE__),
                        oneHitKill: Boolean(window.__GMS_ONE_HIT_KILL__),
                        speed: window.__GMS_SPEED_MULT__ || 1,
                        liveTranslate: Boolean(window.__GMS_LIVE_TRANSLATE__),
                        dictSize: __gmsMap.size,
                        frozenVarCount: __gmsFrozenVars.size,
                        frozenSwitchCount: __gmsFrozenSwitches.size,
                        varCount: varCount,
                        switchCount: switchCount,
                        mapId: mapId,
                        playerX: playerX,
                        playerY: playerY
                    });
                },
                setGold: function(amount) {
                    if (typeof ${d}gameParty === 'undefined' || !${d}gameParty) return false;
                    const target = Math.max(0, Number(amount) || 0);
                    ${d}gameParty._gold = target;
                    return true;
                },
                setVariable: function(id, value) {
                    if (typeof ${d}gameVariables === 'undefined' || !${d}gameVariables) return false;
                    const vid = Number(id);
                    const parsed = parseSmartValue(value);
                    __gmsInternalWrite = true;
                    try {
                        ${d}gameVariables.setValue(vid, parsed);
                        if (__gmsFrozenVars.has(vid)) {
                            __gmsFrozenVars.set(vid, parsed);
                        }
                    } finally {
                        __gmsInternalWrite = false;
                    }
                    return true;
                },
                toggleFreezeVariable: function(id, value) {
                    const vid = Number(id);
                    if (__gmsFrozenVars.has(vid)) {
                        __gmsFrozenVars.delete(vid);
                        return false;
                    }
                    const parsed = (value !== undefined && value !== null)
                        ? parseSmartValue(value)
                        : ((typeof ${d}gameVariables !== 'undefined' && ${d}gameVariables) ? ${d}gameVariables.value(vid) : 0);
                    __gmsFrozenVars.set(vid, parsed);
                    if (typeof ${d}gameVariables !== 'undefined' && ${d}gameVariables) {
                        __gmsInternalWrite = true;
                        try { ${d}gameVariables.setValue(vid, parsed); } finally { __gmsInternalWrite = false; }
                    }
                    return true;
                },
                captureVarSnapshot: function() {
                    __gmsVarSnapshot.clear();
                    if (typeof ${d}gameVariables === 'undefined' || !${d}gameVariables) return 0;
                    const total = (typeof ${d}dataSystem !== 'undefined' && ${d}dataSystem && Array.isArray(${d}dataSystem.variables))
                        ? ${d}dataSystem.variables.length
                        : (Array.isArray(${d}gameVariables._data) ? ${d}gameVariables._data.length : 0);
                    for (let id = 1; id < total; id++) {
                        __gmsVarSnapshot.set(id, String(${d}gameVariables.value(id)));
                    }
                    return __gmsVarSnapshot.size;
                },
                listVariables: function(query, onlyNamed, onlyChanged, limit) {
                    if (typeof ${d}gameVariables === 'undefined' || !${d}gameVariables) return '[]';
                    ensureVarSnapshot();
                    const names = (typeof ${d}dataSystem !== 'undefined' && ${d}dataSystem && Array.isArray(${d}dataSystem.variables))
                        ? ${d}dataSystem.variables
                        : [];
                    const total = Math.max(names.length, Array.isArray(${d}gameVariables._data) ? ${d}gameVariables._data.length : 0);
                    const q = String(query || '').trim().toLowerCase();
                    const maxItems = Math.max(10, Math.min(400, Number(limit) || 150));
                    const out = [];
                    for (let id = 1; id < total; id++) {
                        const rawName = String(names[id] || '').trim();
                        const curVal = String(${d}gameVariables.value(id));
                        const prevVal = __gmsVarSnapshot.has(id) ? __gmsVarSnapshot.get(id) : curVal;
                        const changed = curVal !== prevVal;
                        const frozen = __gmsFrozenVars.has(id);
                        if (onlyChanged && !changed && !frozen) continue;
                        if (onlyNamed && !rawName && !changed && !frozen && q.length === 0) continue;
                        if (q.length > 0) {
                            const hay = (id + ' ' + rawName + ' ' + curVal).toLowerCase();
                            if (!hay.includes(q)) continue;
                        }
                        out.push({
                            id: id,
                            name: rawName || ('Variable #' + id),
                            value: curVal,
                            prevValue: prevVal,
                            changed: changed,
                            frozen: frozen
                        });
                        if (out.length >= maxItems) break;
                    }
                    return JSON.stringify(out);
                },
                setSwitch: function(id, value) {
                    if (typeof ${d}gameSwitches === 'undefined' || !${d}gameSwitches) return false;
                    const sid = Number(id);
                    const b = Boolean(value);
                    __gmsInternalWrite = true;
                    try {
                        ${d}gameSwitches.setValue(sid, b);
                        if (__gmsFrozenSwitches.has(sid)) {
                            __gmsFrozenSwitches.set(sid, b);
                        }
                    } finally {
                        __gmsInternalWrite = false;
                    }
                    return true;
                },
                toggleFreezeSwitch: function(id, value) {
                    const sid = Number(id);
                    if (__gmsFrozenSwitches.has(sid)) {
                        __gmsFrozenSwitches.delete(sid);
                        return false;
                    }
                    const b = (value !== undefined && value !== null)
                        ? Boolean(value)
                        : ((typeof ${d}gameSwitches !== 'undefined' && ${d}gameSwitches) ? Boolean(${d}gameSwitches.value(sid)) : false);
                    __gmsFrozenSwitches.set(sid, b);
                    if (typeof ${d}gameSwitches !== 'undefined' && ${d}gameSwitches) {
                        __gmsInternalWrite = true;
                        try { ${d}gameSwitches.setValue(sid, b); } finally { __gmsInternalWrite = false; }
                    }
                    return true;
                },
                listSwitches: function(query, onlyNamed, onlyOn, limit) {
                    if (typeof ${d}gameSwitches === 'undefined' || !${d}gameSwitches) return '[]';
                    const names = (typeof ${d}dataSystem !== 'undefined' && ${d}dataSystem && Array.isArray(${d}dataSystem.switches))
                        ? ${d}dataSystem.switches
                        : [];
                    const total = Math.max(names.length, Array.isArray(${d}gameSwitches._data) ? ${d}gameSwitches._data.length : 0);
                    const q = String(query || '').trim().toLowerCase();
                    const maxItems = Math.max(10, Math.min(400, Number(limit) || 150));
                    const out = [];
                    for (let id = 1; id < total; id++) {
                        const rawName = String(names[id] || '').trim();
                        const val = Boolean(${d}gameSwitches.value(id));
                        const frozen = __gmsFrozenSwitches.has(id);
                        if (onlyOn && !val && !frozen) continue;
                        if (onlyNamed && !rawName && !val && !frozen && q.length === 0) continue;
                        if (q.length > 0) {
                            const hay = (id + ' ' + rawName).toLowerCase();
                            if (!hay.includes(q)) continue;
                        }
                        out.push({
                            id: id,
                            name: rawName || ('Switch #' + id),
                            value: val,
                            frozen: frozen
                        });
                        if (out.length >= maxItems) break;
                    }
                    return JSON.stringify(out);
                },
                listCatalog: function(kind, query, limit) {
                    if (typeof ${d}gameParty === 'undefined' || !${d}gameParty) return '[]';
                    const k = String(kind || 'item').toLowerCase();
                    const list = k === 'weapon'
                        ? (typeof ${d}dataWeapons !== 'undefined' ? ${d}dataWeapons : null)
                        : k === 'armor'
                            ? (typeof ${d}dataArmors !== 'undefined' ? ${d}dataArmors : null)
                            : (typeof ${d}dataItems !== 'undefined' ? ${d}dataItems : null);
                    if (!Array.isArray(list)) return '[]';
                    const q = String(query || '').trim().toLowerCase();
                    const maxItems = Math.max(10, Math.min(300, Number(limit) || 120));
                    const out = [];
                    for (let i = 1; i < list.length; i++) {
                        const entry = list[i];
                        if (!entry || !entry.name || !String(entry.name).trim()) continue;
                        const name = String(entry.name).trim();
                        if (q.length > 0 && !(i + ' ' + name).toLowerCase().includes(q)) continue;
                        out.push({
                            id: entry.id || i,
                            kind: k,
                            name: name,
                            owned: Number(${d}gameParty.numItems(entry)) || 0,
                            price: Number(entry.price) || 0
                        });
                        if (out.length >= maxItems) break;
                    }
                    return JSON.stringify(out);
                },
                gainCatalogItem: function(kind, id, delta) {
                    if (typeof ${d}gameParty === 'undefined' || !${d}gameParty) return false;
                    const k = String(kind || 'item').toLowerCase();
                    const list = k === 'weapon'
                        ? (typeof ${d}dataWeapons !== 'undefined' ? ${d}dataWeapons : null)
                        : k === 'armor'
                            ? (typeof ${d}dataArmors !== 'undefined' ? ${d}dataArmors : null)
                            : (typeof ${d}dataItems !== 'undefined' ? ${d}dataItems : null);
                    const entry = Array.isArray(list) ? list[Number(id)] : null;
                    if (!entry) return false;
                    ${d}gameParty.gainItem(entry, Number(delta) || 1);
                    return true;
                },
                listParty: function() {
                    if (typeof ${d}gameParty === 'undefined' || !${d}gameParty) return '[]';
                    const out = [];
                    ${d}gameParty.members().forEach(function(actor) {
                        if (!actor) return;
                        out.push({
                            id: Number(actor.actorId()) || 0,
                            name: String(actor.name() || ''),
                            level: Number(actor.level) || 1,
                            hp: Number(actor.hp) || 0,
                            mhp: Number(actor.mhp) || 1,
                            mp: Number(actor.mp) || 0,
                            mmp: Number(actor.mmp) || 0,
                            atk: Number(actor.atk) || 0,
                            def: Number(actor.def) || 0
                        });
                    });
                    return JSON.stringify(out);
                },
                setActorStat: function(actorId, stat, value) {
                    if (typeof ${d}gameActors === 'undefined' || !${d}gameActors) return false;
                    const actor = ${d}gameActors.actor(Number(actorId));
                    if (!actor) return false;
                    const v = Number(value) || 0;
                    if (stat === 'level') {
                        if (typeof actor.changeLevel === 'function') actor.changeLevel(Math.max(1, Math.min(99, v)), false);
                    } else if (stat === 'atk') {
                        actor.addParam(2, v - actor.atk);
                    } else if (stat === 'def') {
                        actor.addParam(3, v - actor.def);
                    } else if (stat === 'recover') {
                        if (typeof actor.recoverAll === 'function') actor.recoverAll();
                    }
                    return true;
                },
                listMaps: function(query) {
                    if (typeof ${d}dataMapInfos === 'undefined' || !Array.isArray(${d}dataMapInfos)) return '[]';
                    const q = String(query || '').trim().toLowerCase();
                    const out = [];
                    for (let i = 1; i < ${d}dataMapInfos.length; i++) {
                        const info = ${d}dataMapInfos[i];
                        if (!info || !info.name) continue;
                        const name = String(info.name).trim();
                        if (q.length > 0 && !(info.id + ' ' + name).toLowerCase().includes(q)) continue;
                        out.push({ id: Number(info.id) || i, name: name });
                        if (out.length >= 200) break;
                    }
                    return JSON.stringify(out);
                },
                teleport: function(mapId, x, y) {
                    if (typeof ${d}gamePlayer === 'undefined' || !${d}gamePlayer) return false;
                    const mid = Number(mapId) || 1;
                    const tx = Math.max(0, Number(x) || 1);
                    const ty = Math.max(0, Number(y) || 1);
                    ${d}gamePlayer.reserveTransfer(mid, tx, ty, 2, 0);
                    return true;
                },
                saveAnywhere: function() {
                    if (typeof SceneManager === 'undefined' || typeof Scene_Save === 'undefined') return false;
                    if (typeof ${d}gameSystem !== 'undefined' && ${d}gameSystem && typeof ${d}gameSystem.enableSave === 'function') {
                        ${d}gameSystem.enableSave();
                    }
                    SceneManager.push(Scene_Save);
                    return true;
                },
                setGodMode: function(enabled) {
                    installHooks();
                    window.__GMS_GOD_MODE__ = Boolean(enabled);
                    return window.__GMS_GOD_MODE__;
                },
                setOneHitKill: function(enabled) {
                    installHooks();
                    window.__GMS_ONE_HIT_KILL__ = Boolean(enabled);
                    return window.__GMS_ONE_HIT_KILL__;
                },
                setSpeed: function(multiplier) {
                    window.__GMS_SPEED_MULT__ = Math.max(1, Math.min(8, Number(multiplier) || 1));
                    return true;
                },
                setNoClip: function(enabled) {
                    if (typeof ${d}gamePlayer === 'undefined' || !${d}gamePlayer) return false;
                    ${d}gamePlayer.setThrough(Boolean(enabled));
                    return true;
                },
                healParty: function() {
                    if (typeof ${d}gameParty === 'undefined' || !${d}gameParty) return false;
                    ${d}gameParty.members().forEach(function(actor) {
                        if (actor && typeof actor.recoverAll === 'function') actor.recoverAll();
                    });
                    return true;
                },
                dispatchVirtualKey: function(jsKey, jsCode, jsKeyCode, rpgInputName, isDown) {
                    const down = Boolean(isDown);
                    if (typeof Input !== 'undefined' && Input && Input._currentState && rpgInputName) {
                        Input._currentState[rpgInputName] = down;
                    }
                    const evName = down ? 'keydown' : 'keyup';
                    const ev = new KeyboardEvent(evName, {
                        key: jsKey,
                        code: jsCode || jsKey,
                        keyCode: jsKeyCode,
                        which: jsKeyCode,
                        bubbles: true,
                        cancelable: true
                    });
                    try {
                        Object.defineProperty(ev, 'keyCode', { get: function() { return jsKeyCode; } });
                        Object.defineProperty(ev, 'which', { get: function() { return jsKeyCode; } });
                    } catch (_) {}
                    window.dispatchEvent(ev);
                    document.dispatchEvent(ev);
                    const canvas = document.querySelector('canvas');
                    if (canvas) canvas.dispatchEvent(ev);
                    return true;
                }
            };
        })();
        """.trimIndent()
    }
}
