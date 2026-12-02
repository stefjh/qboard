package org.example.qvackeyboard.settings.panels

/** Keep large dependency notices out of a single Android text-layout operation. */
internal class NoticeDocument(private val text: String, private val pageSize: Int = 12_000) {
    init { require(pageSize > 1) }
    private val starts = buildList {
        add(0)
        var end = 0
        while (end < text.length) {
            end = minOf(text.length, end + pageSize)
            if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            add(end)
        }
        if (size == 1) add(0)
    }
    val pages get() = starts.size - 1
    fun page(index: Int): String {
        require(index in 0 until pages)
        return text.substring(starts[index], starts[index + 1])
    }
}
