package com.ermao.library.features.auth

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ermao.library.R
import com.ermao.library.shared.modules.auth.isMobileInvitation
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun rememberScanLauncher(open: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { open() }
    return {
        if (context.cameraAllowed()) open() else permission.launch(Manifest.permission.CAMERA)
    }
}

private fun Context.cameraAllowed() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
internal fun InvitationScanner(
    onClose: () -> Unit,
    onScan: (String, Boolean) -> Unit,
) {
    val theme = WarmPageThemeValues
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var onlyAddress by rememberSaveable { mutableStateOf(false) }
    var decoding by remember { mutableStateOf(false) }
    var delivered by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var allowed by remember { mutableStateOf(context.cameraAllowed()) }
    LifecycleResumeEffect(context) {
        allowed = context.cameraAllowed()
        onPauseOrDispose { }
    }
    fun accept(value: String?) {
        if (delivered) return
        if (value == null || !isMobileInvitation(value)) {
            problem = R.string.mobile_pair_invalid
            return
        }
        delivered = true
        onScan(value, onlyAddress)
    }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            decoding = true
            scope.launch {
                val decoded = scanPhoto(context, uri)
                decoding = false
                accept(decoded)
            }
        } else decoding = false
    }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(theme.colors.canvas).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = theme.spacing.one, vertical = theme.spacing.half),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WarmPageIconAction(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.navigate_back), onClose)
            Text(
                stringResource(R.string.mobile_scan),
                style = theme.typography.headline, color = theme.colors.textPrimary,
                modifier = Modifier.weight(1f).padding(horizontal = theme.spacing.one),
            )
            WarmPageIconAction(
                Icons.Outlined.ContentPaste, stringResource(R.string.mobile_pair_paste),
                onClick = {
                    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    accept(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString())
                },
                enabled = !decoding,
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                decoding -> CircularProgressIndicator()
                allowed -> CameraPreview(onDecoded = ::accept)
                else -> Text(stringResource(R.string.mobile_camera_denied), color = theme.colors.textSecondary)
            }
        }
        problem?.let { message ->
            Text(
                stringResource(message), color = theme.colors.textSecondary, style = theme.typography.callout,
                modifier = Modifier.padding(horizontal = theme.spacing.two, vertical = theme.spacing.one),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = theme.spacing.one, vertical = theme.spacing.two),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.weight(1f).toggleable(
                    value = onlyAddress, role = Role.Checkbox, enabled = !decoding,
                    onValueChange = { onlyAddress = it },
                ).heightIn(min = theme.components.controls.minimumTouchTarget).padding(horizontal = theme.spacing.one),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
            ) {
                Checkbox(checked = onlyAddress, onCheckedChange = null)
                Text(stringResource(R.string.mobile_pair_only), style = theme.typography.label)
            }
            TextButton(
                enabled = !decoding,
                onClick = {
                    decoding = true
                    photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                modifier = Modifier.testTag("login-photo"),
            ) {
                Icon(Icons.Outlined.PhotoLibrary, null)
                Spacer(Modifier.size(theme.spacing.one))
                Text(stringResource(R.string.mobile_pair_photos))
            }
        }
    }
}

@Composable
private fun CameraPreview(onDecoded: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val deliver by rememberUpdatedState(onDecoded)
    var streaming by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Int?>(null) }
    val view = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            keepScreenOn = true
        }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().testTag("login-camera"))
    if (!streaming) {
        val theme = WarmPageThemeValues
        Box(Modifier.fillMaxSize().background(theme.colors.canvas), contentAlignment = Alignment.Center) {
            val error = failure
            if (error == null) CircularProgressIndicator()
            else Text(stringResource(error), color = theme.colors.textSecondary)
        }
    }
    DisposableEffect(owner, view) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        val reader = QRCodeReader()
        var active = true
        var provider: ProcessCameraProvider? = null
        var camera: androidx.camera.core.Camera? = null
        val streamObserver = Observer<PreviewView.StreamState> { state ->
            streaming = state == PreviewView.StreamState.STREAMING
            if (streaming) failure = null
        }
        view.previewStreamState.observe(owner, streamObserver)
        val observer = Observer<CameraState> { state ->
            when (state.error?.code) {
                CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE ->
                    failure = R.string.mobile_camera_busy
                null -> if (state.type == CameraState.Type.OPEN) failure = null
                else -> failure = R.string.mobile_camera_unavailable
            }
        }
        var luminance = ByteArray(0)
        analysis.setAnalyzer(worker) { frame ->
            val value = try {
                val plane = frame.planes.first()
                val buffer = plane.buffer
                if (luminance.size < buffer.remaining()) luminance = ByteArray(buffer.remaining())
                buffer.get(luminance, 0, buffer.remaining())
                reader.readFrame(luminance, frame.width, frame.height, plane.rowStride)
            } finally {
                frame.close()
            }
            if (value != null) main.execute {
                if (active && owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    deliver(value)
                }
            }
        }
        future.addListener({
            if (active) {
                try {
                    val cameras = future.get()
                    provider = cameras
                    val selector = if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    } else CameraSelector.DEFAULT_FRONT_CAMERA
                    camera = cameras.bindToLifecycle(owner, selector, preview, analysis)
                    camera.cameraInfo.cameraState.observe(owner, observer)
                } catch (_: ExecutionException) {
                    failure = R.string.mobile_camera_unavailable
                } catch (_: androidx.camera.core.CameraInfoUnavailableException) {
                    failure = R.string.mobile_camera_unavailable
                } catch (_: IllegalArgumentException) {
                    failure = R.string.mobile_camera_unavailable
                } catch (_: SecurityException) {
                    failure = R.string.mobile_camera_unavailable
                }
            }
        }, main)
        onDispose {
            active = false
            view.previewStreamState.removeObserver(streamObserver)
            camera?.cameraInfo?.cameraState?.removeObserver(observer)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            worker.shutdown()
        }
    }
}

// YUV_420_888 exposes a full-resolution luminance plane, with optional row padding.
internal fun QRCodeReader.readFrame(data: ByteArray, width: Int, height: Int, stride: Int): String? {
    val source = PlanarYUVLuminanceSource(data, stride, height, 0, 0, width, height, false)
    return try {
        decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: ReaderException) {
        null
    } finally {
        reset()
    }
}

/** Decode locally, without uploading a user photo or requiring storage access. */
internal suspend fun scanPhoto(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 3072) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return@withContext null
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        } finally {
            bitmap.recycle()
        }
    } catch (_: ReaderException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
