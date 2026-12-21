package com.gamemodstudio.feature.runner

import android.content.Context
import android.view.KeyEvent
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Multi-layout virtual gamepad modes inspired by JoiPlay JoiPad, VirtualJoystick, and RetroPad.
 */
enum class GamepadLayoutMode(
    val displayName: String,
    val description: String
) {
    ANALOG_STICK("Cần gạt Analog", "Trượt 360° siêu mượt + cụm nút phải"),
    SLIDE_DPAD("D-Pad Vuốt Trượt", "Chữ thập liền khối 8 hướng không khựng"),
    COMPACT_RPG("RPG Gọn", "Chỉ giữ OK / ESC / SHIFT góc phải"),
    HIDDEN("Ẩn tay cầm", "Chơi chạm trực tiếp toàn màn hình")
}

/**
 * Unified key mapping bridging Android KeyEvent, Web/SDL2 KeyboardEvent, and RPG Maker `Input._currentState`.
 */
enum class GamepadKey(
    val androidKeyCode: Int,
    val jsKey: String,
    val jsCode: String,
    val jsKeyCode: Int,
    val rpgInputName: String
) {
    UP(KeyEvent.KEYCODE_DPAD_UP, "ArrowUp", "ArrowUp", 38, "up"),
    DOWN(KeyEvent.KEYCODE_DPAD_DOWN, "ArrowDown", "ArrowDown", 40, "down"),
    LEFT(KeyEvent.KEYCODE_DPAD_LEFT, "ArrowLeft", "ArrowLeft", 37, "left"),
    RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT, "ArrowRight", "ArrowRight", 39, "right"),
    OK(KeyEvent.KEYCODE_ENTER, "Enter", "Enter", 13, "ok"),
    CANCEL(KeyEvent.KEYCODE_ESCAPE, "Escape", "Escape", 27, "escape"),
    SHIFT(KeyEvent.KEYCODE_SHIFT_LEFT, "Shift", "ShiftLeft", 16, "shift"),
    KEY_Z(KeyEvent.KEYCODE_Z, "z", "KeyZ", 90, "ok"),
    KEY_X(KeyEvent.KEYCODE_X, "x", "KeyX", 88, "cancel"),
    KEY_C(KeyEvent.KEYCODE_C, "c", "KeyC", 67, "menu"),
    KEY_F12(KeyEvent.KEYCODE_F12, "F12", "F12", 123, "");

    val isDirectional: Boolean
        get() = this == UP || this == DOWN || this == LEFT || this == RIGHT
}

data class GamepadConfig(
    val layout: GamepadLayoutMode = GamepadLayoutMode.ANALOG_STICK,
    val opacity: Float = 0.72f,
    val scale: Float = 1.0f,
    val hapticEnabled: Boolean = true,
    val eightWayEnabled: Boolean = true,
    val leftXFrac: Float = DEFAULT_LEFT_X,
    val leftYFrac: Float = DEFAULT_LEFT_Y,
    val rightXFrac: Float = DEFAULT_RIGHT_X,
    val rightYFrac: Float = DEFAULT_RIGHT_Y
) {
    fun sanitized(): GamepadConfig = copy(
        opacity = opacity.coerceIn(MIN_OPACITY, MAX_OPACITY),
        scale = scale.coerceIn(MIN_SCALE, MAX_SCALE),
        leftXFrac = leftXFrac.coerceIn(MIN_LEFT_X, MAX_LEFT_X),
        leftYFrac = leftYFrac.coerceIn(MIN_Y, MAX_Y),
        rightXFrac = rightXFrac.coerceIn(MIN_RIGHT_X, MAX_RIGHT_X),
        rightYFrac = rightYFrac.coerceIn(MIN_Y, MAX_Y)
    )

    fun withDraggedLeft(dxPx: Float, dyPx: Float, screenW: Float, screenH: Float): GamepadConfig {
        if (!dxPx.isFinite() || !dyPx.isFinite() || screenW <= 0f || screenH <= 0f) return this
        return copy(
            leftXFrac = (leftXFrac + dxPx / screenW).coerceIn(MIN_LEFT_X, MAX_LEFT_X),
            leftYFrac = (leftYFrac + dyPx / screenH).coerceIn(MIN_Y, MAX_Y)
        )
    }

    fun withDraggedRight(dxPx: Float, dyPx: Float, screenW: Float, screenH: Float): GamepadConfig {
        if (!dxPx.isFinite() || !dyPx.isFinite() || screenW <= 0f || screenH <= 0f) return this
        return copy(
            rightXFrac = (rightXFrac + dxPx / screenW).coerceIn(MIN_RIGHT_X, MAX_RIGHT_X),
            rightYFrac = (rightYFrac + dyPx / screenH).coerceIn(MIN_Y, MAX_Y)
        )
    }

    fun resetPositions(): GamepadConfig = copy(
        leftXFrac = DEFAULT_LEFT_X,
        leftYFrac = DEFAULT_LEFT_Y,
        rightXFrac = DEFAULT_RIGHT_X,
        rightYFrac = DEFAULT_RIGHT_Y
    )

    companion object {
        const val MIN_OPACITY = 0.25f
        const val MAX_OPACITY = 0.95f
        const val MIN_SCALE = 0.75f
        const val MAX_SCALE = 1.35f

        const val DEFAULT_LEFT_X = 0.04f
        const val DEFAULT_LEFT_Y = 0.96f
        const val DEFAULT_RIGHT_X = 0.96f
        const val DEFAULT_RIGHT_Y = 0.96f

        const val MIN_LEFT_X = 0.0f
        const val MAX_LEFT_X = 0.46f
        const val MIN_RIGHT_X = 0.54f
        const val MAX_RIGHT_X = 1.0f
        const val MIN_Y = 0.22f
        const val MAX_Y = 0.98f
    }
}

data class GamepadKeyDiff(
    val released: List<GamepadKey>,
    val pressed: List<GamepadKey>
)

/**
 * Pure angle-to-direction resolver for smooth Analog Joystick and Continuous Slide D-Pad.
 *
 * Guarantees:
 * - Zero opposite-axis emission (`UP`+`DOWN` and `LEFT`+`RIGHT` are mutually exclusive).
 * - Deadzone filtering to prevent accidental drift near center.
 * - Safe NaN / zero-radius handling.
 */
object VirtualGamepadEngine {

    fun resolveStickDirections(
        dx: Float,
        dy: Float,
        radius: Float,
        deadzoneRatio: Float = 0.22f,
        allowDiagonals: Boolean = true
    ): Set<GamepadKey> {
        if (!dx.isFinite() || !dy.isFinite() || !radius.isFinite() || radius <= 0f) {
            return emptySet()
        }
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val deadzone = radius * deadzoneRatio.coerceIn(0f, 0.9f)
        if (dist < deadzone) return emptySet()

        // Angle in degrees in [0, 360): 0 = RIGHT, 90 = DOWN, 180 = LEFT, 270 = UP
        var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        if (deg < 0.0) deg += 360.0

        return if (allowDiagonals) {
            // 8 sectors of 45 degrees each (22.5 deg half-sector)
            when {
                deg < 22.5 || deg >= 337.5 -> setOf(GamepadKey.RIGHT)
                deg < 67.5 -> setOf(GamepadKey.RIGHT, GamepadKey.DOWN)
                deg < 112.5 -> setOf(GamepadKey.DOWN)
                deg < 157.5 -> setOf(GamepadKey.DOWN, GamepadKey.LEFT)
                deg < 202.5 -> setOf(GamepadKey.LEFT)
                deg < 247.5 -> setOf(GamepadKey.LEFT, GamepadKey.UP)
                deg < 292.5 -> setOf(GamepadKey.UP)
                else -> setOf(GamepadKey.UP, GamepadKey.RIGHT)
            }
        } else {
            // 4 cardinal sectors of 90 degrees each
            when {
                deg < 45.0 || deg >= 315.0 -> setOf(GamepadKey.RIGHT)
                deg < 135.0 -> setOf(GamepadKey.DOWN)
                deg < 225.0 -> setOf(GamepadKey.LEFT)
                else -> setOf(GamepadKey.UP)
            }
        }
    }
}

/**
 * Tracks live held keys across multi-touch pointers and emits only minimal state transitions
 * (no redundant keydown spam, zero stuck keys on release or layout switch).
 */
class GamepadKeyTracker {

    private val directionalHeld = linkedSetOf<GamepadKey>()
    private val actionHeld = linkedSetOf<GamepadKey>()

    fun updateDirectionalKeys(target: Set<GamepadKey>): GamepadKeyDiff {
        val cleanTarget = target.filterTo(linkedSetOf()) { it.isDirectional }
        val toRelease = directionalHeld.filter { it !in cleanTarget }
        val toPress = cleanTarget.filter { it !in directionalHeld }
        directionalHeld.clear()
        directionalHeld.addAll(cleanTarget)
        return GamepadKeyDiff(released = toRelease, pressed = toPress)
    }

    fun setActionKey(key: GamepadKey, pressed: Boolean): GamepadKeyDiff {
        if (key.isDirectional) return GamepadKeyDiff(emptyList(), emptyList())
        return if (pressed) {
            if (actionHeld.add(key)) {
                GamepadKeyDiff(released = emptyList(), pressed = listOf(key))
            } else {
                GamepadKeyDiff(emptyList(), emptyList())
            }
        } else {
            if (actionHeld.remove(key)) {
                GamepadKeyDiff(released = listOf(key), pressed = emptyList())
            } else {
                GamepadKeyDiff(emptyList(), emptyList())
            }
        }
    }

    fun releaseAll(): GamepadKeyDiff {
        val all = (directionalHeld + actionHeld).toList()
        directionalHeld.clear()
        actionHeld.clear()
        return GamepadKeyDiff(released = all, pressed = emptyList())
    }

    fun isHeld(key: GamepadKey): Boolean = key in directionalHeld || key in actionHeld

    fun heldKeys(): Set<GamepadKey> = directionalHeld + actionHeld
}

object GamepadPreferencesStore {

    private const val PREF_NAME = "gms_runner_gamepad"
    private const val KEY_LAYOUT = "layout"
    private const val KEY_OPACITY = "opacity"
    private const val KEY_SCALE = "scale"
    private const val KEY_HAPTIC = "haptic"
    private const val KEY_EIGHT_WAY = "eight_way"
    private const val KEY_LEFT_X = "left_x_frac"
    private const val KEY_LEFT_Y = "left_y_frac"
    private const val KEY_RIGHT_X = "right_x_frac"
    private const val KEY_RIGHT_Y = "right_y_frac"

    fun load(context: Context): GamepadConfig {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val layoutName = prefs.getString(KEY_LAYOUT, GamepadLayoutMode.ANALOG_STICK.name)
        val layout = runCatching { GamepadLayoutMode.valueOf(layoutName.orEmpty()) }
            .getOrDefault(GamepadLayoutMode.ANALOG_STICK)
        return GamepadConfig(
            layout = layout,
            opacity = prefs.getFloat(KEY_OPACITY, 0.72f),
            scale = prefs.getFloat(KEY_SCALE, 1.0f),
            hapticEnabled = prefs.getBoolean(KEY_HAPTIC, true),
            eightWayEnabled = prefs.getBoolean(KEY_EIGHT_WAY, true),
            leftXFrac = prefs.getFloat(KEY_LEFT_X, GamepadConfig.DEFAULT_LEFT_X),
            leftYFrac = prefs.getFloat(KEY_LEFT_Y, GamepadConfig.DEFAULT_LEFT_Y),
            rightXFrac = prefs.getFloat(KEY_RIGHT_X, GamepadConfig.DEFAULT_RIGHT_X),
            rightYFrac = prefs.getFloat(KEY_RIGHT_Y, GamepadConfig.DEFAULT_RIGHT_Y)
        ).sanitized()
    }

    fun save(context: Context, config: GamepadConfig) {
        val clean = config.sanitized()
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAYOUT, clean.layout.name)
            .putFloat(KEY_OPACITY, clean.opacity)
            .putFloat(KEY_SCALE, clean.scale)
            .putBoolean(KEY_HAPTIC, clean.hapticEnabled)
            .putBoolean(KEY_EIGHT_WAY, clean.eightWayEnabled)
            .putFloat(KEY_LEFT_X, clean.leftXFrac)
            .putFloat(KEY_LEFT_Y, clean.leftYFrac)
            .putFloat(KEY_RIGHT_X, clean.rightXFrac)
            .putFloat(KEY_RIGHT_Y, clean.rightYFrac)
            .apply()
    }
}
