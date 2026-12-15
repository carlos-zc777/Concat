// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.linux

import app.concat.editor.linux.terminal.TerminalScreen
import app.concat.editor.linux.terminal.TerminalSnapshot
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** One agent, or a plain shell, running on a terminal of its own. It goes on when nobody is looking. */
class LinuxSession internal constructor(
    val agentId: String,
    private val scope: CoroutineScope,
    private val tmp: File,
    private val begin: (size: File, pid: File, columns: Int, rows: Int) -> Process,
) {
    private val name = "corte-${System.nanoTime().toString(36)}"
    private val size = File(tmp, "$name.size")
    private val pid = File(tmp, "$name.pid")
    private val lock = Any()
    private val screen = TerminalScreen()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "corte linux input").apply { isDaemon = true } }
    @Volatile private var process: Process? = null
    @Volatile private var dirty = false

    private val _shown = MutableStateFlow(TerminalSnapshot.blank())
    /** The screen as it stands. */
    val shown: StateFlow<TerminalSnapshot> = _shown

    private val _running = MutableStateFlow(true)
    val running: StateFlow<Boolean> = _running

    init {
        screen.respond = ::send
    }

    /** Called with the screen's size: the first starts the program, the rest resize it. */
    @Synchronized
    fun resize(columns: Int, rows: Int) {
        synchronized(lock) { screen.resize(columns, rows) }
        dirty = true
        if (process != null || !_running.value) {
            runCatching { size.writeText("$rows $columns") }
            return
        }
        val started = runCatching { begin(size, pid, columns, rows) }.getOrElse {
            synchronized(lock) { screen.writeText(it.message ?: it.toString()) }
            publish()
            _running.value = false
            return
        }
        process = started
        scope.launch(Dispatchers.IO) { read(started) }
        Thread({ runCatching { started.errorStream.use { it.readBytes() } } }, "corte linux errors").apply { isDaemon = true; start() }
        // Drawn at most some twenty times a second, however fast it writes.
        scope.launch(Dispatchers.Default) {
            while (_running.value) {
                if (dirty) publish()
                delay(50)
            }
            publish()
        }
    }

    private fun publish() {
        dirty = false
        _shown.value = synchronized(lock) {
            val now = screen.snapshot()
            // A long address is wrapped over rows: put together again, it is one link.
            val rows = (0 until now.rows).joinToString("") { row ->
                String(CharArray(now.columns) { now.cellAt(it, row).char }).trimEnd()
            }
            if (screen.noteTextUrls(rows)) screen.snapshot() else now
        }
    }

    private fun read(from: Process) {
        // A letter may be cut in two by the end of a read: its start waits for the rest.
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
        val bytes = ByteBuffer.allocate(1 shl 15)
        val chars = CharBuffer.allocate(1 shl 15)
        val chunk = ByteArray(1 shl 14)
        runCatching {
            while (true) {
                val count = from.inputStream.read(chunk)
                if (count < 0) break
                bytes.put(chunk, 0, count).flip()
                decoder.decode(bytes, chars, false)
                bytes.compact()
                chars.flip()
                synchronized(lock) { screen.writeText(chars.toString()) }
                chars.clear()
                dirty = true
            }
        }
        _running.value = false
        runCatching { from.waitFor() }
        size.delete()
        pid.delete()
    }

    /** Sends [text] to the program as typed. */
    fun send(text: String) {
        if (text.isEmpty() || !_running.value) return
        runCatching {
            writer.execute {
                runCatching {
                    process?.outputStream?.apply {
                        write(text.toByteArray())
                        flush()
                    }
                }
            }
        }
    }

    /** Sends [text] as pasted, which an app may take whole instead of line by line. */
    fun paste(text: String) {
        val clean = text.replace("\r\n", "\n").replace('\n', '\r')
        send(if (shown.value.bracketedPaste) "\u001b[200~$clean\u001b[201~" else clean)
    }

    fun end() {
        // The bridge first: with it gone the terminal hangs up on the program.
        runCatching { pid.readText().trim().toInt() }.getOrNull()?.takeIf { it > 1 }?.let { android.os.Process.killProcess(it) }
        process?.let { Thread { Proot.end(it) }.start() }
        writer.shutdown()
        _running.value = false
    }
}
