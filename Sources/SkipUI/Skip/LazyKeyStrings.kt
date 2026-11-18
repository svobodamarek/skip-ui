// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import skip.lib.*

/// A bridged `ForEach`'s identifier that also gives the items' lazy-list keys, fetched a block
/// at a time.
///
/// A lazy list asks for the key of every item around its first visible one (about two hundred)
/// each time its items change, and again as it scrolls. For a bridged `ForEach` each key was
/// two calls across the bridge: one for the item's identifier, one for that identifier's
/// description. One call now returns the keys of a whole block, joined by a separator.
internal class LazyKeyStrings(private val identifier: (Int) -> AnyHashable, private val keys: (Int, Int) -> String) : (Any) -> AnyHashable? {
    private val blocks = HashMap<Int, java.util.ArrayList<String>>()

    override fun invoke(index: Any): AnyHashable? = identifier(index as Int)

    fun key(index: Int): String {
        val block = index shr blockShift
        val start = block shl blockShift
        val strings = blocks.getOrPut(block) {
            // Empty when the block cannot be given as one string (see the bridged ForEach)
            val joined = keys(start, start + blockSize)
            val list = java.util.ArrayList<String>()
            if (joined.isNotEmpty()) {
                var from = 0
                while (true) {
                    val at = joined.indexOf(separator, from)
                    if (at < 0) {
                        list.add(joined.substring(from))
                        break
                    }
                    list.add(joined.substring(from, at))
                    from = at + 1
                }
            }
            list
        }
        val offset = index - start
        return if (offset >= 0 && offset < strings.size) strings[offset] else composeBundleString(identifier(index))
    }

    companion object {
        const val separator = '\u001F'
        private const val blockShift = 6
        private const val blockSize = 64
    }
}

/// The identifier a bridged `ForEach` keeps: with `keys`, one that fetches keys in blocks.
internal fun lazyIdentifier(identifier: (Int) -> AnyHashable, keys: ((Int, Int) -> String)?): (Any) -> AnyHashable? {
    return if (keys == null) { index: Any -> identifier(index as Int) } else LazyKeyStrings(identifier, keys)
}

/// The lazy-list key of the item at `index`.
internal fun lazyItemKey(identifier: (Any) -> AnyHashable?, index: Int): String {
    return if (identifier is LazyKeyStrings) identifier.key(index) else composeBundleString(identifier(index))
}

/// The offset, among `count` items from `start`, of the item whose identifier is `id`; -1 when
/// none is; null when `identifier` does not give keys in blocks (the caller then asks item by
/// item).
///
/// Asked item by item, a bridged identifier is a call across the bridge and its comparison
/// another: a scroll to a row walked a thousand rows that way, tens of milliseconds each time
/// (and a conversation scrolls to its tail whenever a row is added). The keys come a block at
/// a time and are compared as text; only a match is compared as an identifier.
internal fun lazyKeyedOffset(identifier: (Int) -> AnyHashable?, start: Int, count: Int, id: Any): Int? {
    val keyed = identifier as? LazyKeyStrings ?: return null
    val target = composeBundleString(id)
    // From the end: a conversation scrolls to its newest rows far more often than to old ones,
    // and only the blocks the search passes are fetched.
    for (offset in count - 1 downTo 0) {
        if (keyed.key(start + offset) == target && keyed(start + offset) == id) {
            return offset
        }
    }
    return -1
}

/// Whether `identifier` gives its keys in blocks (a bridged `ForEach`).
internal fun isLazyKeyed(identifier: (Int) -> AnyHashable?): Boolean = identifier is LazyKeyStrings

