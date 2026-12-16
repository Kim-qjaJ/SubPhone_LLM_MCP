package com.github.kimqjaj.phonemcp.core.linux

/**
 * Builds the proot command line that starts a program inside the bundled Ubuntu rootfs.
 * proot fakes root (-0), turns hard links into symlinks (Android app storage forbids hard links)
 * and kills leftover processes when the shell exits. The bundled proot, loader, libtalloc and
 * libandroid-shmem come from Termux's packages (proot 5.1.107.105); only the libtalloc
 * DT_NEEDED/SONAME was renamed from libtalloc.so.2 to libtalloc.so to fit the lib*.so rule.
 */
object ProotCommand {
    data class Paths(
        /** proot executable (shipped as libproot.so in the native library dir). */
        val proot: String,
        /** proot's loader (libproot-loader.so). */
        val loader: String,
        val rootfs: String,
        /** Writable scratch dir for proot itself. */
        val tmp: String,
    )

    const val GUEST_PATH = "/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    /** Environment seen by programs inside Ubuntu (the host environment is not passed through). */
    fun guestEnv(extra: Map<String, String> = emptyMap()): Map<String, String> = linkedMapOf(
        "HOME" to "/root",
        "USER" to "root",
        "LOGNAME" to "root",
        "PATH" to GUEST_PATH,
        "TERM" to "xterm-256color",
        "COLORTERM" to "truecolor",
        "LANG" to "C.UTF-8",
        "TMPDIR" to "/tmp",
        "BROWSER" to UrlOpener.SHIM_PATH,
    ) + extra

    /** Full argv, starting with the proot executable itself. */
    fun args(
        paths: Paths,
        command: List<String> = listOf("/bin/bash", "-l"),
        extraEnv: Map<String, String> = emptyMap(),
        /** host path → guest path, e.g. the FakeProc files. */
        extraBinds: Map<String, String> = emptyMap(),
    ): List<String> = buildList {
        add(paths.proot)
        addAll(listOf("--kill-on-exit", "--link2symlink", "--sysvipc", "-0", "-r", paths.rootfs))
        for (bind in BINDS) addAll(listOf("-b", bind))
        extraBinds.forEach { (host, guest) -> addAll(listOf("-b", "$host:$guest")) }
        addAll(listOf("-w", "/root", "/usr/bin/env", "-i"))
        guestEnv(extraEnv).forEach { (k, v) -> add("$k=$v") }
        addAll(command)
    }

    /**
     * Environment for the proot process itself (on the Android side). proot is Termux's build, whose
     * built-in paths point into Termux; these variables point it at our copies instead, and
     * LD_LIBRARY_PATH lets it find libtalloc/libandroid-shmem next to it in the native library dir.
     */
    fun hostEnv(paths: Paths): Map<String, String> = linkedMapOf(
        "PROOT_TMP_DIR" to paths.tmp,
        "PROOT_LOADER" to paths.loader,
        "LD_LIBRARY_PATH" to paths.proot.substringBeforeLast('/'),
    )

    private val BINDS = listOf(
        "/dev",
        "/proc",
        "/sys",
        "/dev/urandom:/dev/random",
        "/proc/self/fd:/dev/fd",
    )
}
