package com.example.rccar

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class BtClient(private val context: Context) {
    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    interface Listener {
        fun onConnected(name: String)
        fun onDisconnected(reason: String)
        fun onLineReceived(line: String)
        fun onLog(message: String)
    }

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val txExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var readerThread: Thread? = null
    private val connected = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)

    fun isEnabled(): Boolean = adapter?.isEnabled == true

    fun pairedDevices(): List<BluetoothDevice> {
        return try {
            adapter?.bondedDevices?.toList()?.sortedBy { it.name ?: "ZZZ" } ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun connect(device: BluetoothDevice, listener: Listener) {
        Thread {
            closeInternal()
            closing.set(false)
            try {
                try { adapter?.cancelDiscovery() } catch (_: SecurityException) {}
                listener.onLog("Connecting to ${safeName(device)}...")
                val sock = try {
                    device.createRfcommSocketToServiceRecord(SPP_UUID)
                } catch (_: SecurityException) {
                    listener.onDisconnected("Bluetooth permission missing")
                    return@Thread
                }
                socket = sock
                try {
                    sock.connect()
                } catch (e: IOException) {
                    // Fallback for some HC-05 stacks
                    try {
                        val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                        val sock2 = m.invoke(device, 1) as BluetoothSocket
                        socket = sock2
                        sock2.connect()
                    } catch (_: Exception) {
                        try { sock.close() } catch (_: Exception) {}
                        throw e
                    }
                }
                output = socket?.outputStream
                connected.set(true)
                listener.onConnected(safeName(device))
                startReader(listener)
            } catch (e: Exception) {
                connected.set(false)
                listener.onDisconnected("Connect failed: ${e.message ?: "error"}")
                closeInternal()
            }
        }.start()
    }

    private fun startReader(listener: Listener) {
        val sock = socket ?: return
        val t = Thread {
            try {
                val reader = BufferedReader(InputStreamReader(sock.inputStream))
                val sb = StringBuilder()
                while (connected.get()) {
                    val ch = reader.read()
                    if (ch == -1) break
                    val c = ch.toChar()
                    if (c == '\n') {
                        val line = sb.toString().trimEnd('\r')
                        sb.setLength(0)
                        if (line.isNotEmpty()) listener.onLineReceived(line)
                    } else if (c != '\r') {
                        sb.append(c)
                        // safety: avoid runaway buffer
                        if (sb.length > 256) {
                            val line = sb.toString()
                            sb.setLength(0)
                            listener.onLineReceived(line)
                        }
                    }
                }
            } catch (_: Exception) {
                // fall through to disconnect
            } finally {
                if (connected.getAndSet(false) && !closing.get()) {
                    listener.onDisconnected("Connection lost")
                }
                closeInternal()
            }
        }
        readerThread = t
        t.start()
    }

    fun send(text: String, listener: Listener? = null) {
        if (!connected.get()) return
        txExecutor.execute {
            val out = output ?: return@execute
            try {
                out.write(text.toByteArray())
                out.flush()
                listener?.onLog("TX: ${text.replace("\n", "\\n")}")
            } catch (e: Exception) {
                listener?.onLog("TX failed: ${e.message ?: "error"}")
            }
        }
    }

    fun sendCommand(cmd: String, listener: Listener? = null) {
        // Commands are single-line tokens; always send with newline for robustness.
        val msg = if (cmd.endsWith("\n")) cmd else "$cmd\n"
        send(msg, listener)
    }

    fun isConnected(): Boolean = connected.get()

    fun close(listener: Listener? = null, sendStop: Boolean = true) {
        closing.set(true)
        if (sendStop && connected.get()) {
            try {
                output?.write("S\n".toByteArray())
                output?.flush()
                listener?.onLog("TX: S\\n")
            } catch (_: Exception) {}
        }
        closeInternal()
    }

    private fun closeInternal() {
        connected.set(false)
        try { readerThread?.interrupt() } catch (_: Exception) {}
        try { output?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        output = null
        socket = null
        readerThread = null
    }

    private fun safeName(device: BluetoothDevice): String {
        return try { device.name ?: device.address ?: "Unknown device" } catch (_: SecurityException) { device.address ?: "Unknown device" }
    }
}
