package com.example.whatisthis.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwitchCamera
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.whatisthis.MainViewModel
import com.example.whatisthis.UiState
import java.util.concurrent.Executors

private const val TAG = "CameraScreen"

@Composable
fun CameraScreen(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val modelReady by viewModel.modelReady.collectAsState()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val imageCapture = remember { ImageCapture.Builder().build() }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val cameraProvider = remember { mutableStateOf<ProcessCameraProvider?>(null) }

    var useFrontCamera by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { cameraExecutor.shutdown() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Camera preview
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                ProcessCameraProvider.getInstance(ctx).addListener({
                    val provider = ProcessCameraProvider.getInstance(ctx).get()
                    cameraProvider.value = provider
                    bindCamera(provider, lifecycleOwner, previewView, imageCapture, useFrontCamera)
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            },
            update = { previewView ->
                cameraProvider.value?.let { provider ->
                    bindCamera(provider, lifecycleOwner, previewView, imageCapture, useFrontCamera)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(modelReady) {
                    if (!modelReady) return@pointerInput
                    detectTapGestures {
                        captureImage(imageCapture, cameraExecutor) { bitmap ->
                            viewModel.onImageCaptured(bitmap)
                        }
                    }
                },
        )

        // Status bar at top — background bleeds behind system bar, text clears it
        val statusText = when {
            !modelReady && uiState !is UiState.NoModel && uiState !is UiState.Error -> "Loading model…"
            uiState is UiState.Idle -> "Tap anywhere to identify"
            uiState is UiState.Loading -> "Analyzing…"
            uiState is UiState.Streaming -> "Thinking…"
            uiState is UiState.NoModel -> "Model file missing"
            uiState is UiState.Error -> "Error"
            else -> ""
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.5f))
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = statusText,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Top-right controls — shifted below status bar
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 8.dp, end = 8.dp),
        ) {
            FilledIconButton(
                onClick = { showSettings = true },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.5f),
                ),
            ) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color.White)
            }
            Spacer(Modifier.height(8.dp))
            FilledIconButton(
                onClick = {
                    viewModel.updateSettings(settings.copy(ttsEnabled = !settings.ttsEnabled))
                },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.5f),
                ),
            ) {
                Icon(
                    imageVector = if (settings.ttsEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                    contentDescription = if (settings.ttsEnabled) "TTS on" else "TTS off",
                    tint = if (settings.ttsEnabled) Color.White else Color.Gray,
                )
            }
            Spacer(Modifier.height(8.dp))
            FilledIconButton(
                onClick = { useFrontCamera = !useFrontCamera },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.5f),
                ),
            ) {
                Icon(Icons.Default.SwitchCamera, contentDescription = "Switch camera", tint = Color.White)
            }
        }

        // Loading spinner
        if (uiState is UiState.Loading) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
            )
        }

        // NoModel instructions
        if (uiState is UiState.NoModel) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp)
                    .background(Color.Black.copy(alpha = 0.8f), shape = MaterialTheme.shapes.medium)
                    .padding(24.dp),
            ) {
                Text(
                    text = "Model not found.\n\nadb push gemma-4-E2B-it.litertlm\n  /sdcard/Android/data/com.example.whatisthis/files/",
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        // Response panel sliding up from bottom
        val responseText = when (val s = uiState) {
            is UiState.Streaming -> s.text
            is UiState.Done -> s.text
            is UiState.Error -> "Error: ${s.message}"
            else -> null
        }
        AnimatedVisibility(
            visible = responseText != null,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (responseText != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.85f))
                        .navigationBarsPadding()
                        .padding(16.dp),
                ) {
                    Text(
                        text = responseText,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        maxLines = 8,
                    )
                }
            }
        }
    }

    if (showSettings) {
        SettingsPanel(
            current = settings,
            onDismiss = { showSettings = false },
            onApply = { newSettings ->
                viewModel.updateSettings(newSettings)
                showSettings = false
            },
        )
    }
}

private fun bindCamera(
    provider: ProcessCameraProvider,
    lifecycleOwner: LifecycleOwner,
    previewView: PreviewView,
    imageCapture: ImageCapture,
    useFrontCamera: Boolean,
) {
    val selector = if (useFrontCamera) {
        CameraSelector.DEFAULT_FRONT_CAMERA
    } else {
        CameraSelector.DEFAULT_BACK_CAMERA
    }
    val preview = Preview.Builder().build().also {
        it.surfaceProvider = previewView.surfaceProvider
    }
    try {
        provider.unbindAll()
        provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
    } catch (e: Exception) {
        Log.e(TAG, "Camera bind failed", e)
    }
}

private fun captureImage(
    imageCapture: ImageCapture,
    executor: java.util.concurrent.Executor,
    onBitmap: (Bitmap) -> Unit,
) {
    imageCapture.takePicture(
        executor,
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bitmap = imageProxyToBitmap(image)
                image.close()
                if (bitmap != null) onBitmap(bitmap)
            }
            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "Image capture failed", exception)
            }
        },
    )
}

private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
    return try {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: return null
        val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    } catch (e: Exception) {
        Log.e(TAG, "imageProxyToBitmap failed", e)
        null
    }
}
