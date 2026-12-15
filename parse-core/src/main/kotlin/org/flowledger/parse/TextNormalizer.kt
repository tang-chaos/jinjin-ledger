package org.flowledger.parse

/**
 * 文本归一化。只做「形态统一」，不做任何语义判断。
 *
 * 设计原则：归一化必须是幂等的、可解释的。任何改变字符数的操作
 * （如删品牌名）都放在 [BrandStripper] 里，避免位置信息错乱。
 */
internal object TextNormalizer {

    fun normalize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val mapped: Char = when (ch) {
                in '\uFF01'..'\uFF5E' -> (ch.code - 0xFEE0).toChar() // 全角 ASCII → 半角
                '\u3000' -> ' '                                        // 全角空格
                '\u00A0', '\u2007', '\u202F', '\u2009', '\u2002', '\u2003' -> ' '
                else -> ch
            }
            sb.append(mapped)
        }
        var s = sb.toString()
        s = s.replace('￥', '¥')                 // 全角 yen → 半角
        s = s.replace(Regex("\\s+"), " ")
        return s.trim()
    }
}
