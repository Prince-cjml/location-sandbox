package com.robosandbox.ipc

import android.system.Os
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.LocalSocket
import java.net.LocalSocketAddress

/**
 * Unix domain socket client for communicating with the Zygisk module.
 * The module listens on a local socket at a well-known path.
 */
class ModuleClient {

    companion object {
        private const val TAG = "ModuleClient"
        private const val SOCKET_PATH = "/dev/socket/robosandbox"
        private const val SOCKET_NAMESPACE = "ABSTRACT"  // abstract namespace
        private const val BUFFER_SIZE = 4096

        // Protocol commands (plain text, newline-terminated)
        const val CMD_START = "START"
        const val CMD_PAUSE = "PAUSE"
        const val CMD_RESUME = "RESUME"
        const val CMD_STOP = "STOP"
        const val CMD_SET_SPEED = "SET_SPEED"
        const val CMD_SET_NOISE = "SET_NOISE"
    }

    private var socket: LocalSocket? = null
    private var writer: OutputStreamWriter? = null
    private var reader: BufferedReader? = null

    /** Connect to the Zygisk module's Unix socket. */
    suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        try {
            val sock = LocalSocket()
            sock.connect(LocalSocketAddress(SOCKET_PATH, LocalSocketAddress.Namespace.ABSTRACT))
            sock.soTimeout = 2000
            socket = sock
            writer = OutputStreamWriter(sock.outputStream)
            reader = BufferedReader(InputStreamReader(sock.inputStream), BUFFER_SIZE)
            Log.i(TAG, "Connected to Zygisk module at $SOCKET_PATH")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to connect to Zygisk module: ${e.message}")
            // Module may not be installed — that's okay for development
            false
        }
    }

    /** Disconnect from the module. */
    suspend fun disconnect() = withContext(Dispatchers.IO) {
        try {
            writer?.close()
            reader?.close()
            socket?.close()
        } catch (_: Exception) { }
        writer = null; reader = null; socket = null
        Log.i(TAG, "Disconnected")
    }

    /** Send a command and return its response. */
    suspend fun sendCommand(command: String, vararg args: String): String? = withContext(Dispatchers.IO) {
        val writer = writer ?: return@withContext null
        val reader = reader ?: return@withContext null
        try {
            val msg = if (args.isEmpty()) command else "$command ${args.joinToString(" ")}"
            writer.write("$msg\n")
            writer.flush()
            reader.readLine()
        } catch (e: Exception) {
            Log.e(TAG, "IPC error: ${e.message}")
            null
        }
    }

    /** Start playback of a route. */
    suspend fun startPlayback(pathJson: String): Boolean {
        val resp = sendCommand(CMD_START, pathJson)
        return resp == "OK"
    }

    /** Pause playback. */
    suspend fun pausePlayback(): Boolean {
        val resp = sendCommand(CMD_PAUSE)
        return resp == "OK"
    }

    /** Resume playback. */
    suspend fun resumePlayback(): Boolean {
        val resp = sendCommand(CMD_RESUME)
        return resp == "OK"
    }

    /** Stop playback and reset state. */
    suspend fun stopPlayback(): Boolean {
        val resp = sendCommand(CMD_STOP)
        return resp == "OK"
    }

    /** Set playback speed multiplier. */
    suspend fun setSpeedMultiplier(speed: Float): Boolean {
        val resp = sendCommand(CMD_SET_SPEED, speed.toString())
        return resp == "OK"
    }

    /** Check if the module is reachable. */
    val isConnected: Boolean get() = socket?.isConnected == true
}
