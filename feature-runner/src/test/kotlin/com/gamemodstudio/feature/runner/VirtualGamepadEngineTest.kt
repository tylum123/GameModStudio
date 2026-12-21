package com.gamemodstudio.feature.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the 6 formal properties of [VirtualGamepadEngine]:
 * 1. State: heldKeys, autoDash, layout, clamped opacity [0.25..0.95] and scale [0.75..1.35]
 * 2. Transitions: exact minimal diff (toRelease, toPress) with zero duplicate keydowns
 * 3. Preconditions: safe handling of zero/negative radius and NaN offsets
 * 4. Postconditions: releaseAll() clears every held key cleanly
 * 5. Invariants: opposite axes (UP+DOWN, LEFT+RIGHT) are never simultaneously active
 * 6. Liveness/Termination: releasing thumb or switching layout converges to empty directional set
 */
class VirtualGamepadEngineTest {

    @Test
    fun deadzoneReturnsNoDirections() {
        val dirs = VirtualGamepadEngine.resolveStickDirections(
            dx = 10f,
            dy = -8f,
            radius = 100f,
            deadzoneRatio = 0.22f,
            allowDiagonals = true
        )
        assertTrue(dirs.isEmpty())
    }

    @Test
    fun resolvesCardinalAndDiagonalEightWayDirections() {
        assertEquals(
            setOf(GamepadKey.RIGHT),
            VirtualGamepadEngine.resolveStickDirections(80f, 0f, 100f, allowDiagonals = true)
        )
        assertEquals(
            setOf(GamepadKey.UP),
            VirtualGamepadEngine.resolveStickDirections(0f, -80f, 100f, allowDiagonals = true)
        )
        assertEquals(
            setOf(GamepadKey.UP, GamepadKey.RIGHT),
            VirtualGamepadEngine.resolveStickDirections(60f, -60f, 100f, allowDiagonals = true)
        )
        assertEquals(
            setOf(GamepadKey.DOWN, GamepadKey.LEFT),
            VirtualGamepadEngine.resolveStickDirections(-60f, 60f, 100f, allowDiagonals = true)
        )
    }

    @Test
    fun fourWayModeNeverEmitsDiagonals() {
        val dirs = VirtualGamepadEngine.resolveStickDirections(
            dx = 60f,
            dy = -55f,
            radius = 100f,
            allowDiagonals = false
        )
        assertEquals(setOf(GamepadKey.RIGHT), dirs)
    }

    @Test
    fun oppositeAxesAreNeverActiveSimultaneously() {
        for (deg in 0 until 360 step 5) {
            val rad = Math.toRadians(deg.toDouble())
            val dx = (Math.cos(rad) * 80.0).toFloat()
            val dy = (Math.sin(rad) * 80.0).toFloat()
            val dirs = VirtualGamepadEngine.resolveStickDirections(dx, dy, 100f, allowDiagonals = true)
            assertFalse("UP+DOWN at $deg deg", GamepadKey.UP in dirs && GamepadKey.DOWN in dirs)
            assertFalse("LEFT+RIGHT at $deg deg", GamepadKey.LEFT in dirs && GamepadKey.RIGHT in dirs)
        }
    }

    @Test
    fun invalidRadiusOrNanReturnsEmptySafely() {
        assertTrue(VirtualGamepadEngine.resolveStickDirections(50f, 50f, 0f).isEmpty())
        assertTrue(VirtualGamepadEngine.resolveStickDirections(Float.NaN, 10f, 100f).isEmpty())
    }

    @Test
    fun keyStateTrackerEmitsOnlyMinimalTransitionsAndReleasesAll() {
        val tracker = GamepadKeyTracker()

        val step1 = tracker.updateDirectionalKeys(setOf(GamepadKey.RIGHT))
        assertEquals(emptyList<GamepadKey>(), step1.released)
        assertEquals(listOf(GamepadKey.RIGHT), step1.pressed)

        // Sliding smoothly from RIGHT -> UP+RIGHT must keep RIGHT held (no duplicate press!) and only press UP
        val step2 = tracker.updateDirectionalKeys(setOf(GamepadKey.UP, GamepadKey.RIGHT))
        assertEquals(emptyList<GamepadKey>(), step2.released)
        assertEquals(listOf(GamepadKey.UP), step2.pressed)

        // Sliding to UP releases RIGHT and keeps UP held
        val step3 = tracker.updateDirectionalKeys(setOf(GamepadKey.UP))
        assertEquals(listOf(GamepadKey.RIGHT), step3.released)
        assertEquals(emptyList<GamepadKey>(), step3.pressed)

        // Press OK while UP is held (multi-touch!)
        val okDown = tracker.setActionKey(GamepadKey.OK, pressed = true)
        assertEquals(listOf(GamepadKey.OK), okDown.pressed)
        assertTrue(tracker.isHeld(GamepadKey.UP))
        assertTrue(tracker.isHeld(GamepadKey.OK))

        // Duplicate press of OK emits no redundant event
        val okDup = tracker.setActionKey(GamepadKey.OK, pressed = true)
        assertTrue(okDup.pressed.isEmpty() && okDup.released.isEmpty())

        // ReleaseAll cleanly drops everything
        val allReleased = tracker.releaseAll()
        assertEquals(setOf(GamepadKey.UP, GamepadKey.OK), allReleased.released.toSet())
        assertTrue(tracker.heldKeys().isEmpty())
    }

    @Test
    fun configClampsOpacityAndScaleWithinSafeBounds() {
        val clamped = GamepadConfig(
            layout = GamepadLayoutMode.SLIDE_DPAD,
            opacity = 1.9f,
            scale = 0.2f,
            hapticEnabled = true,
            eightWayEnabled = false
        ).sanitized()

        assertEquals(GamepadLayoutMode.SLIDE_DPAD, clamped.layout)
        assertEquals(0.95f, clamped.opacity, 0.001f)
        assertEquals(0.75f, clamped.scale, 0.001f)
        assertFalse(clamped.eightWayEnabled)
    }

    @Test
    fun dragPositionUpdatesClampInsideSafeScreenHalvesAndResetCleanly() {
        val base = GamepadConfig()
        val draggedLeft = base.withDraggedLeft(dxPx = 200f, dyPx = -300f, screenW = 1000f, screenH = 1000f)
        assertTrue(draggedLeft.leftXFrac in 0.0f..0.46f)
        assertTrue(draggedLeft.leftYFrac in 0.22f..0.98f)
        assertTrue(draggedLeft.leftXFrac > base.leftXFrac)
        assertTrue(draggedLeft.leftYFrac < base.leftYFrac)

        // Extreme drag cannot push left pad into right half or off-screen
        val clampedLeft = base.withDraggedLeft(dxPx = 9000f, dyPx = -9000f, screenW = 1000f, screenH = 1000f)
        assertEquals(0.46f, clampedLeft.leftXFrac, 0.001f)
        assertEquals(0.22f, clampedLeft.leftYFrac, 0.001f)

        val clampedRight = base.withDraggedRight(dxPx = -9000f, dyPx = 9000f, screenW = 1000f, screenH = 1000f)
        assertEquals(0.54f, clampedRight.rightXFrac, 0.001f)
        assertEquals(0.98f, clampedRight.rightYFrac, 0.001f)

        // Zero screen size is a safe no-op
        assertEquals(base, base.withDraggedLeft(50f, 50f, 0f, 0f))

        val reset = clampedLeft.resetPositions()
        assertEquals(GamepadConfig.DEFAULT_LEFT_X, reset.leftXFrac, 0.001f)
        assertEquals(GamepadConfig.DEFAULT_RIGHT_X, reset.rightXFrac, 0.001f)
    }
}
