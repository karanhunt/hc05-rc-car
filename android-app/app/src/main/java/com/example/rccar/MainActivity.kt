package com.example.rccar

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.rccar.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val vm: MainViewModel by viewModels()

    private var paired: List<BluetoothDevice> = emptyList()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshDevices() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setupUi()
        observeState()
        ensurePermissions()
        refreshDevices()
    }

    private fun setupUi() {
        binding.btnRefresh.setOnClickListener {
            ensurePermissions()
            refreshDevices()
        }

        binding.btnConnect.setOnClickListener {
            val idx = binding.spinnerDevices.selectedItemPosition
            val device = paired.getOrNull(idx)
            if (device == null) {
                Toast.makeText(this, "No paired device selected", Toast.LENGTH_SHORT).show()
            } else {
                ensurePermissions()
                vm.connect(device)
            }
        }

        binding.btnDisconnect.setOnClickListener { vm.disconnect() }

        bindHoldButton(binding.btnForward, "F")
        bindHoldButton(binding.btnBackward, "B")
        bindHoldButton(binding.btnLeft, "L")
        bindHoldButton(binding.btnRight, "R")

        binding.btnStop.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            vm.sendOnce("S")
        }

        binding.servoSlider.addOnChangeListener { _, value, fromUser ->
            val angle = value.toInt()
            binding.txtServoValue.text = "${angle}°"
            if (fromUser) vm.onServoChanged(angle)
        }
        binding.servoSlider.value = 90f
        binding.txtServoValue.text = "90°"

        binding.btnServo0.setOnClickListener { setServoPreset(0) }
        binding.btnServo90.setOnClickListener { setServoPreset(90) }
        binding.btnServo180.setOnClickListener { setServoPreset(180) }

        binding.txtDebug.movementMethod = ScrollingMovementMethod()
        val updateDebugVisibility: (Boolean) -> Unit = { show ->
            binding.debugPanel.visibility = if (show) View.VISIBLE else View.GONE
            binding.rightControlsPanel.visibility = if (show) View.INVISIBLE else View.VISIBLE
        }
        updateDebugVisibility(binding.switchDebug.isChecked)
        binding.switchDebug.setOnCheckedChangeListener { _, checked ->
            updateDebugVisibility(checked)
        }
        binding.btnClearLog.setOnClickListener { vm.clearLog() }
        binding.btnCloseLog.setOnClickListener { binding.switchDebug.isChecked = false }
    }

    private fun setServoPreset(angle: Int) {
        val clamped = angle.coerceIn(0, 180)
        binding.servoSlider.value = clamped.toFloat()
        binding.txtServoValue.text = "${clamped}°"
        vm.onServoChanged(clamped)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindHoldButton(view: View, command: String) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    vm.startHold(command)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    vm.stopHold()
                    true
                }
                else -> false
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.ui.collect { s ->
                    applyStatusPill(s.status, s.connected)
                    binding.btnDisconnect.isEnabled = s.connected
                    binding.btnDisconnect.alpha = if (s.connected) 1f else 0.45f
                    binding.btnConnect.isEnabled = !s.connected
                    binding.btnConnect.alpha = if (!s.connected) 1f else 0.45f

                    binding.txtDriveHint.text = when (s.activeDrive) {
                        "F" -> "Moving forward"
                        "B" -> "Moving backward"
                        "L" -> "Spinning left"
                        "R" -> "Spinning right"
                        else -> getString(R.string.label_hold_to_move)
                    }

                    val noData = s.noData
                    val t = s.telemetry

                    // Distance card
                    val dist = t.distanceCm
                    val distText = if (noData || dist == null) "--" else "$dist cm"
                    binding.txtDistance.text = distText
                    val danger = !noData && dist != null && dist in 1..14
                    binding.txtDistance.setTextColor(
                        color(if (danger) R.color.danger else R.color.text_primary)
                    )
                    binding.cardDistance.setCardBackgroundColor(
                        color(if (danger) R.color.danger_soft else R.color.surface_card)
                    )
                    binding.cardDistance.strokeColor = color(
                        if (danger) R.color.danger_border else R.color.stroke_card
                    )
                    binding.txtDistanceState.text = when {
                        noData || dist == null -> "HC-SR04"
                        danger -> "Obstacle (<15 cm)"
                        dist == 0 -> "Out of range"
                        else -> "Clear"
                    }
                    binding.txtDistanceState.setTextColor(
                        color(
                            when {
                                danger -> R.color.danger_text
                                !noData && dist != null && dist > 0 -> R.color.ok_text
                                else -> R.color.text_muted
                            }
                        )
                    )

                    // Gas (MQ-2 raw)
                    val gas = if (noData) null else t.gasRaw
                    binding.txtGas.text = if (gas == null) "--" else "$gas / 1023"
                    binding.gasBar.progress = (gas ?: 0).coerceIn(0, 1023)
                    val gasColor = when {
                        gas == null -> R.color.track_neutral
                        gas >= 600 -> R.color.danger
                        gas >= 300 -> R.color.warn
                        else -> R.color.ok
                    }
                    binding.gasBar.setIndicatorColor(color(gasColor))

                    // Temperature & Humidity
                    binding.txtTemp.text = if (noData || t.tempC == null) "--" else "${t.tempC} °C"
                    binding.txtHumidity.text = if (noData || t.humidityPct == null) "--" else "${t.humidityPct} %"

                    // Soil moisture
                    val soil = if (noData) null else t.soilPct
                    binding.txtSoil.text = if (soil == null) "--" else "$soil %"
                    binding.soilBar.progress = (soil ?: 0).coerceIn(0, 100)

                    // Servo sync without fighting user drag
                    if (!noData && t.servoAngle != null && !binding.servoSlider.isPressed) {
                        val clamped = t.servoAngle.coerceIn(0, 180)
                        if (kotlin.math.abs(binding.servoSlider.value - clamped) > 2) {
                            binding.servoSlider.value = clamped.toFloat()
                            binding.txtServoValue.text = "${clamped}°"
                        }
                    }

                    // Link & Raw telemetry
                    binding.txtLinkBadge.text = when {
                        !s.connected -> "Offline"
                        noData -> "Waiting for data"
                        else -> "Live"
                    }
                    binding.txtLinkBadge.setTextColor(
                        color(
                            when {
                                s.connected && !noData -> R.color.ok_text
                                s.connected -> R.color.warn_text
                                else -> R.color.text_muted
                            }
                        )
                    )
                    binding.txtRaw.text = if (t.raw.isBlank()) "Raw: --" else "Raw: ${t.raw}"
                    binding.txtDebug.text = s.debugLog.ifBlank { "(no log yet)" }
                }
            }
        }
    }

    private fun applyStatusPill(text: String, connected: Boolean) {
        binding.txtStatus.text = text
        binding.statusPill.backgroundTintList = ColorStateList.valueOf(
            color(if (connected) R.color.ok_soft else R.color.danger_soft)
        )
        binding.statusDot.backgroundTintList = ColorStateList.valueOf(
            color(if (connected) R.color.ok else R.color.danger)
        )
        binding.txtStatus.setTextColor(
            color(if (connected) R.color.ok_text else R.color.danger_text)
        )
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun ensurePermissions() {
        val needed = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun requiredPermissions(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun refreshDevices() {
        val hasPerms = requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (!hasPerms) {
            applyStatusPill("Bluetooth permission required", connected = false)
            return
        }
        if (!vm.isBluetoothEnabled()) {
            applyStatusPill("Bluetooth is off", connected = false)
        }

        paired = vm.pairedDevices()
        val labels = if (paired.isEmpty()) {
            listOf("No paired devices (pair HC-05 in system Bluetooth)")
        } else {
            paired.map { d ->
                val name = vm.deviceLabel(d)
                if (name.contains("HC-05", ignoreCase = true) || name.contains("HC05", ignoreCase = true)) "★ $name" else name
            }
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerDevices.adapter = adapter

        // preselect HC-05 if present
        val idx = paired.indexOfFirst { vm.deviceLabel(it).contains("HC", ignoreCase = true) }
        if (idx >= 0) binding.spinnerDevices.setSelection(idx)
    }

    override fun onDestroy() {
        if (isFinishing) {
            vm.disconnect()
        }
        super.onDestroy()
    }
}
