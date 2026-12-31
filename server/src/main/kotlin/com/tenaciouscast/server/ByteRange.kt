package com.tenaciouscast.server

/** The part of a file that an HTTP request asks for. [end] is inclusive. */
sealed interface ByteRange {
    data object Full : ByteRange
    data class Partial(val start: Long, val end: Long) : ByteRange
    data object Unsatisfiable : ByteRange

    companion object {
        private val SINGLE = Regex("""^\s*bytes\s*=\s*(\d*)\s*-\s*(\d*)\s*$""", RegexOption.IGNORE_CASE)

        /** RFC 9110 lets a server ignore a header that is not valid or that has more than one range. */
        fun parse(header: String?, size: Long): ByteRange {
            val match = header?.let(SINGLE::matchEntire) ?: return Full
            val (first, last) = match.destructured
            if (first.isEmpty()) {
                if (last.isEmpty()) return Full
                val suffix = last.toLongOrNull() ?: Long.MAX_VALUE
                if (suffix == 0L || size == 0L) return Unsatisfiable
                return Partial(maxOf(0L, size - suffix), size - 1)
            }
            val start = first.toLongOrNull() ?: return Unsatisfiable
            val end = if (last.isEmpty()) Long.MAX_VALUE else last.toLongOrNull() ?: Long.MAX_VALUE
            if (end < start) return Full
            if (start >= size) return Unsatisfiable
            return Partial(start, minOf(end, size - 1))
        }
    }
}
