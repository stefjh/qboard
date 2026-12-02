package org.example.qvackeyboard.workspaceqr

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.net.Uri
import android.util.Log
import android.util.Size
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Button
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.example.qvackeyboard.platform.AndroidWindowInsets

/** Private camera screen. A one-use handle carries the result without saving QR data in Android state. */
class WorkspaceQrActivity : ComponentActivity() {
    private val analyzer = Executors.newSingleThreadExecutor()
    private val found = AtomicBoolean()
    private val invalidShown = AtomicBoolean()
    private var activeAnalysis: ImageAnalysis? = null
    private var activePreview: Preview? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private val receivedFrame = AtomicBoolean()
    private val cameraHint = Runnable {
        if (found.get() || invalidShown.get() || activeAnalysis == null) return@Runnable
        if (receivedFrame.get()) status.setText(R.string.workspace_qr_closer)
        else {
            Log.w("QBoardScanner", "NO_ANALYSIS_FRAMES")
            showRecovery(R.string.workspace_qr_no_frames)
        }
    }
    private var cameraStarting = false
    private var returningFromSettings = false
    private lateinit var status: TextView
    private lateinit var zoom: Button
    private lateinit var focus: Button
    private lateinit var retry: Button
    private lateinit var preview: PreviewView
    private lateinit var format: QrScanFormat
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (isFinishing || !::format.isInitialized) return@registerForActivityResult
        if (allowed) startCamera() else showRecovery(R.string.workspace_qr_denied)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val requested = WorkspaceScanContract.readFormat(intent)
        if (requested == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        format = requested
        status = TextView(this).apply {
            val gap = (16 * resources.displayMetrics.density).toInt()
            setPadding(gap, gap, gap, gap)
            setText(R.string.workspace_qr_aim)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        preview = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        zoom = Button(this).apply {
            setText(R.string.workspace_qr_zoom_in)
            visibility = View.GONE
            setOnClickListener {
                val active = camera ?: return@setOnClickListener
                val range = active.cameraInfo.zoomState.value ?: return@setOnClickListener
                val next = if (range.zoomRatio > 1.1f) 1f else 2f
                active.cameraControl.setZoomRatio(next.coerceIn(range.minZoomRatio, range.maxZoomRatio))
                setText(if (next > 1f) R.string.workspace_qr_zoom_out else R.string.workspace_qr_zoom_in)
            }
        }
        focus = Button(this).apply {
            setText(R.string.workspace_qr_focus)
            visibility = View.GONE
            setOnClickListener { focusOnCenter() }
        }
        retry = Button(this).apply {
            visibility = View.GONE
            setOnClickListener {
                when {
                    hasCameraPermission() -> { releaseCamera(); startCamera() }
                    shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) -> cameraPermission.launch(Manifest.permission.CAMERA)
                    else -> {
                        returningFromSettings = true
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                }
            }
        }
        val cancel = Button(this).apply {
            setText(android.R.string.cancel)
            setOnClickListener { setResult(RESULT_CANCELED); finish() }
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(zoom, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(focus, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(retry, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(cancel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(controls)
            addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            setOnApplyWindowInsetsListener { view, insets ->
                val space = AndroidWindowInsets.settingsContent(insets)
                view.setPadding(space.left, space.top, space.right, space.bottom)
                insets
            }
        }
        setContentView(root)
        root.requestApplyInsets()
        if (hasCameraPermission()) startCamera()
        else if (savedInstanceState == null) cameraPermission.launch(Manifest.permission.CAMERA)
        else showRecovery(R.string.workspace_qr_denied)
    }

    override fun onResume() {
        super.onResume()
        if (returningFromSettings && ::format.isInitialized) {
            returningFromSettings = false
            if (hasCameraPermission()) startCamera() else showRecovery(R.string.workspace_qr_denied)
        }
    }

    private fun hasCameraPermission() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun showRecovery(message: Int) {
        status.setText(message)
        focus.visibility = View.GONE
        zoom.visibility = View.GONE
        retry.setText(if (hasCameraPermission()) R.string.workspace_qr_retry else R.string.workspace_qr_permissions)
        retry.visibility = View.VISIBLE
        retry.isEnabled = true
    }

    private fun focusOnCenter() {
        val active = camera ?: return
        if (preview.width <= 0 || preview.height <= 0) return
        val point = preview.meteringPointFactory.createPoint(preview.width / 2f, preview.height / 2f)
        val action = FocusMeteringAction.Builder(point).build()
        if (active.cameraInfo.isFocusMeteringSupported(action)) active.cameraControl.startFocusAndMetering(action)
        status.setText(R.string.workspace_qr_closer)
    }

    private fun releaseCamera() {
        status.removeCallbacks(cameraHint)
        activeAnalysis?.clearAnalyzer()
        activeAnalysis?.let { cameraProvider?.unbind(it) }
        activePreview?.let { cameraProvider?.unbind(it) }
        activeAnalysis = null
        activePreview = null
        camera = null
    }

    private fun startCamera() {
        if (activeAnalysis != null || cameraStarting) return
        cameraStarting = true
        retry.isEnabled = false
        val future = try { ProcessCameraProvider.getInstance(this) }
        catch (_: Exception) {
            cameraStarting = false
            showRecovery(R.string.workspace_qr_camera_failed)
            return
        }
        future.addListener({
            if (isFinishing || isDestroyed) { cameraStarting = false; return@addListener }
            try {
                val provider = future.get()
                cameraProvider = provider
                val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA
                    else CameraSelector.DEFAULT_FRONT_CAMERA
                val viewfinder = Preview.Builder().build().apply { setSurfaceProvider(preview.surfaceProvider) }
                val resolution = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(
                    Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .build()
                fun newAnalysis() = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                var analysis = newAnalysis().setResolutionSelector(resolution).build()
                camera = try { provider.bindToLifecycle(this, selector, viewfinder, analysis) }
                catch (_: IllegalArgumentException) {
                    provider.unbind(viewfinder, analysis)
                    analysis = newAnalysis().build()
                    provider.bindToLifecycle(this, selector, viewfinder, analysis)
                }
                activePreview = viewfinder
                activeAnalysis = analysis
                receivedFrame.set(false)
                invalidShown.set(false)
                retry.visibility = View.GONE
                focus.visibility = View.VISIBLE
                status.setText(R.string.workspace_qr_aim)
                status.postDelayed(cameraHint, 5000)
                zoom.setText(R.string.workspace_qr_zoom_in)
                val scanning = analysis
                val decoderError = AtomicBoolean()
                var nextFrameAt = 0L // Owned by the single-threaded analyzer.
                scanning.setAnalyzer(analyzer) { frame ->
                    try {
                        val now = SystemClock.elapsedRealtime()
                        if (!found.get() && now >= nextFrameAt) {
                            if (receivedFrame.compareAndSet(false, true)) {
                                Log.i("QBoardScanner", "ANALYSIS_STARTED ${frame.width}x${frame.height}")
                                runOnUiThread {
                                    if (activeAnalysis === scanning && !found.get() && !invalidShown.get()) {
                                        retry.visibility = View.GONE
                                        focus.visibility = View.VISIBLE
                                        zoom.visibility = if ((camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f) >= 2f)
                                            View.VISIBLE else View.GONE
                                        status.setText(R.string.workspace_qr_scanning)
                                        status.removeCallbacks(cameraHint)
                                        status.postDelayed(cameraHint, 4000)
                                    }
                                }
                            }
                            nextFrameAt = now + 220
                            val decoded = try { QrFrameDecoder.decode(frame) }
                            catch (_: RuntimeException) {
                                if (decoderError.compareAndSet(false, true)) runOnUiThread {
                                    if (activeAnalysis === scanning && !found.get()) {
                                        Log.w("QBoardScanner", "FRAME_DECODE_ERROR")
                                        status.removeCallbacks(cameraHint)
                                        showRecovery(R.string.workspace_qr_decode_failed)
                                    }
                                }
                                null
                            }
                            if (decoded != null) runOnUiThread {
                                if (activeAnalysis === scanning) inspect(decoded)
                            }
                        }
                    }
                    finally { frame.close() }
                }
            } catch (_: Exception) { releaseCamera(); showRecovery(R.string.workspace_qr_camera_failed) }
            finally { cameraStarting = false; retry.isEnabled = true }
        }, mainExecutor)
    }

    private fun inspect(decoded: String) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || isFinishing) return
        if (!format.accepts(decoded)) {
            if (invalidShown.compareAndSet(false, true)) {
                Log.i("QBoardScanner", "OTHER_QR_TYPE")
                status.setText(R.string.workspace_qr_wrong)
            }
            return
        }
        if (!found.compareAndSet(false, true)) return
        Log.i("QBoardScanner", "INVITATION_DECODED")
        setResult(RESULT_OK, WorkspaceScanContract.result(decoded))
        finish()
    }

    override fun onDestroy() {
        if (::status.isInitialized) releaseCamera()
        analyzer.shutdownNow()
        super.onDestroy()
    }
}
