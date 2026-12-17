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
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.ermao.library.R
import com.ermao.library.shared.modules.auth.isMobileInvitation
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmPageSecondaryAction
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var requested by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        if (!granted) problem = R.string.mobile_camera_denied
    }
    LaunchedEffect(Unit) {
        if (!allowed && !requested) {
            requested = true
            permission.launch(Manifest.permission.CAMERA)
        }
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
                allowed && problem != R.string.mobile_camera_unavailable -> CameraPreview(
                    onDecoded = ::accept,
                    onFailure = { problem = R.string.mobile_camera_unavailable },
                )
                requested -> WarmPageSecondaryAction(
                    stringResource(R.string.mobile_pair_camera),
                    onClick = { problem = null; permission.launch(Manifest.permission.CAMERA) },
                    leadingIcon = Icons.Outlined.QrCodeScanner,
                )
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
private fun CameraPreview(onDecoded: (String) -> Unit, onFailure: () -> Unit) {
    val context = LocalContext.current
    val deliver by rememberUpdatedState(onDecoded)
    val failed by rememberUpdatedState(onFailure)
    var active by remember { mutableStateOf(false) }
    val preview = remember(context) {
        DecoratedBarcodeView(context).apply {
            keepScreenOn = true
            setStatusText("")
            barcodeView.addStateListener(object : com.journeyapps.barcodescanner.CameraPreview.StateListener {
                override fun previewSized() = Unit
                override fun previewStarted() = Unit
                override fun previewStopped() = Unit
                override fun cameraError(error: Exception) { if (active) failed() }
                override fun cameraClosed() = Unit
            })
            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
        }
    }
    AndroidView(
        factory = { preview },
        modifier = Modifier.fillMaxSize().testTag("login-camera"),
    )
    LifecycleResumeEffect(preview) {
        active = true
        var lastRead: String? = null
        preview.decodeContinuous { result ->
            if (active && result.text != lastRead) {
                lastRead = result.text
                deliver(result.text)
            }
        }
        preview.resume()
        onPauseOrDispose {
            active = false
            preview.barcodeView.stopDecoding()
            preview.pause()
        }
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
