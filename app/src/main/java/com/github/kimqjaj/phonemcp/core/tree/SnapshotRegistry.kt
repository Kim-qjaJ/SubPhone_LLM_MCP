package com.github.kimqjaj.phonemcp.core.tree

import com.github.kimqjaj.phonemcp.core.mcp.ToolException
import java.util.concurrent.atomic.AtomicLong

/** Keeps only the latest snapshot; element ids are valid until the next one is taken. */
class SnapshotRegistry {
    private val seq = AtomicLong(0)

    @Volatile
    var current: Snapshot? = null
        private set

    fun nextSequence(): Long = seq.incrementAndGet()

    fun publish(snapshot: Snapshot) {
        current = snapshot
    }

    fun clear() {
        current = null
    }

    /** Throws [ToolException] with a message telling the model to call get_screen again. */
    fun resolve(id: Int): SnapshotEntry {
        val snap = current
            ?: throw ToolException("No screen snapshot yet. Call get_screen first, then use the [id] numbers it shows.")
        return snap.entries[id] ?: throw ToolException(
            if (snap.entries.isEmpty()) {
                "Element [$id] does not exist: the latest screen had no elements. Call get_screen again, or use screenshot and x,y."
            } else {
                "Element [$id] is not in the latest screen snapshot (valid ids: 1..${snap.entries.keys.max()}). " +
                    "Call get_screen again and use a current id."
            },
        )
    }

    companion object {
        fun staleError(id: Int) = ToolException(
            "Element [$id] is stale: the screen changed since the last snapshot. Call get_screen again and use a current id.",
        )
    }
}
