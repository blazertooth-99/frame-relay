package com.camflow.core.display

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.exifinterface.media.ExifInterface
import com.camflow.core.imaging.QrGenerator
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Backup HDMI external display controller backed by Android's [Presentation] API.
 *
 * Stores [Context.getApplicationContext] for [DisplayManager] and holds only a [WeakReference]
 * to the active host [Activity] required for the [Presentation] window token (cleared on detach).
 * All lifecycle mutations are serialized onto the Android Main thread.
 */
class HdmiPresentationManager(
    context: Context,
    private val broadcaster: DisplayStateBroadcaster,
) {
    private val appContext: Context = context.applicationContext
    private val displayManager: DisplayManager? =
        appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isStarted: Boolean = false
    private var activityRef: WeakReference<Activity>? = null
    private var activePresentation: CamFlowHdmiPresentation? = null

    private val _hdmiState = MutableStateFlow(HdmiDisplayState())
    val hdmiState: StateFlow<HdmiDisplayState> = _hdmiState.asStateFlow()

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            refreshPresentationDisplayOnMain()
        }

        override fun onDisplayRemoved(displayId: Int) {
            val currentId = activePresentation?.display?.displayId
            if (currentId == displayId) {
                dismissActivePresentationOnMain()
            }
            refreshPresentationDisplayOnMain()
        }

        override fun onDisplayChanged(displayId: Int) {
            refreshPresentationDisplayOnMain()
        }
    }

    fun attachActivity(activity: Activity) {
        runOnMainThread {
            activityRef = WeakReference(activity)
            if (isStarted) {
                refreshPresentationDisplayOnMain()
            }
        }
    }

    fun detachActivity(activity: Activity) {
        runOnMainThread {
            if (activityRef?.get() === activity) {
                activityRef = null
                dismissActivePresentationOnMain()
                if (isStarted) {
                    refreshPresentationDisplayOnMain()
                }
            }
        }
    }

    fun start() {
        runOnMainThread {
            if (isStarted) return@runOnMainThread
            isStarted = true
            displayManager?.registerDisplayListener(displayListener, mainHandler)
            refreshPresentationDisplayOnMain()
        }
    }

    fun stop() {
        runOnMainThread {
            if (!isStarted) return@runOnMainThread
            isStarted = false
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            dismissActivePresentationOnMain()
            _hdmiState.value = HdmiDisplayState()
        }
    }

    private fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun refreshPresentationDisplayOnMain() {
        val manager = displayManager
        if (!isStarted || manager == null) return

        val displays = manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        val targetDisplay = displays.firstOrNull()
        if (targetDisplay == null) {
            dismissActivePresentationOnMain()
            _hdmiState.value = HdmiDisplayState()
            return
        }

        val hostActivity = activityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        if (hostActivity == null) {
            dismissActivePresentationOnMain()
            _hdmiState.value = HdmiDisplayState(
                isConnected = true,
                displayId = targetDisplay.displayId,
                displayName = targetDisplay.name,
                isShowing = false,
                lastError = "No active Activity attached for HDMI Presentation",
            )
            return
        }

        val currentPresentation = activePresentation
        if (currentPresentation != null && currentPresentation.display.displayId == targetDisplay.displayId) {
            _hdmiState.value = HdmiDisplayState(
                isConnected = true,
                displayId = targetDisplay.displayId,
                displayName = targetDisplay.name,
                isShowing = currentPresentation.isShowing,
                lastError = null,
            )
            return
        }

        dismissActivePresentationOnMain()
        val presentation = CamFlowHdmiPresentation(
            outerContext = hostActivity,
            display = targetDisplay,
            broadcaster = broadcaster,
        )
        var showError: String? = null
        val shown = try {
            presentation.show()
            true
        } catch (err: Exception) {
            showError = err.message ?: err::class.java.simpleName
            runCatching { presentation.dismiss() }
            false
        }

        if (shown) {
            activePresentation = presentation
        }

        _hdmiState.value = HdmiDisplayState(
            isConnected = true,
            displayId = targetDisplay.displayId,
            displayName = targetDisplay.name,
            isShowing = shown,
            lastError = showError,
        )
    }

    private fun dismissActivePresentationOnMain() {
        val existing = activePresentation
        activePresentation = null
        if (existing != null) {
            runCatching { existing.dismiss() }
        }
    }

    companion object {
        const val PHOTO_WEIGHT: Float = 0.65f
        const val QR_WEIGHT: Float = 0.35f
        const val QR_BG_COLOR: Int = 0xFFFFFFFF.toInt()
        const val DARK_BG_COLOR: Int = 0xFF18181B.toInt()

        internal const val QR_FG_COLOR: Int = 0xFF09090B.toInt()
        internal const val STAGE_BG_COLOR: Int = 0xFF0F172A.toInt()
        internal const val BAR_BG_COLOR: Int = 0xFF222226.toInt()
        internal const val TEXT_PRIMARY_COLOR: Int = 0xFFF4F4F5.toInt()
        internal const val QR_MUTED_COLOR: Int = 0xFF47474F.toInt()
        internal const val MAX_PHOTO_DECODE_EDGE_PX: Int = 2048
        internal const val QR_BITMAP_SIZE_PX: Int = 512
    }
}

/**
 * Lightweight programmatic HDMI [Presentation] mirroring [DisplayStateBroadcaster]:
 * 65% dark photo stage + 35% pure `#FFFFFF` QR panel (collapsed to 100% photo in Offline Mode).
 */
class CamFlowHdmiPresentation(
    outerContext: Context,
    display: Display,
    private val broadcaster: DisplayStateBroadcaster,
) : Presentation(outerContext, display) {

    private var presentationScope: CoroutineScope? = null

    private lateinit var photoImageView: ImageView
    private lateinit var idleTextView: TextView
    private lateinit var metaBarTextView: TextView
    private lateinit var qrPanelLayout: LinearLayout
    private lateinit var qrImageView: ImageView
    private lateinit var qrHeadlineView: TextView
    private lateinit var qrStatusView: TextView

    private var currentPhotoPath: String? = null
    private var currentPhotoBitmap: Bitmap? = null
    private var currentQrUrl: String? = null
    private var currentQrBitmap: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRootLayout())
    }

    override fun onStart() {
        super.onStart()
        presentationScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        presentationScope = scope
        scope.launch {
            broadcaster.state.collectLatest { frameState ->
                renderState(frameState)
            }
        }
    }

    override fun onStop() {
        presentationScope?.cancel()
        presentationScope = null
        clearPhotoBitmap()
        clearQrBitmap()
        super.onStop()
    }

    private fun buildRootLayout(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(HdmiPresentationManager.DARK_BG_COLOR)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        val leftPane = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(HdmiPresentationManager.STAGE_BG_COLOR)
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                HdmiPresentationManager.PHOTO_WEIGHT,
            )
        }

        val photoStage = FrameLayout(context).apply {
            setBackgroundColor(HdmiPresentationManager.STAGE_BG_COLOR)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }

        photoImageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        idleTextView = TextView(context).apply {
            text = "Ready for capture"
            setTextColor(HdmiPresentationManager.TEXT_PRIMARY_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }

        photoStage.addView(photoImageView)
        photoStage.addView(idleTextView)

        metaBarTextView = TextView(context).apply {
            text = "STANDBY · LOCAL HDMI DISPLAY"
            setBackgroundColor(HdmiPresentationManager.BAR_BG_COLOR)
            setTextColor(HdmiPresentationManager.TEXT_PRIMARY_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        leftPane.addView(photoStage)
        leftPane.addView(metaBarTextView)

        qrPanelLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(HdmiPresentationManager.QR_BG_COLOR)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                HdmiPresentationManager.QR_WEIGHT,
            )
        }

        qrImageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(280), dp(280)).apply {
                bottomMargin = dp(20)
            }
        }

        qrHeadlineView = TextView(context).apply {
            text = "Ready for capture"
            setTextColor(HdmiPresentationManager.QR_FG_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(8)
            }
        }

        qrStatusView = TextView(context).apply {
            text = "Waiting for next shot"
            setTextColor(HdmiPresentationManager.QR_MUTED_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        qrPanelLayout.addView(qrImageView)
        qrPanelLayout.addView(qrHeadlineView)
        qrPanelLayout.addView(qrStatusView)

        root.addView(leftPane)
        root.addView(qrPanelLayout)
        return root
    }

    private suspend fun renderState(state: DisplayFrameState) {
        val hideQr = state.offlineMode || !state.showQrPanel
        qrPanelLayout.visibility = if (hideQr) View.GONE else View.VISIBLE

        val photo = state.photo
        if (photo == null) {
            clearPhotoBitmap()
            clearQrBitmap()
            photoImageView.visibility = View.GONE
            idleTextView.visibility = View.VISIBLE
            metaBarTextView.text = if (hideQr) {
                "STANDBY · OFFLINE TETHER"
            } else {
                "STANDBY · READY FOR CAPTURE"
            }
            qrImageView.visibility = View.GONE
            qrHeadlineView.text = "Ready for capture"
            qrStatusView.text = "Waiting for next shot"
            return
        }

        idleTextView.visibility = View.GONE
        metaBarTextView.text = "${photo.fileName}  ·  ${photo.captureDateKey}"

        val sourcePath = photo.localFullPath?.takeIf { it.isNotBlank() }
            ?: photo.thumbPath?.takeIf { it.isNotBlank() }
        if (sourcePath != currentPhotoPath) {
            val decoded = decodePhotoBounded(sourcePath)
            replacePhotoBitmap(path = sourcePath, bitmap = decoded)
        }
        photoImageView.visibility = if (currentPhotoBitmap != null) View.VISIBLE else View.GONE

        if (hideQr) {
            clearQrBitmap()
            qrImageView.visibility = View.GONE
            return
        }

        val driveUrl = photo.driveFileUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (state.qrStatus == DisplayQrStatus.READY && driveUrl != null) {
            if (driveUrl != currentQrUrl) {
                val qrBitmap = generateQrOnIo(driveUrl)
                replaceQrBitmap(url = driveUrl, bitmap = qrBitmap)
            }
            qrImageView.visibility = if (currentQrBitmap != null) View.VISIBLE else View.GONE
            qrHeadlineView.text = "Scan to download"
            qrStatusView.text = "Google Drive link ready"
        } else if (state.qrStatus == DisplayQrStatus.ERROR) {
            clearQrBitmap()
            qrImageView.visibility = View.GONE
            qrHeadlineView.text = "Upload paused"
            qrStatusView.text = "Waiting for Drive retry"
        } else {
            clearQrBitmap()
            qrImageView.visibility = View.GONE
            qrHeadlineView.text = "Generating QR..."
            qrStatusView.text = "Uploading to Drive · Generating QR..."
        }
    }

    private suspend fun decodePhotoBounded(path: String?): Bitmap? {
        if (path.isNullOrBlank()) return null
        return withContext(Dispatchers.IO) {
            try {
                val file = File(path)
                if (!file.isFile || !file.canRead()) return@withContext null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
                var sampleSize = 1
                while (maxSide / (sampleSize * 2) >= HdmiPresentationManager.MAX_PHOTO_DECODE_EDGE_PX) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                    ?: return@withContext null
                val orientation = runCatching {
                    ExifInterface(file.absolutePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                applyExifOrientation(decoded, orientation)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun applyExifOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return source
        }
        val transformed = Bitmap.createBitmap(
            source,
            0,
            0,
            source.width,
            source.height,
            matrix,
            true,
        )
        if (transformed !== source && !source.isRecycled) {
            source.recycle()
        }
        return transformed
    }

    private suspend fun generateQrOnIo(url: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            QrGenerator.generateBitmap(
                content = url,
                sizePx = HdmiPresentationManager.QR_BITMAP_SIZE_PX,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun replacePhotoBitmap(path: String?, bitmap: Bitmap?) {
        val previous = currentPhotoBitmap
        currentPhotoPath = path
        currentPhotoBitmap = bitmap
        photoImageView.setImageBitmap(bitmap)
        if (previous != null && previous !== bitmap && !previous.isRecycled) {
            previous.recycle()
        }
    }

    private fun clearPhotoBitmap() {
        val previous = currentPhotoBitmap
        currentPhotoPath = null
        currentPhotoBitmap = null
        if (::photoImageView.isInitialized) {
            photoImageView.setImageBitmap(null)
        }
        if (previous != null && !previous.isRecycled) {
            previous.recycle()
        }
    }

    private fun replaceQrBitmap(url: String?, bitmap: Bitmap?) {
        val previous = currentQrBitmap
        currentQrUrl = url
        currentQrBitmap = bitmap
        qrImageView.setImageBitmap(bitmap)
        if (previous != null && previous !== bitmap && !previous.isRecycled) {
            previous.recycle()
        }
    }

    private fun clearQrBitmap() {
        val previous = currentQrBitmap
        currentQrUrl = null
        currentQrBitmap = null
        if (::qrImageView.isInitialized) {
            qrImageView.setImageBitmap(null)
        }
        if (previous != null && !previous.isRecycled) {
            previous.recycle()
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
    ).toInt()
}
