// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.agent

import android.content.Context
import android.util.Log
import app.concat.editor.concat
import app.concat.editor.engine.EngineBridge
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The door AI agents edit through: the engine's MCP tools over HTTP on the
 * phone's own loopback, switched on in Settings and kept on across starts.
 * Its key is made here, once, and stays until asked for a new one, so an
 * agent set up with it keeps working.
 */
class AgentDoor(private val context: Context, private val engine: EngineBridge) {
    data class State(
        val on: Boolean = false,
        val port: Int = 0,
        val token: String = "",
        val error: String? = null,
    ) {
        val address get() = "http://127.0.0.1:$port/mcp"

        /** What sets Claude Code up to edit through this door, ready to paste. */
        val claudeCommand get() = "claude mcp add --transport http corte $address --header \"Authorization: Bearer $token\""
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Opens the door again when it was left open. */
    fun restore() {
        if (prefs.getBoolean(KEY_ON, false) && !_state.value.on) set(true)
    }

    @Synchronized
    fun set(on: Boolean) {
        prefs.edit().putBoolean(KEY_ON, on).apply()
        if (!on) {
            runCatching { engine.agentStop() }
            // An install goes on without the door, and keeps Corte awake itself.
            if (!context.concat.linux.busy) AgentService.stop(context)
            _state.value = State()
            return
        }
        val token = token()
        val opened = runCatching { engine.agentStart(PORT, token) }
            // Another app has the port: any free one, said on screen.
            .recoverCatching { engine.agentStart(0, token) }
        _state.value = opened.fold(
            onSuccess = {
                // Awake while open: a frozen app answers no agent.
                AgentService.start(context)
                State(on = true, port = it, token = token)
            },
            onFailure = {
                Log.w(TAG, "could not open the door for agents", it)
                State(error = it.message ?: it.toString())
            },
        )
    }

    /** A new key: whoever had the old one is out, and has to be set up again. */
    fun newKey() {
        prefs.edit().remove(KEY_TOKEN).apply()
        if (_state.value.on) set(true)
    }

    private fun token(): String = prefs.getString(KEY_TOKEN, null) ?: run {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        bytes.joinToString("") { "%02x".format(it) }.also { prefs.edit().putString(KEY_TOKEN, it).apply() }
    }

    private companion object {
        const val TAG = "corte-agent"
        const val PREFS = "agent"
        const val KEY_ON = "on"
        const val KEY_TOKEN = "token"
        /** The same every time, so an agent set up once finds it again. */
        const val PORT = 47321
    }
}
