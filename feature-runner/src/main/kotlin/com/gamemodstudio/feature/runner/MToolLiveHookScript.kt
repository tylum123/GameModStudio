package com.gamemodstudio.feature.runner

/**
 * Generates the zero-polling MTool-style JS hook injected into RPG Maker MV/MZ `index.html`.
 *
 * Performance guarantees:
 * - Zero `setInterval` or `requestAnimationFrame` string scans.
 * - Loads `/__gms/translations.json` once into an O(1) `Map<string, string>`.
 * - Patches only RPG Maker text entry points (`Game_Message`, `Window_Base`, `Bitmap`).
 * - Syncs save payloads reliably via localStorage + `/__gms/saves/{slot}`.
 */
object MToolLiveHookScript {

    fun generate(
        translationJsonUrl: String = "/__gms/translations.json",
        initialLiveTranslate: Boolean = true
    ): String = """
        (function() {
            if (window.__GMS_HOOK_INSTALLED__) return;
            window.__GMS_HOOK_INSTALLED__ = true;
            window.__GMS_LIVE_TRANSLATE__ = $initialLiveTranslate;
            window.__GMS_SPEED_MULT__ = 1;

            const __gmsMap = new Map();
            fetch('$translationJsonUrl')
                .then(r => r.ok ? r.json() : {})
                .then(obj => {
                    for (const [k, v] of Object.entries(obj)) {
                        if (typeof v === 'string' && v.length > 0) __gmsMap.set(k, v);
                    }
                })
                .catch(() => {});

            function lookupTranslation(text) {
                if (!window.__GMS_LIVE_TRANSLATE__ || typeof text !== 'string' || text.length === 0) {
                    return text;
                }
                const direct = __gmsMap.get(text);
                if (direct !== undefined) return direct;
                if (text.includes('\n')) {
                    const joined = __gmsMap.get(text.replace(/\r\n/g, '\n'));
                    if (joined !== undefined) return joined;
                }
                return text;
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
                        return _drawText.call(this, lookupTranslation(String(text)), x, y, maxWidth, lineHeight, align);
                    };
                }

                if (typeof StorageManager !== 'undefined' && !StorageManager.__gmsPatched) {
                    StorageManager.__gmsPatched = true;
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
                    const _updateMain = SceneManager.updateMain;
                    if (typeof _updateMain === 'function') {
                        SceneManager.updateMain = function() {
                            const mult = Math.max(1, Math.min(8, Number(window.__GMS_SPEED_MULT__) || 1));
                            for (let i = 0; i < mult; i++) {
                                _updateMain.call(this);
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
                    const gold = (typeof ${'$'}gameParty !== 'undefined' && ${'$'}gameParty) ? ${'$'}gameParty.gold() : 0;
                    const noClip = (typeof ${'$'}gamePlayer !== 'undefined' && ${'$'}gamePlayer) ? Boolean(${'$'}gamePlayer._through) : false;
                    return JSON.stringify({
                        gold: gold,
                        noClip: noClip,
                        speed: window.__GMS_SPEED_MULT__ || 1,
                        liveTranslate: Boolean(window.__GMS_LIVE_TRANSLATE__),
                        dictSize: __gmsMap.size
                    });
                },
                setGold: function(amount) {
                    if (typeof ${'$'}gameParty === 'undefined' || !${'$'}gameParty) return false;
                    const target = Math.max(0, Number(amount) || 0);
                    ${'$'}gameParty._gold = target;
                    return true;
                },
                setVariable: function(id, value) {
                    if (typeof ${'$'}gameVariables === 'undefined' || !${'$'}gameVariables) return false;
                    ${'$'}gameVariables.setValue(Number(id), value);
                    return true;
                },
                setSwitch: function(id, value) {
                    if (typeof ${'$'}gameSwitches === 'undefined' || !${'$'}gameSwitches) return false;
                    ${'$'}gameSwitches.setValue(Number(id), Boolean(value));
                    return true;
                },
                setSpeed: function(multiplier) {
                    window.__GMS_SPEED_MULT__ = Math.max(1, Math.min(8, Number(multiplier) || 1));
                    return true;
                },
                setNoClip: function(enabled) {
                    if (typeof ${'$'}gamePlayer === 'undefined' || !${'$'}gamePlayer) return false;
                    ${'$'}gamePlayer.setThrough(Boolean(enabled));
                    return true;
                },
                healParty: function() {
                    if (typeof ${'$'}gameParty === 'undefined' || !${'$'}gameParty) return false;
                    ${'$'}gameParty.members().forEach(function(actor) {
                        if (actor && typeof actor.recoverAll === 'function') actor.recoverAll();
                    });
                    return true;
                }
            };
        })();
    """.trimIndent()
}
