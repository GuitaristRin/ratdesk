package ratdesk.android

import android.view.KeyEvent

/**
 * Android 键码 → Windows 虚拟键（VK）。
 *
 * - 物理/蓝牙/OTG 键盘走 fromKeyCode()：完整覆盖 104 键（含左右修饰键、Win/Meta、
 *   Menu、小键盘数字与运算符、PrintScreen/Pause、常见媒体键），与 PC 端 Windows/Linux
 *   注入层一一对应。
 * - 软键盘可打印字符走 fromCharSpec()：自动附带是否需要 Shift（解决大写字母与 !@# 等符号）。
 * - KEYCODE_BACK 不在此直接映射，交由 SessionActivity 按设备来源区分：
 *   外接鼠标侧键=X1后退、外接键盘=Esc、系统返回=退出锁鼠/断开会话。
 */
object Vk {

    data class CharKey(val vk: Int, val shift: Boolean)

    fun isModifier(vk: Int): Boolean = when (vk) {
        0x10, 0x11, 0x12,
        0xA0, 0xA1, 0xA2, 0xA3, 0xA4, 0xA5,
        0x5B, 0x5C -> true
        else -> false
    }

    fun fromKeyCode(kc: Int): Int? = when (kc) {
        KeyEvent.KEYCODE_A -> 0x41
        KeyEvent.KEYCODE_B -> 0x42
        KeyEvent.KEYCODE_C -> 0x43
        KeyEvent.KEYCODE_D -> 0x44
        KeyEvent.KEYCODE_E -> 0x45
        KeyEvent.KEYCODE_F -> 0x46
        KeyEvent.KEYCODE_G -> 0x47
        KeyEvent.KEYCODE_H -> 0x48
        KeyEvent.KEYCODE_I -> 0x49
        KeyEvent.KEYCODE_J -> 0x4A
        KeyEvent.KEYCODE_K -> 0x4B
        KeyEvent.KEYCODE_L -> 0x4C
        KeyEvent.KEYCODE_M -> 0x4D
        KeyEvent.KEYCODE_N -> 0x4E
        KeyEvent.KEYCODE_O -> 0x4F
        KeyEvent.KEYCODE_P -> 0x50
        KeyEvent.KEYCODE_Q -> 0x51
        KeyEvent.KEYCODE_R -> 0x52
        KeyEvent.KEYCODE_S -> 0x53
        KeyEvent.KEYCODE_T -> 0x54
        KeyEvent.KEYCODE_U -> 0x55
        KeyEvent.KEYCODE_V -> 0x56
        KeyEvent.KEYCODE_W -> 0x57
        KeyEvent.KEYCODE_X -> 0x58
        KeyEvent.KEYCODE_Y -> 0x59
        KeyEvent.KEYCODE_Z -> 0x5A

        KeyEvent.KEYCODE_0 -> 0x30
        KeyEvent.KEYCODE_1 -> 0x31
        KeyEvent.KEYCODE_2 -> 0x32
        KeyEvent.KEYCODE_3 -> 0x33
        KeyEvent.KEYCODE_4 -> 0x34
        KeyEvent.KEYCODE_5 -> 0x35
        KeyEvent.KEYCODE_6 -> 0x36
        KeyEvent.KEYCODE_7 -> 0x37
        KeyEvent.KEYCODE_8 -> 0x38
        KeyEvent.KEYCODE_9 -> 0x39

        // 小键盘数字与运算符
        KeyEvent.KEYCODE_NUMPAD_0 -> 0x60
        KeyEvent.KEYCODE_NUMPAD_1 -> 0x61
        KeyEvent.KEYCODE_NUMPAD_2 -> 0x62
        KeyEvent.KEYCODE_NUMPAD_3 -> 0x63
        KeyEvent.KEYCODE_NUMPAD_4 -> 0x64
        KeyEvent.KEYCODE_NUMPAD_5 -> 0x65
        KeyEvent.KEYCODE_NUMPAD_6 -> 0x66
        KeyEvent.KEYCODE_NUMPAD_7 -> 0x67
        KeyEvent.KEYCODE_NUMPAD_8 -> 0x68
        KeyEvent.KEYCODE_NUMPAD_9 -> 0x69
        KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> 0x6A
        KeyEvent.KEYCODE_NUMPAD_ADD -> 0x6B
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> 0x6D
        KeyEvent.KEYCODE_NUMPAD_DOT -> 0x6E
        KeyEvent.KEYCODE_NUMPAD_DIVIDE -> 0x6F
        KeyEvent.KEYCODE_NUMPAD_ENTER -> 0x0D
        KeyEvent.KEYCODE_NUMPAD_EQUALS -> 0xBB
        KeyEvent.KEYCODE_NUMPAD_COMMA -> 0xBC

        // 常用控制键
        KeyEvent.KEYCODE_ENTER -> 0x0D
        KeyEvent.KEYCODE_ESCAPE -> 0x1B
        KeyEvent.KEYCODE_DEL -> 0x08           // Backspace
        KeyEvent.KEYCODE_FORWARD_DEL -> 0x2E   // Delete
        KeyEvent.KEYCODE_TAB -> 0x09
        KeyEvent.KEYCODE_SPACE -> 0x20

        // 修饰键（区分左右，兼顾 Windows 游戏/应用与 Linux X11）
        KeyEvent.KEYCODE_SHIFT_LEFT -> 0xA0
        KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xA1
        KeyEvent.KEYCODE_CTRL_LEFT -> 0xA2
        KeyEvent.KEYCODE_CTRL_RIGHT -> 0xA3
        KeyEvent.KEYCODE_ALT_LEFT -> 0xA4
        KeyEvent.KEYCODE_ALT_RIGHT -> 0xA5
        KeyEvent.KEYCODE_META_LEFT -> 0x5B     // Left Win / Command
        KeyEvent.KEYCODE_META_RIGHT -> 0x5C    // Right Win / Command
        KeyEvent.KEYCODE_MENU -> 0x5D          // Context Menu (Apps)

        // 导航与系统键
        KeyEvent.KEYCODE_INSERT -> 0x2D
        KeyEvent.KEYCODE_MOVE_HOME -> 0x24
        KeyEvent.KEYCODE_MOVE_END -> 0x23
        KeyEvent.KEYCODE_PAGE_UP -> 0x21
        KeyEvent.KEYCODE_PAGE_DOWN -> 0x22
        KeyEvent.KEYCODE_DPAD_LEFT -> 0x25
        KeyEvent.KEYCODE_DPAD_UP -> 0x26
        KeyEvent.KEYCODE_DPAD_RIGHT -> 0x27
        KeyEvent.KEYCODE_DPAD_DOWN -> 0x28
        KeyEvent.KEYCODE_SYSRQ -> 0x2C         // PrintScreen
        KeyEvent.KEYCODE_BREAK -> 0x13         // Pause / Break
        KeyEvent.KEYCODE_NUM_LOCK -> 0x90
        KeyEvent.KEYCODE_CAPS_LOCK -> 0x14
        KeyEvent.KEYCODE_SCROLL_LOCK -> 0x91

        // 功能键 F1..F12
        KeyEvent.KEYCODE_F1 -> 0x70
        KeyEvent.KEYCODE_F2 -> 0x71
        KeyEvent.KEYCODE_F3 -> 0x72
        KeyEvent.KEYCODE_F4 -> 0x73
        KeyEvent.KEYCODE_F5 -> 0x74
        KeyEvent.KEYCODE_F6 -> 0x75
        KeyEvent.KEYCODE_F7 -> 0x76
        KeyEvent.KEYCODE_F8 -> 0x77
        KeyEvent.KEYCODE_F9 -> 0x78
        KeyEvent.KEYCODE_F10 -> 0x79
        KeyEvent.KEYCODE_F11 -> 0x7A
        KeyEvent.KEYCODE_F12 -> 0x7B

        // 标点符号
        KeyEvent.KEYCODE_MINUS -> 0xBD
        KeyEvent.KEYCODE_EQUALS -> 0xBB
        KeyEvent.KEYCODE_LEFT_BRACKET -> 0xDB
        KeyEvent.KEYCODE_RIGHT_BRACKET -> 0xDD
        KeyEvent.KEYCODE_BACKSLASH -> 0xDC
        KeyEvent.KEYCODE_SEMICOLON -> 0xBA
        KeyEvent.KEYCODE_APOSTROPHE -> 0xDE
        KeyEvent.KEYCODE_COMMA -> 0xBC
        KeyEvent.KEYCODE_PERIOD -> 0xBE
        KeyEvent.KEYCODE_SLASH -> 0xBF
        KeyEvent.KEYCODE_GRAVE -> 0xC0

        // 外接键盘专用媒体键（保留手机侧面音量加减给本地系统）
        KeyEvent.KEYCODE_VOLUME_MUTE -> 0xAD
        KeyEvent.KEYCODE_MEDIA_NEXT -> 0xB0
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> 0xB1
        KeyEvent.KEYCODE_MEDIA_STOP -> 0xB2
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> 0xB3

        else -> null
    }

    /** 可打印字符 → (VK, 是否需要按住 Shift)。 */
    fun fromCharSpec(c: Char): CharKey? = when {
        c in 'A'..'Z' -> CharKey(c.code, true)
        c in 'a'..'z' -> CharKey(c.uppercaseChar().code, false)
        c in '0'..'9' -> CharKey(c.code, false)
        else -> when (c) {
            ' ' -> CharKey(0x20, false)
            '!' -> CharKey(0x31, true)
            '@' -> CharKey(0x32, true)
            '#' -> CharKey(0x33, true)
            '$' -> CharKey(0x34, true)
            '%' -> CharKey(0x35, true)
            '^' -> CharKey(0x36, true)
            '&' -> CharKey(0x37, true)
            '*' -> CharKey(0x38, true)
            '(' -> CharKey(0x39, true)
            ')' -> CharKey(0x30, true)
            '-' -> CharKey(0xBD, false)
            '_' -> CharKey(0xBD, true)
            '=' -> CharKey(0xBB, false)
            '+' -> CharKey(0xBB, true)
            '[' -> CharKey(0xDB, false)
            '{' -> CharKey(0xDB, true)
            ']' -> CharKey(0xDD, false)
            '}' -> CharKey(0xDD, true)
            '\\' -> CharKey(0xDC, false)
            '|' -> CharKey(0xDC, true)
            ';' -> CharKey(0xBA, false)
            ':' -> CharKey(0xBA, true)
            '\'' -> CharKey(0xDE, false)
            '"' -> CharKey(0xDE, true)
            ',' -> CharKey(0xBC, false)
            '<' -> CharKey(0xBC, true)
            '.' -> CharKey(0xBE, false)
            '>' -> CharKey(0xBE, true)
            '/' -> CharKey(0xBF, false)
            '?' -> CharKey(0xBF, true)
            '`' -> CharKey(0xC0, false)
            '~' -> CharKey(0xC0, true)
            '\n', '\r' -> CharKey(0x0D, false)
            '\t' -> CharKey(0x09, false)
            else -> null
        }
    }

    /** 兼容旧接口：可打印字符 → VK。 */
    fun fromChar(c: Char): Int? = fromCharSpec(c)?.vk
}
