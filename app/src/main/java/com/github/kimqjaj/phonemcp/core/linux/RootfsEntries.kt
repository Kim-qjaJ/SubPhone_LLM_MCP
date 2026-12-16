package com.github.kimqjaj.phonemcp.core.linux

/** Path rules for unpacking the Ubuntu rootfs tarball into app storage. */
object RootfsEntries {
    /**
     * Turns a tar entry name into a relative path inside the rootfs, or null if it is empty or
     * would escape the rootfs (absolute paths are re-rooted, `..` that climbs out is rejected).
     */
    fun safeRelative(name: String): String? {
        val parts = ArrayDeque<String>()
        for (part in name.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull() ?: return null
                else -> parts.addLast(part)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }

    /**
     * Android app storage does not allow hard links, so a hard link entry becomes a symlink.
     * An absolute target works because proot resolves it inside the guest root.
     */
    fun hardlinkAsSymlink(linkName: String): String? = safeRelative(linkName)?.let { "/$it" }

    /** Unix permission bits to apply on Android: no setuid/sticky, and the owner can always use it. */
    fun hostMode(tarMode: Int, isDirectory: Boolean): Int {
        val perms = tarMode and 0x1FF // 0777
        return if (isDirectory) perms or 0x1C0 /* 0700 */ else perms or 0x180 /* 0600 */
    }
}
