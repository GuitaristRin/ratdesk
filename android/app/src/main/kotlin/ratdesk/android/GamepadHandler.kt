package ratdesk.android

import android.annotation.SuppressLint
import android.hardware.input.InputManager
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Xbox / 标准游戏手柄检测、热插拔槽位管理、按键/摇杆/扳机采集与震动反馈。
 *
 * - 支持蓝牙 / USB-OTG 的 Xbox One / Series / 360 及兼容 XInput 手柄（最多 4 路槽位 0..3）。
 * - 统一输出标准 XUSB / XInput 格式：
 *     buttons: XUSB_GAMEPAD_* 16 位掩码
 *     lt / rt: 0..255（自动兼容 [0,1] 与 [-1,1] 轴区间及数字 L2/R2 兜底）
 *     lx / ly / rx / ry: -32768..32767（ly/ry 已反转为向上为正，对齐 Windows XInput）
 * - 自动处理安卓上 Xbox 手柄的常见怪癖：View 键报 KEYCODE_BACK、十字键同时报 HAT 与 DPAD、
 *   右摇杆报 Z/RZ 或 RX/RY、扳机报 LTRIGGER/BRAKE 与 RTRIGGER/GAS。
 */
class GamepadHandler(private val sink: Sink) {

    interface Sink {
        fun onGamepadAdd(slot: Int, name: String)
        fun onGamepadRemove(slot: Int)
        fun onGamepadState(
            slot: Int, buttons: Int, lt: Int, rt: Int, lx: Int, ly: Int, rx: Int, ry: Int
        )
    }

    data class SyncDiff(val addedNames: List<String>, val removedCount: Int, val totalCount: Int)

    private class PadSlot(val slot: Int, val deviceId: Int, val name: String) {
        var btnMask = 0          // A/B/X/Y/LB/RB/Start/Back/Guide/L3/R3
        var dpadKeyMask = 0      // 来自 KEYCODE_DPAD_*
        var hatMask = 0          // 来自 AXIS_HAT_X/Y
        var digitalLt = false
        var digitalRt = false
        var hasAnalogLt = false
        var hasAnalogRt = false
        var lt = 0
        var rt = 0
        var lx = 0
        var ly = 0
        var rx = 0
        var ry = 0

        // 上一次发送给服务端的快照，避免静止时刷包
        var lastButtons = -1
        var lastLt = -1
        var lastRt = -1
        var lastLx = Int.MIN_VALUE
        var lastLy = Int.MIN_VALUE
        var lastRx = Int.MIN_VALUE
        var lastRy = Int.MIN_VALUE

        fun effectiveButtons(): Int = (btnMask or dpadKeyMask or hatMask) and 0xFFFF
        fun effectiveLt(): Int = if (hasAnalogLt) lt else if (digitalLt) 255 else 0
        fun effectiveRt(): Int = if (hasAnalogRt) rt else if (digitalRt) 255 else 0

        fun resetState() {
            btnMask = 0; dpadKeyMask = 0; hatMask = 0
            digitalLt = false; digitalRt = false
            lt = 0; rt = 0; lx = 0; ly = 0; rx = 0; ry = 0
            lastButtons = -1; lastLt = -1; lastRt = -1
            lastLx = Int.MIN_VALUE; lastLy = Int.MIN_VALUE
            lastRx = Int.MIN_VALUE; lastRy = Int.MIN_VALUE
        }
    }

    private val byDevice = HashMap<Int, PadSlot>()   // deviceId -> PadSlot
    private val bySlot = arrayOfNulls<PadSlot>(MAX_SLOTS)

    val connectedCount: Int
        get() = byDevice.size

    fun connectedNames(): List<String> =
        bySlot.filterNotNull().map { it.name }

    /** 扫描当前系统输入设备，同步手柄接入/拔出状态。 */
    fun syncDevices(im: InputManager): SyncDiff {
        val aliveIds = HashSet<Int>()
        val added = ArrayList<String>()
        for (id in im.inputDeviceIds) {
            val dev = im.getInputDevice(id) ?: continue
            if (!isGamepadDevice(dev)) continue
            aliveIds.add(id)
            if (id !in byDevice) {
                val p = allocateSlot(id, dev.name ?: "Xbox Controller")
                if (p != null) {
                    added.add(p.name)
                    sink.onGamepadAdd(p.slot, p.name)
                }
            }
        }
        var removed = 0
        for (id in byDevice.keys.toList()) {
            if (id !in aliveIds) {
                val p = byDevice.remove(id) ?: continue
                bySlot[p.slot] = null
                cancelRumbleForDevice(id)
                sink.onGamepadRemove(p.slot)
                removed++
            }
        }
        return SyncDiff(added, removed, byDevice.size)
    }

    /** 会话首次连上或重连成功后调用：把当前已接入的手柄通知给新服务端会话。 */
    fun announceAll() {
        for (p in bySlot) {
            if (p != null) {
                sink.onGamepadAdd(p.slot, p.name)
                p.resetState()
            }
        }
    }

    /** 失焦 / 切后台时重置本地状态并停震（服务端 release 会同步清零虚拟手柄）。 */
    fun resetAll() {
        for (p in bySlot) {
            if (p != null) {
                p.resetState()
                cancelRumbleForDevice(p.deviceId)
            }
        }
    }

    private fun allocateSlot(deviceId: Int, name: String): PadSlot? {
        byDevice[deviceId]?.let { return it }
        for (s in 0 until MAX_SLOTS) {
            if (bySlot[s] == null) {
                val p = PadSlot(s, deviceId, name)
                bySlot[s] = p
                byDevice[deviceId] = p
                return p
            }
        }
        return null
    }

    private fun ensureSlot(deviceId: Int, dev: InputDevice?): PadSlot? {
        byDevice[deviceId]?.let { return it }
        if (dev == null || !isGamepadDevice(dev)) return null
        val p = allocateSlot(deviceId, dev.name ?: "Xbox Controller") ?: return null
        sink.onGamepadAdd(p.slot, p.name)
        return p
    }

    private fun isGamepadKeyEvent(ev: KeyEvent): Boolean {
        if (ev.deviceId in byDevice) return true
        if (ev.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
            ev.isFromSource(InputDevice.SOURCE_JOYSTICK)) return true
        val dev = ev.device ?: return false
        return isGamepadDevice(dev)
    }

    /** 处理手柄按键事件（返回 true 表示已消费，避免误触发系统返回或 UI 焦点切换）。 */
    fun onKeyEvent(ev: KeyEvent): Boolean {
        if (!isGamepadKeyEvent(ev)) return false
        val kc = ev.keyCode
        val down = ev.action == KeyEvent.ACTION_DOWN
        val up = ev.action == KeyEvent.ACTION_UP
        if (!down && !up) return false

        // 仅拦截手柄相关按键，若存在复合设备则放行普通字母键
        val bit = keyCodeToXusbBit(kc)
        val dpadBit = keyCodeToDpadBit(kc)
        val isL2 = kc == KeyEvent.KEYCODE_BUTTON_L2
        val isR2 = kc == KeyEvent.KEYCODE_BUTTON_R2
        val isCenter = kc == KeyEvent.KEYCODE_DPAD_CENTER
        if (bit == 0 && dpadBit == 0 && !isL2 && !isR2 && !isCenter) {
            return false
        }
        if (down && ev.repeatCount > 0) return true

        val p = ensureSlot(ev.deviceId, ev.device) ?: return true
        when {
            bit != 0 -> {
                p.btnMask = if (down) (p.btnMask or bit) else (p.btnMask and bit.inv())
            }
            dpadBit != 0 -> {
                p.dpadKeyMask = if (down) (p.dpadKeyMask or dpadBit) else (p.dpadKeyMask and dpadBit.inv())
            }
            isL2 -> p.digitalLt = down
            isR2 -> p.digitalRt = down
        }
        emitIfChanged(p)
        return true
    }

    /** 处理手柄模拟摇杆、扳机与十字键 HAT 轴事件。 */
    fun onGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_MOVE) return false
        val fromPad = ev.deviceId in byDevice ||
            ev.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
            ev.isFromSource(InputDevice.SOURCE_GAMEPAD)
        if (!fromPad) return false

        val dev = ev.device
        val p = ensureSlot(ev.deviceId, dev) ?: return true
        val src = ev.source

        // 左摇杆（Android Y 向下为正 → 取反转为 XInput 向上为正）
        val lxF = readStickAxis(ev, dev, src, MotionEvent.AXIS_X)
        val lyF = readStickAxis(ev, dev, src, MotionEvent.AXIS_Y)
        p.lx = toStickShort(lxF)
        p.ly = toStickShort(-lyF)

        // 右摇杆：标准 Xbox 走 AXIS_Z / AXIS_RZ，部分 USB/第三方走 AXIS_RX / AXIS_RY
        val hasZ = dev?.getMotionRange(MotionEvent.AXIS_Z, src) != null ||
            dev?.getMotionRange(MotionEvent.AXIS_RZ, src) != null
        val rxAxis = if (hasZ) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX
        val ryAxis = if (hasZ) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY
        val rxF = readStickAxis(ev, dev, src, rxAxis)
        val ryF = readStickAxis(ev, dev, src, ryAxis)
        p.rx = toStickShort(rxF)
        p.ry = toStickShort(-ryF)

        // 左右扳机：Xbox 蓝牙常报 BRAKE/GAS，有线/部分手柄报 LTRIGGER/RTRIGGER
        val ltVal = readTriggerPair(ev, dev, src, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)
        if (ltVal >= 0) {
            p.hasAnalogLt = true
            p.lt = ltVal
        }
        val rtVal = readTriggerPair(ev, dev, src, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)
        if (rtVal >= 0) {
            p.hasAnalogRt = true
            p.rt = rtVal
        }

        // 十字键 HAT
        val hx = ev.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = ev.getAxisValue(MotionEvent.AXIS_HAT_Y)
        var hm = 0
        if (hx < -0.5f) hm = hm or XUSB_DPAD_LEFT
        else if (hx > 0.5f) hm = hm or XUSB_DPAD_RIGHT
        if (hy < -0.5f) hm = hm or XUSB_DPAD_UP
        else if (hy > 0.5f) hm = hm or XUSB_DPAD_DOWN
        p.hatMask = hm

        emitIfChanged(p)
        return true
    }

    /** 接收远端 PC 游戏发回的 Xbox 震动强度（0..255），驱动安卓上的手柄马达。 */
    @SuppressLint("NewApi")
    fun applyRumble(slot: Int, largeMotor: Int, smallMotor: Int) {
        if (slot !in 0 until MAX_SLOTS) return
        val p = bySlot[slot] ?: return
        val dev = InputDevice.getDevice(p.deviceId) ?: return
        val lm = largeMotor.coerceIn(0, 255)
        val sm = smallMotor.coerceIn(0, 255)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = dev.vibratorManager
                val ids = vm.vibratorIds
                if (ids.isEmpty()) return
                if (lm == 0 && sm == 0) {
                    vm.cancel()
                    return
                }
                val builder = CombinedVibration.startParallel()
                var added = false
                if (ids.size >= 2) {
                    if (lm > 0) {
                        builder.addVibrator(ids[0], VibrationEffect.createOneShot(1200L, lm))
                        added = true
                    }
                    if (sm > 0) {
                        builder.addVibrator(ids[1], VibrationEffect.createOneShot(1200L, sm))
                        added = true
                    }
                } else {
                    val amp = maxOf(lm, sm)
                    if (amp > 0) {
                        builder.addVibrator(ids[0], VibrationEffect.createOneShot(1200L, amp))
                        added = true
                    }
                }
                if (added) vm.vibrate(builder.combine()) else vm.cancel()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                val v = dev.vibrator
                if (!v.hasVibrator()) return
                val amp = maxOf(lm, sm)
                if (amp == 0) v.cancel()
                else v.vibrate(VibrationEffect.createOneShot(1200L, amp))
            }
        }
    }

    @SuppressLint("NewApi")
    private fun cancelRumbleForDevice(deviceId: Int) {
        val dev = InputDevice.getDevice(deviceId) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dev.vibratorManager.cancel()
            } else {
                @Suppress("DEPRECATION")
                val v = dev.vibrator
                if (v.hasVibrator()) v.cancel()
            }
        }
    }

    private fun emitIfChanged(p: PadSlot) {
        val b = p.effectiveButtons()
        val lt = p.effectiveLt()
        val rt = p.effectiveRt()
        if (b == p.lastButtons && lt == p.lastLt && rt == p.lastRt &&
            p.lx == p.lastLx && p.ly == p.lastLy && p.rx == p.lastRx && p.ry == p.lastRy
        ) {
            return
        }
        p.lastButtons = b
        p.lastLt = lt; p.lastRt = rt
        p.lastLx = p.lx; p.lastLy = p.ly
        p.lastRx = p.rx; p.lastRy = p.ry
        sink.onGamepadState(p.slot, b, lt, rt, p.lx, p.ly, p.rx, p.ry)
    }

    private fun readStickAxis(ev: MotionEvent, dev: InputDevice?, src: Int, axis: Int): Float {
        val raw = ev.getAxisValue(axis)
        val range = dev?.getMotionRange(axis, src)
        val dz = (range?.flat ?: 0f).coerceIn(0.06f, 0.16f)
        val a = abs(raw)
        if (a <= dz) return 0f
        return (sign(raw) * ((a - dz) / (1f - dz))).coerceIn(-1f, 1f)
    }

    private fun readTriggerPair(
        ev: MotionEvent, dev: InputDevice?, src: Int, axis1: Int, axis2: Int
    ): Int {
        var found = false
        var best = 0f
        for (ax in intArrayOf(axis1, axis2)) {
            val range = dev?.getMotionRange(ax, src)
            if (range != null) {
                found = true
                val raw = ev.getAxisValue(ax)
                val norm = if (range.min < -0.5f && range.range > 0.01f) {
                    ((raw - range.min) / range.range).coerceIn(0f, 1f)
                } else {
                    raw.coerceIn(0f, 1f)
                }
                if (norm > best) best = norm
            }
        }
        if (!found) return -1
        return (best * 255f).roundToInt().coerceIn(0, 255)
    }

    private fun toStickShort(v: Float): Int {
        val c = v.coerceIn(-1f, 1f)
        return if (c >= 0f) (c * 32767f).roundToInt().coerceIn(0, 32767)
        else (c * 32768f).roundToInt().coerceIn(-32768, 0)
    }

    private fun keyCodeToXusbBit(kc: Int): Int = when (kc) {
        KeyEvent.KEYCODE_BUTTON_A -> XUSB_A
        KeyEvent.KEYCODE_BUTTON_B -> XUSB_B
        KeyEvent.KEYCODE_BUTTON_X -> XUSB_X
        KeyEvent.KEYCODE_BUTTON_Y -> XUSB_Y
        KeyEvent.KEYCODE_BUTTON_L1 -> XUSB_LB
        KeyEvent.KEYCODE_BUTTON_R1 -> XUSB_RB
        KeyEvent.KEYCODE_BUTTON_THUMBL -> XUSB_LTHUMB
        KeyEvent.KEYCODE_BUTTON_THUMBR -> XUSB_RTHUMB
        KeyEvent.KEYCODE_BUTTON_START -> XUSB_START
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BACK -> XUSB_BACK
        KeyEvent.KEYCODE_BUTTON_MODE -> XUSB_GUIDE
        else -> 0
    }

    private fun keyCodeToDpadBit(kc: Int): Int = when (kc) {
        KeyEvent.KEYCODE_DPAD_UP -> XUSB_DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> XUSB_DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> XUSB_DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> XUSB_DPAD_RIGHT
        else -> 0
    }

    companion object {
        const val MAX_SLOTS = 4

        const val XUSB_DPAD_UP = 0x0001
        const val XUSB_DPAD_DOWN = 0x0002
        const val XUSB_DPAD_LEFT = 0x0004
        const val XUSB_DPAD_RIGHT = 0x0008
        const val XUSB_START = 0x0010
        const val XUSB_BACK = 0x0020
        const val XUSB_LTHUMB = 0x0040
        const val XUSB_RTHUMB = 0x0080
        const val XUSB_LB = 0x0100
        const val XUSB_RB = 0x0200
        const val XUSB_GUIDE = 0x0400
        const val XUSB_A = 0x1000
        const val XUSB_B = 0x2000
        const val XUSB_X = 0x4000
        const val XUSB_Y = 0x8000

        /** 判断是否为物理游戏手柄（Xbox / 蓝牙 / USB-OTG 手柄）。 */
        fun isGamepadDevice(dev: InputDevice): Boolean {
            if (dev.isVirtual) return false
            val src = dev.sources
            return (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        }
    }
}
