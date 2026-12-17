package com.example.rccar

import android.app.Application
import android.bluetooth.BluetoothDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class UiState(
    val connected: Boolean = false,
    val deviceName: String = "",
    val status: String = "Disconnected",
    val telemetry: Telemetry = Telemetry(),
    val lastTelemetryMs: Long = 0L,
    val debugLog: String = "",
    val noData: Boolean = true,
    val activeDrive: String? = null
)

class MainViewModel(app: Application) : AndroidViewModel(app), BtClient.Listener {
    private val bt = BtClient(app.applicationContext)

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui

    private var holdJob: Job? = null
    private var watchdogJob: Job? = null
    private var lastServoSentMs = 0L
    private var pendingServoAngle: Int? = null

    fun isBluetoothEnabled(): Boolean = bt.isEnabled()
    fun pairedDevices(): List<BluetoothDevice> = bt.pairedDevices()
    fun isConnected(): Boolean = bt.isConnected()

    fun connect(device: BluetoothDevice) {
        val label = deviceLabel(device)
        appendLog("Connecting to $label")
        _ui.update { it.copy(status = "Connecting to $label...") }
        bt.connect(device, this)
        ensureWatchdog()
    }

    fun disconnect() {
        holdJob?.cancel()
        bt.close(this, sendStop = true)
        _ui.update {
            it.copy(
                connected = false,
                status = "Disconnected",
                deviceName = "",
                noData = true,
                activeDrive = null
            )
        }
        appendLog("Disconnected by user")
    }

    fun startHold(command: String) {
        holdJob?.cancel()
        _ui.update { it.copy(activeDrive = command) }
        holdJob = viewModelScope.launch {
            while (isActive && bt.isConnected()) {
                bt.sendCommand(command, this@MainViewModel)
                delay(100)
            }
        }
    }

    fun stopHold() {
        holdJob?.cancel()
        holdJob = null
        _ui.update { it.copy(activeDrive = null) }
        if (bt.isConnected()) bt.sendCommand("S", this)
    }

    fun sendOnce(command: String) {
        if (command == "S") {
            holdJob?.cancel()
            holdJob = null
            _ui.update { it.copy(activeDrive = null) }
        }
        if (bt.isConnected()) bt.sendCommand(command, this)
    }

    fun onServoChanged(angle: Int) {
        val now = System.currentTimeMillis()
        if (now - lastServoSentMs >= 50) {
            lastServoSentMs = now
            pendingServoAngle = null
            if (bt.isConnected()) bt.sendCommand("V$angle", this)
        } else {
            pendingServoAngle = angle
            // schedule trailing send
            viewModelScope.launch {
                delay(55)
                val pending = pendingServoAngle ?: return@launch
                val now2 = System.currentTimeMillis()
                if (now2 - lastServoSentMs >= 50 && bt.isConnected()) {
                    lastServoSentMs = now2
                    pendingServoAngle = null
                    bt.sendCommand("V$pending", this@MainViewModel)
                }
            }
        }
    }

    fun clearLog() {
        _ui.update { it.copy(debugLog = "") }
    }

    private fun ensureWatchdog() {
        if (watchdogJob != null) return
        watchdogJob = viewModelScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                _ui.update { s ->
                    val noData = !s.connected || s.lastTelemetryMs == 0L || (now - s.lastTelemetryMs > 3000)
                    if (noData != s.noData) s.copy(noData = noData) else s
                }
                delay(500)
            }
        }
    }

    override fun onConnected(name: String) {
        _ui.update { it.copy(connected = true, deviceName = name, status = "Connected: $name", noData = true) }
        appendLog("Connected to $name")
    }

    override fun onDisconnected(reason: String) {
        holdJob?.cancel()
        _ui.update { it.copy(connected = false, status = reason, noData = true, activeDrive = null) }
        appendLog("Disconnected: $reason")
    }

    override fun onLineReceived(line: String) {
        val t = Telemetry.parse(line)
        if (t != null) {
            val now = System.currentTimeMillis()
            _ui.update { it.copy(telemetry = t, lastTelemetryMs = now, noData = false) }
        }
        appendLog("RX: $line")
    }

    override fun onLog(message: String) {
        appendLog(message)
    }

    private fun appendLog(msg: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        _ui.update { current ->
            val next = ("[$ts] $msg\n" + current.debugLog).take(4000)
            current.copy(debugLog = next)
        }
    }

    fun deviceLabel(device: BluetoothDevice): String {
        return try { device.name ?: device.address ?: "Unknown" } catch (_: SecurityException) { device.address ?: "Unknown" }
    }

    override fun onCleared() {
        super.onCleared()
        try { bt.close(null, sendStop = true) } catch (_: Exception) {}
    }
}
