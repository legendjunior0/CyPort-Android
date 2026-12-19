package com.cyport.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * GTA-inspired third control scheme. It sends the same native mouse / keyboard events as TOUCH,
 * but uses a clean icon HUD and separate, independently editable on-foot / vehicle placements.
 *
 * Vehicle mode is deliberately user-switchable: the current runtime does not expose a reliable
 * vehicle-state callback to Android, so this view does not guess when the player enters a car.
 */
class GtaControlsView(ctx: Context, layout: ControlLayout) :
    EditableControlsView(ctx, ControlLayout.SCHEME_GTA, layout) {

    private companion object {
        const val MODE_GAME = 1
        const val MODE_MENU = 2
        const val MODE_BOTH = 3
        const val POLL_MS = 150L
        const val NUDGE_MS = 500L
        const val KEY_THRESHOLD = 0.38f
        const val LOOK_POINTS_PER_SHORT_SIDE = 600f
    }

    private enum class Action { KEY, MOUSE, WHEEL, PROFILE, GEAR }

    private class HudButton(
        id: String,
        val glyph: String,
        val action: Action,
        val code: Int = 0,
        val gameOnly: Boolean = true,
    ) : Item(id, glyph, 0xFFFFFFFF.toInt(), Shape.CHAMFER_CIRCLE) {
        var pointer = -1
    }

    private val walkStick = StickItem("walk_stick", "MOVE", 0xFFFFFFFF.toInt())
    private val driveStick = StickItem("drive_steer", "STEER", 0xFFFFFFFF.toInt())

    private val walkButtons = listOf(
        HudButton("walk_fire", "●", Action.MOUSE, 0),
        HudButton("walk_aim", "◎", Action.MOUSE, 1),
        HudButton("walk_jump", "↑", Action.KEY, MacKeys.SPACE),
        HudButton("walk_action", "A", Action.KEY, MacKeys.F),
        HudButton("walk_crouch", "↓", Action.KEY, MacKeys.C),
        HudButton("walk_sprint", "»", Action.KEY, MacKeys.SHIFT),
        HudButton("walk_reload", "R", Action.KEY, MacKeys.R),
        HudButton("walk_weapon", "Y", Action.WHEEL),
        HudButton("walk_gadget", "G", Action.KEY, MacKeys.Q),
        HudButton("walk_heal", "+", Action.KEY, MacKeys.X),
        HudButton("walk_map", "M", Action.KEY, MacKeys.M),
        HudButton("walk_inventory", "I", Action.KEY, MacKeys.I),
        HudButton("walk_phone", "P", Action.KEY, MacKeys.T),
        HudButton("walk_scanner", "⌖", Action.KEY, MacKeys.TAB),
        HudButton("walk_pause", "Ⅱ", Action.KEY, MacKeys.ESCAPE, false),
    )

    private val driveButtons = listOf(
        HudButton("drive_accel", "↑", Action.KEY, MacKeys.W),
        HudButton("drive_brake", "↓", Action.KEY, MacKeys.S),
        HudButton("drive_handbrake", "P", Action.KEY, MacKeys.SPACE),
        HudButton("drive_exit", "↗", Action.KEY, MacKeys.F),
        HudButton("drive_map", "M", Action.KEY, MacKeys.M),
        HudButton("drive_phone", "P", Action.KEY, MacKeys.T),
        HudButton("drive_pause", "Ⅱ", Action.KEY, MacKeys.ESCAPE, false),
    )

    private val profileButton = HudButton("profile_switch", "CAR", Action.PROFILE, gameOnly = false)
    private val gearButton = HudButton("settings", "⚙", Action.GEAR, gameOnly = false)

    private var vehicleMode = false
    private var mode = MODE_MENU
    private var lastNudgeMs = 0L
    private val keysDown = HashSet<Int>()

    private fun activeStick(): StickItem = if (vehicleMode) driveStick else walkStick
    private fun activeButtons(): List<HudButton> = if (vehicleMode) driveButtons else walkButtons
    private fun pauseButton(): HudButton = activeButtons().first { it.id.endsWith("_pause") }
    private fun activeItems(): List<Item> =
        listOf(activeStick()) + activeButtons() + listOf(profileButton, gearButton)

    init {
        items.add(walkStick)
        items.add(driveStick)
        items.addAll(walkButtons)
        items.addAll(driveButtons)
        items.add(profileButton)
        items.add(gearButton)
    }

    var onGearTap: (() -> Unit)? = null
    var lookSens = 100
    var toGame: ((Float, Float) -> PointF)? = null

    var active = false
        set(value) {
            if (field == value) return
            field = value
            reset()
            removeCallbacks(poller)
            if (value && isAttachedToWindow) post(poller)
        }

    private fun gamePoint(x: Float, y: Float): PointF =
        toGame?.invoke(x, y) ?: PointF(x / width.coerceAtLeast(1), y / height.coerceAtLeast(1))

    private val poller = object : Runnable {
        override fun run() {
            if (!active) return
            val next = if (CyPortJni.nativeGetCursorMode() == 2) MODE_GAME else MODE_MENU
            if (next != mode) {
                reset()
                mode = next
                invalidate()
            }
            val now = SystemClock.uptimeMillis()
            if (controlsEnabled && !editing && activePointers == 0 && now - lastNudgeMs >= NUDGE_MS) {
                lastNudgeMs = now
                CyPortJni.nativeMouseMove(0f, 0f)
            }
            postDelayed(this, POLL_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) {
            removeCallbacks(poller)
            post(poller)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(poller)
        super.onDetachedFromWindow()
    }

    override fun defaultLayout(w: Float, h: Float, u: Float) {
        // On foot: familiar left-thumb movement, compact utility rail, and a sparse right-side action cluster.
        place(walkStick, 19 * u, h - 25 * u, 13.5f * u)
        place(walkButtons.first { it.id == "walk_map" }, 7 * u, 11 * u, 4.7f * u)
        place(walkButtons.first { it.id == "walk_inventory" }, 7 * u, 22 * u, 4.7f * u)
        place(walkButtons.first { it.id == "walk_phone" }, 7 * u, 33 * u, 4.7f * u)
        place(walkButtons.first { it.id == "walk_scanner" }, 7 * u, 44 * u, 4.7f * u)
        place(walkButtons.first { it.id == "walk_heal" }, 7 * u, 55 * u, 4.7f * u)

        place(walkButtons.first { it.id == "walk_fire" }, w - 11 * u, h - 25 * u, 8.2f * u)
        place(walkButtons.first { it.id == "walk_aim" }, w - 29 * u, h - 14 * u, 5.8f * u)
        place(walkButtons.first { it.id == "walk_jump" }, w - 11 * u, h - 46 * u, 6.2f * u)
        place(walkButtons.first { it.id == "walk_action" }, w - 29 * u, h - 39 * u, 5.7f * u)
        place(walkButtons.first { it.id == "walk_crouch" }, w - 46 * u, h - 27 * u, 5.2f * u)
        place(walkButtons.first { it.id == "walk_sprint" }, 40 * u, h - 49 * u, 5.0f * u)
        place(walkButtons.first { it.id == "walk_reload" }, w - 47 * u, h - 44 * u, 4.8f * u)
        place(walkButtons.first { it.id == "walk_weapon" }, w - 64 * u, h - 17 * u, 4.8f * u)
        place(walkButtons.first { it.id == "walk_gadget" }, w - 64 * u, h - 31 * u, 4.8f * u)
        place(walkButtons.first { it.id == "walk_pause" }, w - 10 * u, 8 * u, 4.5f * u)

        // Driving: steering remains on the left; accelerator and brake are separate right-thumb pedals.
        place(driveStick, 20 * u, h - 25 * u, 13.5f * u)
        place(driveButtons.first { it.id == "drive_map" }, 7 * u, 11 * u, 4.7f * u)
        place(driveButtons.first { it.id == "drive_phone" }, 7 * u, 22 * u, 4.7f * u)
        place(driveButtons.first { it.id == "drive_accel" }, w - 13 * u, h - 29 * u, 8.8f * u)
        place(driveButtons.first { it.id == "drive_brake" }, w - 35 * u, h - 16 * u, 6.5f * u)
        place(driveButtons.first { it.id == "drive_handbrake" }, w - 55 * u, h - 16 * u, 5.5f * u)
        place(driveButtons.first { it.id == "drive_exit" }, w - 13 * u, h - 50 * u, 5.5f * u)
        place(driveButtons.first { it.id == "drive_pause" }, w - 10 * u, 8 * u, 4.5f * u)

        place(profileButton, w - 25 * u, 8 * u, 4.7f * u)
        place(gearButton, w - 40 * u, 8 * u, 4.4f * u)
    }

    override fun onLayoutApplied() {
        val margin = 4 * unit
        systemGestureExclusionRects = activeItems().map {
            Rect(
                (it.cx - it.hw - margin).toInt(),
                (it.cy - it.hh - margin).toInt(),
                (it.cx + it.hw + margin).toInt(),
                (it.cy + it.hh + margin).toInt(),
            )
        }
    }

    override fun editableItems(): List<Item> = activeItems()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF5F7FA.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val promptPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE7EAF0.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    override fun drawControls(canvas: Canvas) {
        if (editing) {
            drawStick(canvas, activeStick())
            for (button in activeButtons()) drawButton(canvas, button)
            drawButton(canvas, profileButton)
            drawButton(canvas, gearButton)
            return
        }

        if (controlsEnabled && mode == MODE_GAME) {
            drawStick(canvas, activeStick())
            for (button in activeButtons()) drawButton(canvas, button)
            drawButton(canvas, profileButton)
            drawPromptBar(canvas)
        } else if (controlsEnabled && mode == MODE_MENU) {
            drawButton(canvas, pauseButton())
        }
        drawButton(canvas, gearButton)

        if (mode == MODE_MENU && cursorX >= 0f && SystemClock.uptimeMillis() < cursorShownUntil) {
            ringPaint.strokeWidth = 0.45f * unit
            ringPaint.color = 0xFFECEFF4.toInt()
            canvas.drawCircle(cursorX, cursorY, 3.0f * unit, ringPaint)
            canvas.drawCircle(cursorX, cursorY, 0.8f * unit, ringPaint)
            postInvalidateDelayed(200L)
        }
    }

    private fun drawButton(canvas: Canvas, button: HudButton) {
        val activePress = button.pressed || button.pointer >= 0
        val radius = button.hw
        fillPaint.color = if (activePress) 0xBBE9EDF3.toInt() else 0x77080B10
        ringPaint.color = if (activePress) 0xFFFFFFFF.toInt() else 0xDDE8ECF2.toInt()
        ringPaint.strokeWidth = maxOf(1.1f * unit, radius * 0.055f)
        canvas.drawCircle(button.cx, button.cy, radius, fillPaint)
        canvas.drawCircle(button.cx, button.cy, radius, ringPaint)

        val glyph = when (button.action) {
            Action.PROFILE -> if (vehicleMode) "W" else "CAR"
            Action.GEAR -> "⚙"
            else -> button.glyph
        }
        iconPaint.textSize = if (glyph.length > 1) radius * 0.56f else radius * 0.95f
        canvas.drawText(glyph, button.cx, button.cy - (iconPaint.ascent() + iconPaint.descent()) / 2f, iconPaint)
    }

    private fun drawStick(canvas: Canvas, stick: StickItem) {
        fillPaint.color = 0x55080B10
        ringPaint.color = 0xBFE8ECF2.toInt()
        ringPaint.strokeWidth = maxOf(1.0f * unit, stick.hw * 0.045f)
        canvas.drawCircle(stick.cx, stick.cy, stick.hw, fillPaint)
        canvas.drawCircle(stick.cx, stick.cy, stick.hw, ringPaint)
        val knob = stick.hw * 0.39f
        val kx = stick.cx + stick.nx * (stick.hw - knob)
        val ky = stick.cy - stick.ny * (stick.hw - knob)
        fillPaint.color = if (stick.pointer >= 0) 0xFFE8EDF2.toInt() else 0x88DDE3EA.toInt()
        ringPaint.color = 0xBFFFFFFF.toInt()
        canvas.drawCircle(kx, ky, knob, fillPaint)
        canvas.drawCircle(kx, ky, knob, ringPaint)
    }

    private fun drawPromptBar(canvas: Canvas) {
        val label = if (vehicleMode) "A  HANDBRAKE      B  EXIT" else "A  ACTION      B  JUMP      X  RELOAD      Y  WEAPON"
        val y = height - 2.6f * unit
        promptPaint.textSize = 2.75f * unit
        val padX = 3.0f * unit
        val boxW = promptPaint.measureText(label) + padX * 2
        val boxH = 5.0f * unit
        val left = (width - boxW) / 2f
        fillPaint.color = 0x66080B10
        canvas.drawRoundRect(left, y - boxH / 2f, left + boxW, y + boxH / 2f, boxH / 2f, boxH / 2f, fillPaint)
        ringPaint.color = 0x558E969F
        ringPaint.strokeWidth = 0.35f * unit
        canvas.drawRoundRect(left, y - boxH / 2f, left + boxW, y + boxH / 2f, boxH / 2f, boxH / 2f, ringPaint)
        canvas.drawText(label, width / 2f, y - (promptPaint.ascent() + promptPaint.descent()) / 2f, promptPaint)
    }

    private var gearPointer = -1
    private var profilePointer = -1
    private var lookPointer = -1
    private var lookX = 0f
    private var lookY = 0f
    private var cursorPointer = -1
    private var cursorButton = -1
    private var scrollPointer = -1
    private var scrollLastY = 0f
    private var scrollAccum = 0f
    private var cursorX = -1f
    private var cursorY = -1f
    private var cursorShownUntil = 0L
    private val keysDown = HashSet<Int>()
    private val buttonsDown = HashSet<Int>()

    private fun lookScale(): Float =
        LOOK_POINTS_PER_SHORT_SIDE / min(width, height).coerceAtLeast(1) * lookSens / 100f

    private fun setKey(code: Int, down: Boolean) {
        if (down) {
            if (keysDown.add(code)) CyPortJni.nativeKey(code, true)
        } else if (keysDown.remove(code)) {
            CyPortJni.nativeKey(code, false)
        }
    }

    private fun updateStickKeys() {
        val stick = activeStick()
        val held = stick.pointer >= 0
        setKey(MacKeys.A, held && stick.nx < -KEY_THRESHOLD)
        setKey(MacKeys.D, held && stick.nx > KEY_THRESHOLD)
        if (!vehicleMode) {
            setKey(MacKeys.W, held && stick.ny > KEY_THRESHOLD)
            setKey(MacKeys.S, held && stick.ny < -KEY_THRESHOLD)
        }
    }

    private fun buttonAt(x: Float, y: Float): HudButton? {
        if (mode == MODE_MENU) {
            val menuControls = listOf(pauseButton(), gearButton)
            return menuControls.lastOrNull { it.pointer < 0 && it.hit(x, y, unit) }
        }
        val all = activeButtons() + profileButton + gearButton
        return all.lastOrNull { it.pointer < 0 && it.hit(x, y, unit * 1.1f) }
    }

    private fun press(button: HudButton, pointer: Int) {
        button.pointer = pointer
        button.pressed = true
        when (button.action) {
            Action.KEY -> setKey(button.code, true)
            Action.MOUSE -> {
                buttonsDown.add(button.code)
                CyPortJni.nativeMouseButton(button.code, true)
            }
            Action.WHEEL -> CyPortJni.nativeMouseScroll(0f, -1f)
            Action.PROFILE, Action.GEAR -> Unit
        }
    }

    private fun release(button: HudButton, x: Float, y: Float) {
        val tapped = button.hit(x, y, unit * 2f)
        button.pointer = -1
        button.pressed = false
        when (button.action) {
            Action.KEY -> setKey(button.code, false)
            Action.MOUSE -> {
                if (buttonsDown.remove(button.code)) CyPortJni.nativeMouseButton(button.code, false)
            }
            Action.GEAR -> if (tapped) onGearTap?.invoke()
            Action.PROFILE -> if (tapped) switchProfile()
            Action.WHEEL -> Unit
        }
    }

    private fun switchProfile() {
        reset()
        vehicleMode = !vehicleMode
        onLayoutApplied()
        invalidate()
    }

    private fun moveCursorTo(x: Float, y: Float) {
        val point = gamePoint(x, y)
        CyPortJni.nativeMouseMoveTo(point.x, point.y)
        cursorX = x
        cursorY = y
        cursorShownUntil = SystemClock.uptimeMillis() + 1400L
    }

    private fun pointerDown(id: Int, x: Float, y: Float) {
        if (gearPointer < 0 && gearButton.hit(x, y, unit)) {
            gearPointer = id
            gearButton.pointer = id
            gearButton.pressed = true
            return
        }
        if (!controlsEnabled) return

        if (mode == MODE_MENU) {
            val pause = pauseButton()
            if (controlsEnabled && pause.pointer < 0 && pause.hit(x, y, unit * 1.1f)) {
                press(pause, id)
                return
            }
        }

        if (mode == MODE_GAME) {
            val stick = activeStick()
            if (stick.pointer < 0 && hypot(x - stick.cx, y - stick.cy) <= stick.hw * 1.5f) {
                stick.pointer = id
                stick.update(x, y)
                updateStickKeys()
                return
            }
            buttonAt(x, y)?.let {
                if (it.action == Action.PROFILE) profilePointer = id
                press(it, id)
                return
            }
            if (lookPointer < 0) {
                lookPointer = id
                lookX = x
                lookY = y
            }
            return
        }

        if (cursorPointer < 0 && scrollPointer < 0) {
            cursorPointer = id
            cursorButton = 0
            moveCursorTo(x, y)
            CyPortJni.nativeMouseButton(0, true)
        } else if (scrollPointer < 0 && cursorPointer >= 0) {
            CyPortJni.nativeMouseButton(0, false)
            cursorButton = -1
            scrollPointer = id
            scrollLastY = y
            scrollAccum = 0f
        }
    }

    private fun pointerMove(ev: MotionEvent, index: Int) {
        val id = ev.getPointerId(index)
        val x = ev.getX(index)
        val y = ev.getY(index)
        if (id == gearPointer) {
            gearButton.pressed = gearButton.hit(x, y, unit * 2f)
            return
        }
        if (id == activeStick().pointer) {
            activeStick().update(x, y)
            updateStickKeys()
            return
        }
        if (id == lookPointer) {
            val scale = lookScale()
            val dx = (x - lookX) * scale
            val dy = (y - lookY) * scale
            lookX = x
            lookY = y
            if (dx != 0f || dy != 0f) CyPortJni.nativeMouseMove(dx, dy)
            return
        }
        if (id == scrollPointer) {
            scrollAccum += y - scrollLastY
            scrollLastY = y
            val step = 4f * unit
            while (abs(scrollAccum) >= step) {
                val direction = if (scrollAccum > 0f) 1f else -1f
                CyPortJni.nativeMouseScroll(0f, direction)
                scrollAccum -= direction * step
            }
            return
        }
        if (id == cursorPointer && cursorButton >= 0) moveCursorTo(x, y)
    }

    private fun pointerUp(id: Int, x: Float, y: Float) {
        if (id == gearPointer) {
            gearPointer = -1
            release(gearButton, x, y)
            return
        }
        if (id == activeStick().pointer) {
            activeStick().release()
            updateStickKeys()
            return
        }
        val button = (activeButtons() + profileButton + gearButton).firstOrNull { it.pointer == id }
        if (button != null) {
            release(button, x, y)
            if (id == profilePointer) profilePointer = -1
            return
        }
        if (id == lookPointer) {
            lookPointer = -1
            return
        }
        if (id == scrollPointer) {
            scrollPointer = -1
            cursorPointer = -1
            return
        }
        if (id == cursorPointer) {
            if (cursorButton >= 0) CyPortJni.nativeMouseButton(cursorButton, false)
            cursorButton = -1
            cursorPointer = -1
        }
    }

    override fun controlTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = ev.actionIndex
                pointerDown(ev.getPointerId(i), ev.getX(i), ev.getY(i))
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until ev.pointerCount) pointerMove(ev, i)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = ev.actionIndex
                pointerUp(ev.getPointerId(i), ev.getX(i), ev.getY(i))
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
    }

    override fun reset() {
        for (key in keysDown.toList()) setKey(key, false)
        for (button in buttonsDown.toList()) {
            CyPortJni.nativeMouseButton(button, false)
            buttonsDown.remove(button)
        }
        if (cursorButton >= 0) {
            CyPortJni.nativeMouseButton(cursorButton, false)
            cursorButton = -1
        }
        for (button in walkButtons + driveButtons + profileButton + gearButton) {
            button.pressed = false
            button.pointer = -1
        }
        walkStick.release()
        driveStick.release()
        gearPointer = -1
        profilePointer = -1
        lookPointer = -1
        cursorPointer = -1
        cursorButton = -1
        scrollPointer = -1
        invalidate()
    }
}
