package com.cepcam.ipwebcam

import android.Manifest
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraFilter
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

data class LensOption(val cameraId: String, val label: String)

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var tvStatusBadge: TextView
    private lateinit var tvViewerCount: TextView
    private lateinit var tvLocalVideoUrl: TextView
    private lateinit var tvExternalVideoUrl: TextView
    private lateinit var tvPanelSummary: TextView
    private lateinit var tvFpsValue: TextView
    private lateinit var tvQualityValue: TextView
    private lateinit var tvScheduleStatus: TextView

    private lateinit var btnToggleServer: FloatingActionButton
    private lateinit var btnSwitchCamera: FloatingActionButton
    private lateinit var btnTorch: FloatingActionButton
    private lateinit var btnNightBoost: FloatingActionButton
    private lateinit var btnThemeToggle: ImageButton

    private lateinit var spinnerCamera: Spinner
    private lateinit var spinnerResolution: Spinner
    private lateinit var sliderFps: Slider
    private lateinit var sliderQuality: Slider

    private lateinit var switchSchedule: SwitchMaterial
    private lateinit var btnStartTime: MaterialButton
    private lateinit var btnEndTime: MaterialButton

    private lateinit var etPort: TextInputEditText
    private lateinit var switchAuth: SwitchMaterial
    private lateinit var authFields: LinearLayout
    private lateinit var etUser: TextInputEditText
    private lateinit var etPass: TextInputEditText

    private var camera: Camera? = null
    private var lensOptions: List<LensOption> = emptyList()
    private var selectedCameraIndex = 0
    private var torchEnabled = false
    private var nightBoostEnabled = false
    private var server: MjpegHttpServer? = null
    private var externalIp: String? = null
    private var lastFrameSentAt = 0L

    private val resOptions = listOf(
        "360p (640x360)" to Size(640, 360),
        "480p (854x480)" to Size(854, 480),
        "720p HD (1280x720)" to Size(1280, 720),
        "1080p Full HD (1920x1080)" to Size(1920, 1080)
    )
    private var selectedResIndex = 2

    private var startMinutes = 8 * 60
    private var endMinutes = 22 * 60
    private val scheduleHandler = Handler(Looper.getMainLooper())
    private val scheduleRunnable = object : Runnable {
        override fun run() {
            checkSchedule()
            scheduleHandler.postDelayed(this, 15000L)
        }
    }

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            loadCameraLenses()
            startCamera()
        } else {
            toast("Kamera izni gerekli.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences("cepcam", Context.MODE_PRIVATE)
        val dark = prefs.getBoolean("dark_mode", true)
        AppCompatDelegate.setDefaultNightMode(
            if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()

        startMinutes = prefs.getInt("sched_start", 8 * 60)
        endMinutes = prefs.getInt("sched_end", 22 * 60)
        switchSchedule.isChecked = prefs.getBoolean("sched_enabled", false)
        updateScheduleButtons()

        btnThemeToggle.setImageResource(if (dark) R.drawable.ic_sun else R.drawable.ic_moon)
        btnThemeToggle.setOnClickListener {
            val newDark = !prefs.getBoolean("dark_mode", true)
            prefs.edit().putBoolean("dark_mode", newDark).apply()
            AppCompatDelegate.setDefaultNightMode(
                if (newDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
        }

        setupResolutionSpinner()
        setupSliders()
        setupSchedule(prefs)
        setupButtons()
        setupWatchers()

        refreshUrls()
        fetchExternalIp()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            loadCameraLenses()
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }

        scheduleHandler.post(scheduleRunnable)
    }

    private fun bindViews() {
        previewView = findViewById(R.id.previewView)
        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        tvViewerCount = findViewById(R.id.tvViewerCount)
        tvLocalVideoUrl = findViewById(R.id.tvLocalVideoUrl)
        tvExternalVideoUrl = findViewById(R.id.tvExternalVideoUrl)
        tvPanelSummary = findViewById(R.id.tvPanelSummary)
        tvFpsValue = findViewById(R.id.tvFpsValue)
        tvQualityValue = findViewById(R.id.tvQualityValue)
        tvScheduleStatus = findViewById(R.id.tvScheduleStatus)

        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnSwitchCamera = findViewById(R.id.btnSwitchCamera)
        btnTorch = findViewById(R.id.btnTorch)
        btnNightBoost = findViewById(R.id.btnNightBoost)
        btnThemeToggle = findViewById(R.id.btnThemeToggle)

        spinnerCamera = findViewById(R.id.spinnerCamera)
        spinnerResolution = findViewById(R.id.spinnerResolution)
        sliderFps = findViewById(R.id.sliderFps)
        sliderQuality = findViewById(R.id.sliderQuality)

        switchSchedule = findViewById(R.id.switchSchedule)
        btnStartTime = findViewById(R.id.btnStartTime)
        btnEndTime = findViewById(R.id.btnEndTime)

        etPort = findViewById(R.id.etPort)
        switchAuth = findViewById(R.id.switchAuth)
        authFields = findViewById(R.id.authFields)
        etUser = findViewById(R.id.etUser)
        etPass = findViewById(R.id.etPass)
    }

    private fun setupResolutionSpinner() {
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            resOptions.map { it.first }
        )
        spinnerResolution.adapter = adapter
        spinnerResolution.setSelection(selectedResIndex)
        spinnerResolution.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (selectedResIndex != pos) {
                    selectedResIndex = pos
                    startCamera()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupSliders() {
        sliderFps.addOnChangeListener { _, value, _ ->
            tvFpsValue.text = "${value.toInt()} fps"
        }
        sliderQuality.addOnChangeListener { _, value, _ ->
            tvQualityValue.text = "%${value.toInt()}"
        }
    }

    private fun setupSchedule(prefs: android.content.SharedPreferences) {
        switchSchedule.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("sched_enabled", checked).apply()
            updateScheduleButtons()
            checkSchedule()
        }
        btnStartTime.setOnClickListener {
            TimePickerDialog(this, { _, h, m ->
                startMinutes = h * 60 + m
                prefs.edit().putInt("sched_start", startMinutes).apply()
                updateScheduleButtons()
                checkSchedule()
            }, startMinutes / 60, startMinutes % 60, true).show()
        }
        btnEndTime.setOnClickListener {
            TimePickerDialog(this, { _, h, m ->
                endMinutes = h * 60 + m
                prefs.edit().putInt("sched_end", endMinutes).apply()
                updateScheduleButtons()
                checkSchedule()
            }, endMinutes / 60, endMinutes % 60, true).show()
        }
    }

    private fun formatMinutes(total: Int): String {
        return String.format(Locale.US, "%02d:%02d", (total / 60) % 24, total % 60)
    }

    private fun updateScheduleButtons() {
        val startStr = formatMinutes(startMinutes)
        val endStr = formatMinutes(endMinutes)
        btnStartTime.text = "Başlangıç: $startStr"
        btnEndTime.text = "Bitiş: $endStr"
        tvScheduleStatus.text = if (switchSchedule.isChecked) {
            "Aktif: Her gün $startStr – $endStr arası otomatik yayın"
        } else {
            "Kapalı (gece aralığı ör. 22:00 – 06:00 desteklenir)"
        }
    }

    private fun checkSchedule() {
        if (!switchSchedule.isChecked) return
        val cal = Calendar.getInstance()
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val inWindow = if (startMinutes <= endMinutes) {
            nowMin in startMinutes until endMinutes
        } else {
            nowMin >= startMinutes || nowMin < endMinutes
        }
        if (inWindow && server == null) {
            startServer()
        } else if (!inWindow && server != null) {
            stopServer()
        }
    }

    private fun setupButtons() {
        btnToggleServer.setOnClickListener {
            if (server == null) startServer() else stopServer()
        }

        btnSwitchCamera.setOnClickListener {
            if (lensOptions.isEmpty()) return@setOnClickListener
            selectedCameraIndex = (selectedCameraIndex + 1) % lensOptions.size
            spinnerCamera.setSelection(selectedCameraIndex)
        }

        btnTorch.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            if (!cam.cameraInfo.hasFlashUnit()) {
                toast("Bu kamerada flaş yok.")
                return@setOnClickListener
            }
            torchEnabled = !torchEnabled
            cam.cameraControl.enableTorch(torchEnabled)
            updateIconButtonStates()
        }

        btnNightBoost.setOnClickListener {
            nightBoostEnabled = !nightBoostEnabled
            applyExposureBoost()
            updateIconButtonStates()
        }

        findViewById<ImageButton>(R.id.btnCopyLocalVideo).setOnClickListener {
            copyText(tvLocalVideoUrl.text.toString(), "Video linki kopyalandı")
        }
        findViewById<ImageButton>(R.id.btnCopyExternal).setOnClickListener {
            copyText(tvExternalVideoUrl.text.toString(), "Dış IP linki kopyalandı")
        }
        findViewById<MaterialButton>(R.id.btnCopyLocalWeb).setOnClickListener {
            val localIp = getLocalIpAddress() ?: "192.168.1.X"
            copyText("http://$localIp:${getPort()}/", "Web panel linki kopyalandı")
        }
        findViewById<MaterialButton>(R.id.btnShareInfo).setOnClickListener {
            val msg = buildString {
                appendLine("CepCam Canlı Kamera Ayarları:")
                appendLine("Video (VLC/OBS/NVR): ${tvLocalVideoUrl.text}")
                if (externalIp != null) appendLine("Dış IP Video: ${tvExternalVideoUrl.text}")
                appendLine()
                appendLine(tvPanelSummary.text)
            }
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, msg)
            }, "Ayarları Paylaş"))
        }
    }

    private fun updateIconButtonStates() {
        val activeBg = ContextCompat.getColor(this, R.color.accent_amber)
        val nightBg = ContextCompat.getColor(this, R.color.accent_green)
        val idleBg = ContextCompat.getColor(this, R.color.icon_btn_bg)
        val idleTint = ContextCompat.getColor(this, R.color.icon_btn_tint)

        btnTorch.setImageResource(if (torchEnabled) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
        btnTorch.backgroundTintList = ColorStateList.valueOf(if (torchEnabled) activeBg else idleBg)
        btnTorch.imageTintList = ColorStateList.valueOf(if (torchEnabled) 0xFF000000.toInt() else idleTint)

        btnNightBoost.backgroundTintList = ColorStateList.valueOf(if (nightBoostEnabled) nightBg else idleBg)
        btnNightBoost.imageTintList = ColorStateList.valueOf(if (nightBoostEnabled) 0xFF000000.toInt() else idleTint)
    }

    private fun setupWatchers() {
        switchAuth.setOnCheckedChangeListener { _, checked ->
            authFields.visibility = if (checked) View.VISIBLE else View.GONE
            refreshUrls()
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { refreshUrls() }
        }
        etPort.addTextChangedListener(watcher)
        etUser.addTextChangedListener(watcher)
        etPass.addTextChangedListener(watcher)
    }

    private fun loadCameraLenses() {
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val list = mutableListOf<LensOption>()
        var backIdx = 0
        var frontIdx = 0

        try {
            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val focal = focalLengths?.firstOrNull()

                val label = when (facing) {
                    CameraCharacteristics.LENS_FACING_BACK -> {
                        backIdx++
                        val lensHint = when {
                            focal != null && focal < 2.8f -> "Geniş Açı"
                            focal != null && focal > 7.0f -> "Telefoto / Zoom"
                            backIdx == 1 -> "Ana Kamera"
                            else -> "Ek Lens"
                        }
                        "Arka #$id ($lensHint${if (focal != null) " • ${String.format(Locale.US, "%.1f", focal)}mm" else ""})"
                    }
                    CameraCharacteristics.LENS_FACING_FRONT -> {
                        frontIdx++
                        "Ön #$id (${if (frontIdx == 1) "Selfie" else "Geniş Ön"})"
                    }
                    else -> "Kamera #$id"
                }
                list.add(LensOption(id, label))
            }
        } catch (_: Exception) {}

        lensOptions = list
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, list.map { it.label })
        spinnerCamera.adapter = adapter
        spinnerCamera.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedCameraIndex = pos
                torchEnabled = false
                updateIconButtonStates()
                startCamera()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val targetSize = resOptions[selectedResIndex].second

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            @Suppress("DEPRECATION")
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(targetSize)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build().also { ia ->
                    ia.setAnalyzer(analysisExecutor) { image ->
                        val now = System.currentTimeMillis()
                        val minGap = (1000L / sliderFps.value.toInt().coerceIn(1, 30)).coerceAtLeast(30L)
                        if (server != null && now - lastFrameSentAt >= minGap) {
                            lastFrameSentAt = now
                            val jpeg = imageProxyToJpeg(image, sliderQuality.value.toInt().coerceIn(30, 95))
                            if (jpeg != null) server?.updateFrame(jpeg)
                        }
                        image.close()
                    }
                }

            val selectedId = lensOptions.getOrNull(selectedCameraIndex)?.cameraId
            val selector = if (selectedId != null) {
                CameraSelector.Builder()
                    .addCameraFilter(CameraFilter { infos ->
                        infos.filter { Camera2CameraInfo.from(it).cameraId == selectedId }
                    })
                    .build()
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, analysis)
                applyExposureBoost()
            } catch (_: Exception) {
                try {
                    provider.unbindAll()
                    camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (_: Exception) {
                    toast("Seçilen kamera açılamadı.")
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun applyExposureBoost() {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        cam.cameraControl.setExposureCompensationIndex(
            if (nightBoostEnabled) state.exposureCompensationRange.upper else 0
        )
    }

    private fun startServer() {
        val port = getPort()
        val auth = switchAuth.isChecked
        val user = if (auth) etUser.text?.toString()?.trim() else null
        val pass = if (auth) etPass.text?.toString() else null

        if (auth && (user.isNullOrEmpty() || pass.isNullOrEmpty())) {
            toast("Kullanıcı adı ve parolayı doldurun.")
            return
        }

        val srv = MjpegHttpServer(
            port = port,
            username = user,
            password = pass,
            getTargetFps = { sliderFps.value.toInt() },
            onViewerCountChanged = { count -> runOnUiThread { tvViewerCount.text = "$count izleyici" } }
        )
        srv.start()
        server = srv

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        btnToggleServer.setImageResource(R.drawable.ic_stop)
        btnToggleServer.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_red))
        tvStatusBadge.text = "● CANLI • $port"
        refreshUrls()
        toast("Yayın başladı!")
    }

    private fun stopServer() {
        server?.stop()
        server = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        btnToggleServer.setImageResource(R.drawable.ic_play)
        btnToggleServer.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_blue))
        tvStatusBadge.text = "● Hazır"
        tvViewerCount.text = "0 izleyici"
    }

    private fun getPort(): Int {
        return etPort.text?.toString()?.toIntOrNull()?.coerceIn(1024, 65535) ?: 8080
    }

    private fun refreshUrls() {
        val localIp = getLocalIpAddress() ?: "192.168.1.X"
        val port = getPort()
        val authOn = switchAuth.isChecked
        val u = etUser.text?.toString()?.trim().orEmpty()
        val p = etPass.text?.toString().orEmpty()
        val authPrefix = if (authOn && u.isNotEmpty() && p.isNotEmpty()) "$u:$p@" else ""

        tvLocalVideoUrl.text = "http://$authPrefix$localIp:$port/video"
        tvExternalVideoUrl.text = if (externalIp != null) {
            "http://$authPrefix$externalIp:$port/video"
        } else {
            "Dış IP alınamadı (Wi-Fi / İnternet)"
        }

        val authLine = if (authOn) "Kullanıcı: $u  |  Parola: $p" else "Şifre: Kapalı"
        tvPanelSummary.text =
            "Protokol : HTTP / MJPEG\n" +
            "Host/IP  : $localIp\n" +
            "Port     : $port\n" +
            "Video    : /video\n" +
            "Fotoğraf : /shot.jpg\n" +
            authLine
    }

    private fun getLocalIpAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) return addr.hostAddress
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun fetchExternalIp() {
        ioExecutor.execute {
            try {
                val ip = URL("https://api.ipify.org").readText().trim()
                if (ip.isNotEmpty() && ip.length <= 45) {
                    externalIp = ip
                    runOnUiThread { refreshUrls() }
                }
            } catch (_: Exception) {}
        }
    }

    private fun imageProxyToJpeg(image: ImageProxy, quality: Int): ByteArray? {
        return try {
            val yBuffer = image.planes[0].buffer
            val uBuffer = image.planes[1].buffer
            val vBuffer = image.planes[2].buffer
            val ySize = yBuffer.remaining()
            val uSize = uBuffer.remaining()
            val vSize = vBuffer.remaining()
            val nv21 = ByteArray(ySize + uSize + vSize)
            yBuffer.get(nv21, 0, ySize)
            vBuffer.get(nv21, ySize, vSize)
            uBuffer.get(nv21, ySize + vSize, uSize)

            val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
            val rawOut = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), quality, rawOut)
            val rawBytes = rawOut.toByteArray()

            val rotation = image.imageInfo.rotationDegrees
            if (rotation == 0) return rawBytes

            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            val rotOut = ByteArrayOutputStream()
            rotated.compress(Bitmap.CompressFormat.JPEG, quality, rotOut)
            bmp.recycle()
            rotated.recycle()
            rotOut.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun copyText(text: String, msg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("CepCam", text))
        toast(msg)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        scheduleHandler.removeCallbacks(scheduleRunnable)
        stopServer()
        analysisExecutor.shutdown()
        ioExecutor.shutdown()
        super.onDestroy()
    }
}
