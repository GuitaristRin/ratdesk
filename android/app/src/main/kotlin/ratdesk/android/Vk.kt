package ratdesk.android

import android.view.KeyEvent

/**
 * Android 键码 → Windows 虚拟键（VK）。
 * 与 PC 端 _KS_VK 的角色一致：安卓端只管"特殊键"，
 * 可打印字符走软键盘的字符路径（字母/数字 VK 与 ASCII 同码）。
 */
object Vk {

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
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 0x0D
        KeyEvent.KEYCODE_ESCAPE -> 0x1B
        KeyEvent.KEYCODE_BACK -> 0x1B          // 返回键当 Esc（按住返回退会话由系统处理）
        KeyEvent.KEYCODE_DEL -> 0x08           // Backspace
        KeyEvent.KEYCODE_FORWARD_DEL -> 0x2E   // Delete
        KeyEvent.KEYCODE_TAB -> 0x09
        KeyEvent.KEYCODE_SPACE -> 0x20
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> 0x10
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> 0x11
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> 0x12
        KeyEvent.KEYCODE_INSERT -> 0x2D
        KeyEvent.KEYCODE_MOVE_HOME -> 0x24
        KeyEvent.KEYCODE_MOVE_END -> 0x23
        KeyEvent.KEYCODE_PAGE_UP -> 0x21
        KeyEvent.KEYCODE_PAGE_DOWN -> 0x22
        KeyEvent.KEYCODE_DPAD_LEFT -> 0x25
        KeyEvent.KEYCODE_DPAD_UP -> 0x26
        KeyEvent.KEYCODE_DPAD_RIGHT -> 0x27
        KeyEvent.KEYCODE_DPAD_DOWN -> 0x28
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
        KeyEvent.KEYCODE_NUM_LOCK -> 0x90
        KeyEvent.KEYCODE_CAPS_LOCK -> 0x14
        KeyEvent.KEYCODE_SCROLL_LOCK -> 0x91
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
        else -> null
    }

    /** 可打印字符 → VK（字母数字与 ASCII 同码；其它查常见标点）。 */
    fun fromChar(c: Char): Int? = when {
        c in 'A'..'Z' -> c.code
        c in 'a'..'z' -> c.uppercaseChar().code
        c in '0'..'9' -> c.code
        else -> when (c) {
            ' ' -> 0x20
            '!' -> 0x31
            '@' -> 0x32
            '#' -> 0x33
            '$' -> 0x34
            '%' -> 0x35
            '^' -> 0x36
            '&' -> 0x37
            '*' -> 0x38
            '(' -> 0x39
            ')' -> 0x30
            '-' -> 0xBD
            '_' -> 0xBD
            '=' -> 0xBB
            '+' -> 0xBB
            '[' -> 0xDB
            ']' -> 0xDD
            '\\' -> 0xDC
            ';' -> 0xBA
            ':' -> 0xBA
            '\'' -> 0xDE
            '"' -> 0xDE
            ',' -> 0xBC
            '<' -> 0xBC
            '.' -> 0xBE
            '>' -> 0xBE
            '/' -> 0xBF
            '?' -> 0xBF
            '`' -> 0xC0
            '~' -> 0xC0
            '\n', '\r' -> 0x0D
            '\t' -> 0x09
            else -> null
        }
    }
}
