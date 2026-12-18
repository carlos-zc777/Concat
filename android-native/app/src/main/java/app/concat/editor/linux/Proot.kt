// SPDX-License-Identifier: Apache-2.0
// From Kai (https://github.com/SimonSchubert/Kai), Copyright Simon Schubert,
// Apache License 2.0; changed for Corte. See THIRD_PARTY_NOTICES.md.

package app.concat.editor.linux

import android.util.Base64
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs commands inside the Linux in [rootfs]: proot, a program of its own the
 * APK carries, stands in for the root an app does not have. It runs out of
 * [libs], the one folder Android lets an app run programs from.
 */
internal class Proot(
    private val libs: File,
    private val root: File,
    private val rootfs: File,
    private val tmp: File,
    /** Folders the Linux sees at the very path they have outside, so a file is called the same in both. */
    private val shared: List<File>,
    /** What every program in there is told besides. */
    private val extra: Map<String, String> = emptyMap(),
) {
    /** Whether this build carries proot for this phone. */
    val present get() = File(libs, "libproot.so").canExecute()

    fun start(command: String, dir: String = "/root", env: Map<String, String> = emptyMap()): Process {
        // proot asks for its library by a name Android does not let an APK give it.
        val talloc = File(root, "libtalloc.so.2")
        val source = File(libs, "libtalloc.so")
        if (source.exists() && talloc.length() != source.length()) source.copyTo(talloc, overwrite = true)
        tmp.mkdirs()
        for (folder in shared) {
            folder.mkdirs()
            File(rootfs, folder.absolutePath).mkdirs()
        }
        val arguments = buildList {
            add(File(libs, "libproot.so").absolutePath)
            add("--kill-on-exit")
            // dpkg unpacks through hard links, which Android refuses an app.
            add("--link2symlink")
            add("-L")
            add("--rootfs=${rootfs.absolutePath}")
            add("--bind=/dev")
            add("--bind=/proc")
            add("--bind=/sys")
            shared.forEach { add("--bind=${it.absolutePath}") }
            add("--bind=${tmp.absolutePath}:/tmp")
            add("-0")
            add("-w")
            add(dir)
            add("/bin/sh")
            add("-c")
            add(command)
        }
        val builder = ProcessBuilder(arguments).directory(root)
        builder.environment().apply {
            clear()
            put("HOME", "/root")
            put("USER", "root")
            put("PATH", PATH)
            put("TERM", "xterm-256color")
            put("LANG", "C.UTF-8")
            // The shell's line names the folder, not the whole way to it.
            put("PROMPT_DIRTRIM", "1")
            put("DEBIAN_FRONTEND", "noninteractive")
            put("LD_LIBRARY_PATH", root.absolutePath)
            put("PROOT_TMP_DIR", tmp.absolutePath)
            put("PROOT_LOADER", File(libs, "libproot-loader.so").absolutePath)
            putAll(extra)
            putAll(env)
        }
        return builder.start()
    }

    /**
     * Runs [command] to its end, each line it says handed to [said]. Null
     * when it went well, and otherwise the end of what it said.
     */
    fun run(command: String, minutes: Long, stopped: () -> Boolean, said: (String) -> Unit = {}): String? {
        val process = start("{ $command\n} 2>&1 </dev/null")
        val tail = ArrayDeque<String>()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().forEachLine { raw ->
                    // A progress bar redraws one line: what it last said.
                    val line = raw.substringAfterLast('\r').replace(ESCAPES, "").trim()
                    if (line.isNotEmpty()) {
                        synchronized(tail) {
                            tail += line
                            while (tail.size > 30) tail.removeFirst()
                        }
                        said(line)
                    }
                }
            }
        }, "corte linux output").apply { isDaemon = true; start() }
        val until = System.nanoTime() + TimeUnit.MINUTES.toNanos(minutes)
        while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
            val late = System.nanoTime() > until
            if (stopped() || late) {
                end(process)
                return if (late) "timed out after $minutes min" else "stopped"
            }
        }
        reader.join(2000)
        if (process.exitValue() == 0) return null
        return synchronized(tail) { tail.toList() }.takeLast(8).joinToString("\n").ifEmpty { "exit ${process.exitValue()}" }
    }

    /**
     * [command] on a terminal of its own, its size read from [size] as the
     * screen changes it. The bridge between that terminal and this process is
     * a few lines of Python in the Linux; its number is left in [pid], to end it by.
     */
    fun terminal(command: String, dir: String, env: Map<String, String>, size: File, pid: File, columns: Int, rows: Int): Process {
        size.writeText("$rows $columns")
        pid.delete()
        val encoded = Base64.encodeToString(command.toByteArray(), Base64.NO_WRAP)
        val bridge = BRIDGE.replace("@COMMAND@", encoded).replace("@SIZE@", "/tmp/${size.name}")
            .replace("@ROWS@", rows.toString()).replace("@COLUMNS@", columns.toString())
        val script = Base64.encodeToString(bridge.toByteArray(), Base64.NO_WRAP)
        return start("echo \$\$ > /tmp/${pid.name}; exec python3 -c \"import base64;exec(base64.b64decode('$script'))\"", dir, env)
    }

    companion object {
        const val PATH = "/root/.local/bin:/root/.grok/bin:/root/.opencode/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        private val ESCAPES = Regex("\u001b\\[[0-9;?]*[ -/]*[@-~]")

        /** Ends a process: asked first, so proot ends what runs under it; then made to. */
        fun end(process: Process) {
            process.destroy()
            if (!runCatching { process.waitFor(800, TimeUnit.MILLISECONDS) }.getOrDefault(false)) process.destroyForcibly()
        }

        /**
         * Ends the program numbered [pid] and whatever it started. proot asked
         * to end may be made to before it has ended what runs under it, which
         * would then go on with nobody to hear it.
         */
        fun endTree(pid: Int) {
            if (pid <= 1) return
            val parents = File("/proc").list().orEmpty().mapNotNull { it.toIntOrNull() }.mapNotNull { one ->
                // "12 (its name) S 11 ...": the name may have anything in it.
                val stat = runCatching { File("/proc/$one/stat").readText() }.getOrNull() ?: return@mapNotNull null
                stat.substringAfterLast(") ").split(' ').getOrNull(1)?.toIntOrNull()?.let { one to it }
            }
            val all = linkedSetOf(pid)
            var size = 0
            while (all.size > size) {
                size = all.size
                parents.forEach { (one, parent) -> if (parent in all) all += one }
            }
            all.forEach { android.os.Process.killProcess(it) }
        }

        private val BRIDGE = """
            |import base64, errno, fcntl, os, pty, select, signal, struct, termios
            |cmd = base64.b64decode('@COMMAND@').decode()
            |def set_size(fd, r, c):
            |    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack('HHHH', r, c, 0, 0))
            |def get_size(fd):
            |    return struct.unpack('HHHH', fcntl.ioctl(fd, termios.TIOCGWINSZ, bytes(8)))[:2]
            |pid, master = pty.fork()
            |if pid == 0:
            |    try:
            |        set_size(0, @ROWS@, @COLUMNS@)
            |    except OSError:
            |        pass
            |    os.environ['TERM'] = 'xterm-256color'
            |    os.environ['COLORTERM'] = 'truecolor'
            |    os.environ.pop('LD_LIBRARY_PATH', None)
            |    os.execvp('/bin/bash', ['bash', '-lc', cmd])
            |def follow_size():
            |    try:
            |        r, c = [int(n) for n in open('@SIZE@').read().split()[:2]]
            |        if r > 0 and c > 0 and get_size(master) != (r, c):
            |            set_size(master, r, c)
            |            os.kill(pid, signal.SIGWINCH)
            |    except (OSError, ValueError):
            |        pass
            |def write_all(fd, data):
            |    while data:
            |        data = data[os.write(fd, data):]
            |heard = True
            |try:
            |    while True:
            |        ready, _, _ = select.select([master, 0] if heard else [master], [], [], 0.1)
            |        follow_size()
            |        if master in ready:
            |            try:
            |                data = os.read(master, 16384)
            |            except OSError as e:
            |                if e.errno == errno.EIO:
            |                    break
            |                raise
            |            if not data:
            |                break
            |            write_all(1, data)
            |        if 0 in ready:
            |            data = os.read(0, 16384)
            |            if data:
            |                write_all(master, data)
            |            else:
            |                heard = False
            |except OSError:
            |    pass
            |try:
            |    os.close(master)
            |except OSError:
            |    pass
            |_, status = os.waitpid(pid, 0)
            |raise SystemExit(os.waitstatus_to_exitcode(status))
        """.trimMargin()
    }
}
