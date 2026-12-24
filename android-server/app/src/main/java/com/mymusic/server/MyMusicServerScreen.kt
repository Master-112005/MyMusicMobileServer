package com.mymusic.server

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.text.NumberFormat
import kotlinx.coroutines.delay

private enum class ScreenView { Setup, Pair, Home }
private enum class ToastKind { Info, Success, Error }
private enum class GlyphIcon { Copy, Check, Warning, Info, Refresh, Trash, Play, Stop, Folder, Phone, Close }

private data class ToastMessage(val id: Long, val text: String, val kind: ToastKind)

private fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

private fun granted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun missingPermissions(context: Context): List<String> {
    val missing = mutableListOf<String>()
    if (!granted(context, audioPermission())) missing += audioPermission()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !granted(context, Manifest.permission.POST_NOTIFICATIONS)
    ) {
        missing += Manifest.permission.POST_NOTIFICATIONS
    }
    return missing
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestBatteryExemption(context: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    try {
        context.startActivity(direct)
    } catch (_: Exception) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}

@Composable
fun MyMusicServerScreen() {
    val context = LocalContext.current
    val snapshot by ServerController.snapshot.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }
    val audioGranted = remember(refreshTick) { granted(context, audioPermission()) }
    val notificationsGranted = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(context, Manifest.permission.POST_NOTIFICATIONS)
    }
    val batteryIgnored = remember(refreshTick) { isIgnoringBatteryOptimizations(context) }
    var autoStart by remember { mutableStateOf(Prefs.isAutoStartEnabled(context)) }
    var localMessage by remember { mutableStateOf<String?>(null) }
    var dismissedError by remember { mutableStateOf<String?>(null) }
    var showRemoveDialog by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<ToastMessage?>(null) }
    var toastSeq by remember { mutableLongStateOf(0L) }

    val showToast: (String, ToastKind) -> Unit = { message, kind ->
        toastSeq += 1
        toast = ToastMessage(toastSeq, message, kind)
    }

    LaunchedEffect(toast?.id) {
        val current = toast ?: return@LaunchedEffect
        delay(2600)
        if (toast?.id == current.id) toast = null
    }
    LaunchedEffect(snapshot.error) {
        if (snapshot.error == null) dismissedError = null
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshTick++
    }

    // Ask once on first launch; afterwards the permissions card has a button.
    LaunchedEffect(Unit) {
        val missing = missingPermissions(context)
        if (missing.isNotEmpty()) permissionsLauncher.launch(missing.toTypedArray())
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val path = FolderPaths.documentTreeUriToPath(uri)
            if (path == null) {
                localMessage =
                    "That folder has no real filesystem path. Pick a folder on internal storage or an SD card."
            } else if (!File(path).isDirectory) {
                localMessage = "Folder not found at $path. Pick the folder again and allow music access."
            } else {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                ServerController.setFolder(path)
                localMessage = null
                showToast("Music folder updated.", ToastKind.Success)
                if (!audioGranted) {
                    permissionsLauncher.launch(arrayOf(audioPermission()))
                }
            }
        }
    }

    val view = when {
        !snapshot.running -> ScreenView.Setup
        !snapshot.paired -> ScreenView.Pair
        else -> ScreenView.Home
    }
    val scrollState = rememberScrollState()
    LaunchedEffect(view) { scrollState.scrollTo(0) }

    val banner = snapshot.error?.takeIf { it != dismissedError } ?: localMessage

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF151515)),
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF2A2A2A), Color(0xFF151515), Color(0xFF171717)),
                    start = Offset.Zero,
                    end = Offset(size.width * 0.45f, size.height),
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.11f), Color.Transparent),
                    center = Offset(size.width * 0.88f, -size.height * 0.08f),
                    radius = size.width * 0.95f,
                ),
            )
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color.White.copy(alpha = 0.035f), Color.Transparent),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height * 0.55f),
                ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp)
                .padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScreenHeader()

            if (banner != null) {
                ErrorBanner(
                    message = banner,
                    onDismiss = {
                        if (snapshot.error != null) dismissedError = snapshot.error
                        localMessage = null
                    },
                )
            }

            when (view) {
                ScreenView.Setup -> SetupView(
                    snapshot = snapshot,
                    audioGranted = audioGranted,
                    notificationsGranted = notificationsGranted,
                    autoStart = autoStart,
                    batteryIgnored = batteryIgnored,
                    onChooseFolder = { folderPicker.launch(null) },
                    onRescan = { ServerController.rescan() },
                    onStart = {
                        if (snapshot.folder == null) {
                            showToast("Choose a music folder first.", ToastKind.Info)
                        } else {
                            ServerController.requestStart()
                        }
                    },
                    onRefreshNetwork = {
                        ServerController.refreshNetworkNow()
                        showToast("Network refreshed.", ToastKind.Success)
                    },
                    onSetPort = { port -> ServerController.setPort(port) },
                    onAutoStartChange = { enabled ->
                        autoStart = enabled
                        Prefs.setAutoStartEnabled(context, enabled)
                    },
                    onBatteryExemption = { requestBatteryExemption(context) },
                    onGrantPermissions = {
                        val missing = missingPermissions(context)
                        if (missing.isNotEmpty()) permissionsLauncher.launch(missing.toTypedArray())
                    },
                    onToast = showToast,
                )

                ScreenView.Pair -> PairView(
                    snapshot = snapshot,
                    onStop = {
                        ServerController.requestStop()
                        showToast("Server stopped.", ToastKind.Info)
                    },
                    onToast = showToast,
                )

                ScreenView.Home -> HomeView(
                    snapshot = snapshot,
                    onStop = {
                        ServerController.requestStop()
                        showToast("Server stopped.", ToastKind.Info)
                    },
                    onRescan = {
                        ServerController.rescan()
                        showToast("Rescanning music…", ToastKind.Info)
                    },
                    onRemovePhone = { showRemoveDialog = true },
                )
            }

            Text(
                text = "Runs the shared MyMusicServer Rust server on this phone. Music is only read locally.",
                color = MyMusicPalette.muted.copy(alpha = 0.75f),
                fontSize = 10.sp,
                lineHeight = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, start = 10.dp, end = 10.dp),
            )
        }

        ToastHost(
            toast = toast,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        )
    }

    if (showRemoveDialog) {
        ConfirmRemoveDialog(
            deviceName = snapshot.pairedDevice ?: "Phone",
            onDismiss = { showRemoveDialog = false },
            onConfirm = {
                showRemoveDialog = false
                ServerController.removePhone()
                showToast("Phone removed. A new pairing code is ready.", ToastKind.Success)
            },
        )
    }
}

@Composable
private fun ScreenHeader() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 4.dp, start = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MyMusicPalette.fillSoft)
                .border(1.dp, MyMusicPalette.lineSoft, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.height(16.dp),
            ) {
                listOf(8.dp, 14.dp, 10.dp, 6.dp).forEach { barHeight ->
                    Box(
                        modifier = Modifier
                            .width(2.4.dp)
                            .height(barHeight)
                            .clip(RoundedCornerShape(1.dp))
                            .background(MyMusicPalette.ink),
                    )
                }
            }
        }
        Text(
            text = "MyMusicServer",
            color = MyMusicPalette.ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "PHONE SERVER",
            color = MyMusicPalette.faint,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.1.sp,
        )
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0x14F87171))
            .border(1.dp, Color(0x40F87171), shape)
            .padding(start = 11.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Glyph(
            icon = GlyphIcon.Warning,
            tint = MyMusicPalette.redSoft,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp),
        )
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = "Needs attention",
                color = MyMusicPalette.ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            SelectionContainer {
                Text(
                    text = message,
                    color = MyMusicPalette.redSoft,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        IconBox(
            icon = GlyphIcon.Close,
            onClick = onDismiss,
            tint = MyMusicPalette.muted,
            boxSize = 24.dp,
            glyphSize = 12.dp,
            bordered = false,
        )
    }
}

@Composable
private fun ToastHost(toast: ToastMessage?, modifier: Modifier = Modifier) {
    if (toast == null) return
    val (icon, tint) = when (toast.kind) {
        ToastKind.Success -> GlyphIcon.Check to MyMusicPalette.green
        ToastKind.Error -> GlyphIcon.Warning to MyMusicPalette.red
        ToastKind.Info -> GlyphIcon.Info to MyMusicPalette.blue
    }
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(shape)
            .background(Color(0xFF2A2A2A))
            .border(1.dp, MyMusicPalette.line, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon = icon, tint = tint, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = toast.text,
            color = MyMusicPalette.ink,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun ConfirmRemoveDialog(
    deviceName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(20.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(MyMusicPalette.modal)
                .border(1.dp, MyMusicPalette.line, shape)
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MyMusicPalette.dangerSoft),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(GlyphIcon.Trash, MyMusicPalette.redSoft, Modifier.size(18.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Remove this phone?",
                color = MyMusicPalette.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(7.dp))
            Text(
                text = "$deviceName will be signed out immediately, its active streams will stop, and a new pairing code will be created.",
                color = MyMusicPalette.muted,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                GlassButton(
                    text = "Remove phone",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    danger = true,
                )
            }
        }
    }
}

@Composable
private fun PairView(
    snapshot: ServerSnapshot,
    onStop: () -> Unit,
    onToast: (String, ToastKind) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val scanning = snapshot.scanning
    val modeBadge = when (snapshot.hostKind) {
        "tailscale" -> "Tailscale"
        "wifi" -> "Wi-Fi"
        else -> "No network"
    }
    val prettyCode = snapshot.pairingCode.chunked(3).joinToString(" ").ifEmpty { "--- ---" }
    val locked = snapshot.lockoutSeconds > 0 && !snapshot.paired
    val seconds = snapshot.lockoutSeconds
    var lockoutTotal by remember { mutableLongStateOf(0L) }
    LaunchedEffect(seconds) {
        if (seconds > 0) {
            lockoutTotal = maxOf(lockoutTotal, seconds)
        } else {
            lockoutTotal = 0L
        }
    }
    val fraction = if (locked && lockoutTotal > 0) {
        (seconds.toFloat() / lockoutTotal.toFloat()).coerceIn(0.02f, 1f)
    } else {
        0f
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Label(
                    text = if (scanning) "SCANNING YOUR MUSIC" else "PAIR YOUR PHONE",
                    modifier = Modifier.weight(1f),
                )
                Badge(modeBadge)
            }

            if (scanning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        color = MyMusicPalette.ink,
                        trackColor = MyMusicPalette.line,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Scanning your music…",
                        color = MyMusicPalette.muted,
                        fontSize = 11.sp,
                    )
                }
            }

            if (snapshot.qrWidth > 0 && snapshot.qrModules.isNotEmpty()) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White)
                            .padding(10.dp),
                    ) {
                        QrCodeView(
                            width = snapshot.qrWidth,
                            modules = snapshot.qrModules,
                            modifier = Modifier.size(196.dp),
                        )
                    }
                }
            } else {
                QrUnavailable(
                    hint = when {
                        snapshot.lanIp == null && snapshot.tailscaleIp == null && scanning ->
                            "Waiting for the scan to finish. If no address appears, connect to Wi-Fi or open Tailscale, then stop and refresh the network."
                        snapshot.lanIp == null && snapshot.tailscaleIp == null ->
                            "No address is available yet. Connect to Wi-Fi or open Tailscale on this phone, stop the server, then press Refresh network."
                        else -> "Waiting for an address. Stop the server and press Refresh network."
                    },
                )
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    Text(
                        text = prettyCode,
                        color = MyMusicPalette.ink.copy(alpha = if (locked) 0.4f else 1f),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.5.sp,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    IconBox(
                        icon = GlyphIcon.Copy,
                        onClick = {
                            if (snapshot.pairingCode.isNotEmpty()) {
                                clipboard.setText(AnnotatedString(snapshot.pairingCode))
                                onToast("Pairing code copied.", ToastKind.Success)
                            }
                        },
                        enabled = snapshot.pairingCode.isNotEmpty(),
                        tint = MyMusicPalette.muted,
                        boxSize = 30.dp,
                        glyphSize = 15.dp,
                        bordered = false,
                    )
                }
            }

            Text(
                text = if (locked) {
                    "Too many wrong codes. Pairing is paused for $seconds second${if (seconds == 1L) "" else "s"}; try the new code when the pause ends."
                } else {
                    "Scan the QR code with the MyMusic app, or type this 6-digit code."
                },
                color = MyMusicPalette.muted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            if (locked) {
                LockoutBox(seconds = seconds, fraction = fraction)
            }
        }

        PairingPhoneCard(snapshot)

        GlassButton(
            text = "Stop server",
            onClick = onStop,
            modifier = Modifier.fillMaxWidth(),
            icon = GlyphIcon.Stop,
        )
    }
}

@Composable
private fun QrUnavailable(hint: String) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRoundRect(
                    color = MyMusicPalette.line,
                    cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                        ),
                    ),
                )
            }
            .padding(horizontal = 14.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Glyph(GlyphIcon.Warning, MyMusicPalette.amber, Modifier.size(22.dp))
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Pairing unavailable",
            color = MyMusicPalette.ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = hint,
            color = MyMusicPalette.muted,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PairingPhoneCard(snapshot: ServerSnapshot) {
    val device = snapshot.pairedDevice
    val scanning = snapshot.scanning
    val tone = when {
        device != null -> MyMusicPalette.green
        scanning -> MyMusicPalette.blue
        else -> MyMusicPalette.amber
    }
    val pulse = device == null && !scanning
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.linearGradient(listOf(MyMusicPalette.cardTop, MyMusicPalette.cardBottom)))
            .border(1.dp, MyMusicPalette.line, shape)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(MyMusicPalette.fill),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(GlyphIcon.Phone, MyMusicPalette.muted, Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Label("PHONE")
            Spacer(Modifier.height(2.dp))
            Text(
                text = device ?: "Phone not connected",
                color = MyMusicPalette.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = when {
                    device != null -> "Connected"
                    scanning -> "Waiting for the scan to finish…"
                    else -> "Waiting for your phone to pair…"
                },
                color = MyMusicPalette.muted,
                fontSize = 10.sp,
            )
        }
        StatusDot(color = tone, pulsing = pulse, size = 8.dp)
    }
}

@Composable
private fun LockoutBox(seconds: Long, fraction: Float) {
    val shape = RoundedCornerShape(11.dp)
    val amberText = Color(0xFFFDE68A)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MyMusicPalette.amberSoft)
            .border(1.dp, MyMusicPalette.amber.copy(alpha = 0.25f), shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Too many wrong codes",
                color = amberText,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "$seconds s",
                color = amberText,
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.1f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MyMusicPalette.amber),
            )
        }
    }
}

@Composable
private fun HomeView(
    snapshot: ServerSnapshot,
    onStop: () -> Unit,
    onRescan: () -> Unit,
    onRemovePhone: () -> Unit,
) {
    val device = snapshot.pairedDevice ?: "Phone"
    val initial = device.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"
    val scanning = snapshot.scanning
    val statusText = when {
        scanning -> "Connected · scanning library"
        snapshot.status == "streaming" -> "Streaming now"
        else -> "Connected"
    }
    val skipped = snapshot.skippedCount

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ConnectedPhoneCard(
            device = device,
            initial = initial,
            statusText = statusText,
            onRemovePhone = onRemovePhone,
        )

        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Label("SONGS FOUND")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = formatCount(snapshot.songCount),
                        color = MyMusicPalette.ink,
                        fontSize = 42.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-1.5).sp,
                        lineHeight = 44.sp,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (snapshot.songCount == 1) {
                            "song found in your folder"
                        } else {
                            "songs found in your folder"
                        },
                        color = MyMusicPalette.muted,
                        fontSize = 11.sp,
                    )
                }
                GlassButton(
                    text = if (scanning) "Scanning…" else "Rescan",
                    onClick = onRescan,
                    modifier = Modifier.padding(top = 2.dp),
                    icon = GlyphIcon.Refresh,
                    enabled = !scanning && snapshot.folder != null,
                    compact = true,
                )
            }

            FolderLine(snapshot.folder)

            if (skipped > 0) {
                Text(
                    text = "${formatCount(skipped)} file${if (skipped == 1) "" else "s"} skipped because ${if (skipped == 1) "it could not" else "they could not"} be read.",
                    color = MyMusicPalette.muted,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                )
            }
        }

        GlassButton(
            text = "Stop server",
            onClick = onStop,
            modifier = Modifier.fillMaxWidth(),
            icon = GlyphIcon.Stop,
        )
    }
}

@Composable
private fun ConnectedPhoneCard(
    device: String,
    initial: String,
    statusText: String,
    onRemovePhone: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.linearGradient(listOf(MyMusicPalette.cardTop, MyMusicPalette.cardBottom)))
            .border(1.dp, MyMusicPalette.line, shape)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Color.White, Color(0xFFCFCFCF)))),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                color = Color(0xFF1B1B1B),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Column(Modifier.weight(1f)) {
            Label("CONNECTED PHONE")
            Spacer(Modifier.height(2.dp))
            Text(
                text = device,
                color = MyMusicPalette.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color = MyMusicPalette.green, size = 6.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = statusText,
                    color = MyMusicPalette.muted,
                    fontSize = 10.sp,
                )
            }
        }
        IconBox(
            icon = GlyphIcon.Trash,
            onClick = onRemovePhone,
            tint = MyMusicPalette.redSoft,
            boxSize = 32.dp,
            glyphSize = 16.dp,
            bordered = false,
            backgroundTint = MyMusicPalette.dangerSoft,
        )
    }
}

@Composable
private fun FolderLine(folder: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Glyph(GlyphIcon.Folder, MyMusicPalette.muted, Modifier.size(15.dp))
        SelectionContainer(Modifier.weight(1f)) {
            Text(
                text = folder ?: "No folder chosen yet",
                color = if (folder != null) MyMusicPalette.ink else MyMusicPalette.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
        }
    }
}

private fun formatCount(value: Int): String = NumberFormat.getIntegerInstance().format(value.toLong())

@Composable
private fun SetupView(
    snapshot: ServerSnapshot,
    audioGranted: Boolean,
    notificationsGranted: Boolean,
    autoStart: Boolean,
    batteryIgnored: Boolean,
    onChooseFolder: () -> Unit,
    onRescan: () -> Unit,
    onStart: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onSetPort: (Int) -> Unit,
    onAutoStartChange: (Boolean) -> Unit,
    onBatteryExemption: () -> Unit,
    onGrantPermissions: () -> Unit,
    onToast: (String, ToastKind) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FolderCard(
            snapshot = snapshot,
            onChooseFolder = onChooseFolder,
            onRescan = onRescan,
        )

        NetworkCard(snapshot = snapshot, onToast = onToast)

        PortCard(snapshot = snapshot, onSetPort = onSetPort, onToast = onToast)

        if (!audioGranted || !notificationsGranted) {
            PermissionCard(
                audioGranted = audioGranted,
                notificationsGranted = notificationsGranted,
                onGrant = onGrantPermissions,
            )
        }

        BackgroundCard(
            autoStart = autoStart,
            batteryIgnored = batteryIgnored,
            onAutoStartChange = onAutoStartChange,
            onBatteryExemption = onBatteryExemption,
        )

        GlassButton(
            text = "Start server",
            onClick = onStart,
            modifier = Modifier.fillMaxWidth(),
            icon = GlyphIcon.Play,
            primary = true,
            enabled = !snapshot.scanning,
        )
        GlassButton(
            text = "Refresh network",
            onClick = onRefreshNetwork,
            modifier = Modifier.fillMaxWidth(),
            icon = GlyphIcon.Refresh,
        )
    }
}

@Composable
private fun FolderCard(
    snapshot: ServerSnapshot,
    onChooseFolder: () -> Unit,
    onRescan: () -> Unit,
) {
    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(text = "MUSIC FOLDER", modifier = Modifier.weight(1f))
            if (snapshot.folder != null) {
                Text(
                    text = "${formatCount(snapshot.songCount)} ${if (snapshot.songCount == 1) "song" else "songs"}",
                    color = MyMusicPalette.faint,
                    fontSize = 10.sp,
                )
            }
        }

        FolderLine(snapshot.folder)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassButton(
                text = if (snapshot.folder != null) "Change music folder" else "Choose a music folder",
                onClick = onChooseFolder,
                modifier = Modifier.weight(1f),
                icon = GlyphIcon.Folder,
                primary = true,
                enabled = !snapshot.running,
            )
            if (snapshot.running) {
                GlassButton(
                    text = if (snapshot.scanning) "Scanning…" else "Rescan",
                    onClick = onRescan,
                    modifier = Modifier.weight(1f),
                    icon = GlyphIcon.Refresh,
                    enabled = !snapshot.scanning,
                )
            }
        }
        if (snapshot.running) {
            Text(
                text = "Stop the server to change the music folder.",
                color = MyMusicPalette.muted,
                fontSize = 10.5.sp,
            )
        }
    }
}

@Composable
private fun NetworkCard(
    snapshot: ServerSnapshot,
    onToast: (String, ToastKind) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val tailscale = snapshot.tailscaleIp
    val lan = snapshot.lanIp
    val hasNetwork = tailscale != null || lan != null

    GlassCard {
        Label("NETWORK · TAILSCALE")

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                StatusDot(
                    color = if (tailscale != null) MyMusicPalette.green else MyMusicPalette.dotMuted,
                    pulsing = tailscale != null,
                )
                Text(
                    text = if (tailscale != null) "Tailscale active" else "Tailscale app not detected",
                    color = MyMusicPalette.ink,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Row(
                modifier = Modifier.padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                StatusDot(
                    color = if (tailscale != null) MyMusicPalette.green else MyMusicPalette.dotMuted,
                    size = 6.dp,
                )
                Text(
                    text = if (tailscale != null) {
                        "$tailscale · works away from home"
                    } else {
                        "Open Tailscale on this phone and sign in to listen away from home."
                    },
                    color = MyMusicPalette.muted,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                )
            }
            Row(
                modifier = Modifier.padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                StatusDot(
                    color = if (lan != null) MyMusicPalette.green else MyMusicPalette.dotMuted,
                    size = 6.dp,
                )
                Text(
                    text = if (lan != null) "Wi-Fi $lan" else "No Wi-Fi address detected",
                    color = MyMusicPalette.muted,
                    fontSize = 10.5.sp,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label("SERVER ADDRESS")
            AddressBox(url = snapshot.url, modifier = Modifier.weight(1f)) {
                if (snapshot.url != null) {
                    clipboard.setText(AnnotatedString(snapshot.url))
                    onToast("Server address copied.", ToastKind.Success)
                }
            }
        }

        val listenText = when {
            snapshot.running -> "Listening on this phone."
            !hasNetwork ->
                "No network address yet. Connect to Wi-Fi or open Tailscale, then press Refresh network."
            tailscale != null && lan != null ->
                "Both the home Wi-Fi and Tailscale addresses will be served."
            tailscale != null ->
                "Tailscale is active. Home Wi-Fi will also be served when available."
            else ->
                "Home Wi-Fi is ready. Open Tailscale to listen away from home too."
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            StatusDot(
                color = when {
                    snapshot.running -> MyMusicPalette.green
                    hasNetwork -> MyMusicPalette.blue
                    else -> MyMusicPalette.amber
                },
                modifier = Modifier.padding(top = 4.dp),
                pulsing = snapshot.running,
            )
            Text(
                text = listenText,
                color = MyMusicPalette.muted,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun AddressBox(url: String?, modifier: Modifier = Modifier, onCopy: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.22f))
            .border(1.dp, MyMusicPalette.lineSoft, shape)
            .padding(start = 10.dp, end = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectionContainer(Modifier.weight(1f)) {
            Text(
                text = url ?: "Not available yet",
                color = if (url != null) MyMusicPalette.ink else MyMusicPalette.faint,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
        }
        IconBox(
            icon = GlyphIcon.Copy,
            onClick = onCopy,
            enabled = url != null,
            tint = MyMusicPalette.muted,
            boxSize = 26.dp,
            glyphSize = 13.dp,
            bordered = false,
        )
    }
}

@Composable
private fun PortCard(
    snapshot: ServerSnapshot,
    onSetPort: (Int) -> Unit,
    onToast: (String, ToastKind) -> Unit,
) {
    var portText by remember { mutableStateOf(snapshot.port.toString()) }
    var portDirty by remember { mutableStateOf(false) }
    var portError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(snapshot.port, snapshot.running) {
        if (snapshot.running) {
            portText = snapshot.port.toString()
            portDirty = false
            portError = null
        } else if (!portDirty) {
            portText = snapshot.port.toString()
        }
    }

    val changed = portText.trim() != snapshot.port.toString()

    fun savePort() {
        if (snapshot.running) return
        val port = parsePort(portText)
        if (port == null) {
            portError = "Port must be between 1 and 65535."
            return
        }
        portError = null
        if (port == snapshot.port) {
            portDirty = false
            onToast("Port is already $port.", ToastKind.Info)
            return
        }
        portDirty = false
        onSetPort(port)
        onToast("Port updated to $port.", ToastKind.Success)
    }

    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(text = "PORT", modifier = Modifier.weight(1f))
            Text(
                text = snapshot.port.toString(),
                color = MyMusicPalette.faint,
                fontSize = 10.sp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val inputShape = RoundedCornerShape(11.dp)
            BasicTextField(
                value = portText,
                onValueChange = { entered ->
                    portText = entered.filter { it.isDigit() }.take(5)
                    portDirty = true
                    portError = null
                },
                enabled = !snapshot.running,
                singleLine = true,
                textStyle = TextStyle(
                    color = MyMusicPalette.ink,
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                cursorBrush = SolidColor(MyMusicPalette.ink),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { savePort() }),
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (snapshot.running) 0.55f else 1f)
                            .clip(inputShape)
                            .background(Color.Black.copy(alpha = 0.22f))
                            .border(1.dp, MyMusicPalette.line, inputShape)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        innerTextField()
                    }
                },
            )
            GlassButton(
                text = "Save",
                onClick = { savePort() },
                enabled = !snapshot.running && portDirty && changed,
                compact = true,
            )
        }

        portError?.let { message ->
            Text(
                text = message,
                color = Color(0xFFFCA5A5),
                fontSize = 10.5.sp,
            )
        }
        if (snapshot.running) {
            Text(
                text = "Stop the server to change the port.",
                color = MyMusicPalette.muted,
                fontSize = 10.5.sp,
            )
        }
    }
}

private fun parsePort(text: String): Int? {
    val raw = text.trim()
    if (raw.isEmpty() || !raw.all(Char::isDigit)) return null
    val value = raw.toIntOrNull() ?: return null
    return value.takeIf { it in 1..65535 }
}

@Composable
private fun PermissionCard(
    audioGranted: Boolean,
    notificationsGranted: Boolean,
    onGrant: () -> Unit,
) {
    GlassCard {
        Label("PERMISSIONS")
        if (!audioGranted) {
            Text(
                text = "MyMusicServer needs read access to audio files on this phone so the scanner can index the folder you choose. Nothing is uploaded or changed.",
                color = MyMusicPalette.muted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
        if (!notificationsGranted) {
            Text(
                text = "Notifications are off, so the foreground server status may be hidden. Allow notifications to see the address and pairing code while the app is in the background.",
                color = MyMusicPalette.muted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
        GlassButton(
            text = "Allow permissions",
            onClick = onGrant,
            modifier = Modifier.fillMaxWidth(),
            icon = GlyphIcon.Check,
        )
    }
}

@Composable
private fun BackgroundCard(
    autoStart: Boolean,
    batteryIgnored: Boolean,
    onAutoStartChange: (Boolean) -> Unit,
    onBatteryExemption: () -> Unit,
) {
    GlassCard {
        Label("BACKGROUND & STARTUP")

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Start after reboot",
                    color = MyMusicPalette.ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Reopen the server with your saved folder and port after the phone restarts.",
                    color = MyMusicPalette.muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
            GlassSwitch(checked = autoStart, onCheckedChange = onAutoStartChange)
        }

        HorizontalRule()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Battery optimisation",
                color = MyMusicPalette.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (batteryIgnored) "Unrestricted" else "Restricted",
                color = if (batteryIgnored) MyMusicPalette.green else MyMusicPalette.amber,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = if (batteryIgnored) {
                "MyMusicServer is exempt from battery restrictions, so streaming keeps working with the screen off."
            } else {
                "Recommended: allow MyMusicServer to ignore battery optimisation so Android does not cut off the server while the phone sleeps."
            },
            color = MyMusicPalette.muted,
            fontSize = 11.sp,
            lineHeight = 15.sp,
        )
        if (!batteryIgnored) {
            GlassButton(
                text = "Allow background running",
                onClick = onBatteryExemption,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(MyMusicPalette.cardTop, MyMusicPalette.cardBottom),
                ),
            )
            .border(1.dp, MyMusicPalette.line, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        color = MyMusicPalette.faint,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.1.sp,
        maxLines = 1,
        modifier = modifier,
    )
}

@Composable
private fun Badge(text: String) {
    val shape = RoundedCornerShape(50)
    Text(
        text = text,
        color = MyMusicPalette.muted,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(shape)
            .background(MyMusicPalette.fillSoft)
            .border(1.dp, MyMusicPalette.lineSoft, shape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun HorizontalRule() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MyMusicPalette.lineSoft),
    )
}

@Composable
private fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: GlyphIcon? = null,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
    compact: Boolean = false,
) {
    val shape = RoundedCornerShape(if (compact) 10.dp else 13.dp)
    val height = if (compact) 36.dp else 46.dp
    val contentColor = when {
        primary -> MyMusicPalette.primaryText
        danger -> MyMusicPalette.redSoft
        else -> MyMusicPalette.ink
    }
    val background = if (primary) {
        Modifier.background(
            Brush.verticalGradient(listOf(MyMusicPalette.primaryTop, MyMusicPalette.primaryBottom)),
            shape,
        )
    } else {
        Modifier.background(
            if (danger) MyMusicPalette.dangerSoft else MyMusicPalette.fill,
            shape,
        )
    }
    val borderColor = when {
        primary -> Color.Transparent
        danger -> MyMusicPalette.red.copy(alpha = 0.3f)
        else -> MyMusicPalette.line
    }
    Row(
        modifier = modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(shape)
            .then(background)
            .border(1.dp, borderColor, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 11.dp else 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Glyph(
                icon = icon,
                tint = contentColor,
                modifier = Modifier.size(if (compact) 13.dp else 15.dp),
            )
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            color = contentColor,
            fontSize = if (compact) 11.sp else 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun IconBox(
    icon: GlyphIcon,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MyMusicPalette.ink,
    boxSize: Dp = 34.dp,
    glyphSize: Dp = 16.dp,
    bordered: Boolean = true,
    backgroundTint: Color = Color.Transparent,
) {
    Box(
        modifier = modifier
            .size(boxSize)
            .alpha(if (enabled) 1f else 0.35f)
            .clip(CircleShape)
            .background(backgroundTint)
            .then(if (bordered) Modifier.border(1.dp, MyMusicPalette.line, CircleShape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon = icon, tint = tint, modifier = Modifier.size(glyphSize))
    }
}

@Composable
private fun StatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    pulsing: Boolean = false,
    size: Dp = 7.dp,
) {
    val transition = rememberInfiniteTransition(label = "dotPulse")
    val pulseAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dotAlpha",
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = if (pulsing) pulseAlpha else 1f)),
    )
}

@Composable
private fun GlassSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(50)
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 18.dp else 0.dp,
        label = "switchThumb",
    )
    Box(
        modifier = Modifier
            .width(40.dp)
            .height(22.dp)
            .clip(shape)
            .background(
                if (checked) Color.White.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.1f),
            )
            .border(1.dp, MyMusicPalette.line, shape)
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(if (checked) Color.White else Color(0xFFF2F2F2)),
        )
    }
}

@Composable
private fun QrCodeView(width: Int, modules: String, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val quietZone = 2
        val total = width + quietZone * 2
        val cell = size.minDimension / total
        val dark = Color(0xFF111111)
        for (row in 0 until width) {
            for (col in 0 until width) {
                val index = row * width + col
                if (index < modules.length && modules[index] == '1') {
                    drawRect(
                        color = dark,
                        topLeft = Offset((col + quietZone) * cell, (row + quietZone) * cell),
                        size = Size(cell + 0.4f, cell + 0.4f),
                    )
                }
            }
        }
    }
}

@Composable
private fun Glyph(
    icon: GlyphIcon,
    tint: Color,
    modifier: Modifier = Modifier,
    strokeWidth: Float = 1.8f,
) {
    Canvas(modifier = modifier) {
        val s = size.minDimension / 24f
        val stroke = Stroke(
            width = strokeWidth * s,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        fun point(x: Float, y: Float) = Offset(x * s, y * s)

        when (icon) {
            GlyphIcon.Copy -> {
                drawRoundRect(
                    color = tint,
                    topLeft = point(8.5f, 8.5f),
                    size = Size(11f * s, 11f * s),
                    cornerRadius = CornerRadius(2.5f * s, 2.5f * s),
                    style = stroke,
                )
                val path = Path().apply {
                    moveTo(15.5f * s, 8.5f * s)
                    lineTo(15.5f * s, 6.5f * s)
                    quadraticTo(15.5f * s, 4.5f * s, 13.5f * s, 4.5f * s)
                    lineTo(6.5f * s, 4.5f * s)
                    quadraticTo(4.5f * s, 4.5f * s, 4.5f * s, 6.5f * s)
                    lineTo(4.5f * s, 13.5f * s)
                    quadraticTo(4.5f * s, 15.5f * s, 6.5f * s, 15.5f * s)
                    lineTo(8.5f * s, 15.5f * s)
                }
                drawPath(path, color = tint, style = stroke)
            }

            GlyphIcon.Check -> {
                val path = Path().apply {
                    moveTo(5f * s, 12.5f * s)
                    lineTo(9.5f * s, 17f * s)
                    lineTo(19f * s, 7.5f * s)
                }
                drawPath(path, color = tint, style = stroke)
            }

            GlyphIcon.Warning -> {
                val path = Path().apply {
                    moveTo(12f * s, 4f * s)
                    lineTo(2.9f * s, 19.2f * s)
                    lineTo(21.1f * s, 19.2f * s)
                    close()
                }
                drawPath(path, color = tint, style = stroke)
                drawLine(
                    color = tint,
                    start = point(12f, 9.8f),
                    end = point(12f, 14.2f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = point(12f, 16.9f),
                    end = point(12f, 17.1f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
            }

            GlyphIcon.Info -> {
                drawCircle(
                    color = tint,
                    radius = 9f * s,
                    center = point(12f, 12f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = point(12f, 11f),
                    end = point(12f, 16f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = point(12f, 7.6f),
                    end = point(12f, 7.8f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
            }

            GlyphIcon.Refresh -> {
                drawArc(
                    color = tint,
                    startAngle = -55f,
                    sweepAngle = 300f,
                    useCenter = false,
                    topLeft = point(4f, 4f),
                    size = Size(16f * s, 16f * s),
                    style = stroke,
                )
                val path = Path().apply {
                    moveTo(20f * s, 4.5f * s)
                    lineTo(20f * s, 11f * s)
                    lineTo(13.7f * s, 11f * s)
                }
                drawPath(path, color = tint, style = stroke)
            }

            GlyphIcon.Trash -> {
                val path = Path().apply {
                    moveTo(4.5f * s, 7f * s)
                    lineTo(19.5f * s, 7f * s)
                    moveTo(9.5f * s, 7f * s)
                    lineTo(9.5f * s, 4.8f * s)
                    lineTo(14.5f * s, 4.8f * s)
                    lineTo(14.5f * s, 7f * s)
                    moveTo(6.5f * s, 7f * s)
                    lineTo(7.3f * s, 18.8f * s)
                    quadraticTo(7.4f * s, 20.5f * s, 9.1f * s, 20.5f * s)
                    lineTo(14.9f * s, 20.5f * s)
                    quadraticTo(16.6f * s, 20.5f * s, 16.7f * s, 18.8f * s)
                    lineTo(17.5f * s, 7f * s)
                    moveTo(10f * s, 11f * s)
                    lineTo(10f * s, 16.5f * s)
                    moveTo(14f * s, 11f * s)
                    lineTo(14f * s, 16.5f * s)
                }
                drawPath(path, color = tint, style = stroke)
            }

            GlyphIcon.Play -> {
                val path = Path().apply {
                    moveTo(7.5f * s, 4.8f * s)
                    lineTo(19.5f * s, 12f * s)
                    lineTo(7.5f * s, 19.2f * s)
                    close()
                }
                drawPath(path, color = tint, style = Fill)
            }

            GlyphIcon.Stop -> {
                drawRoundRect(
                    color = tint,
                    topLeft = point(6f, 6f),
                    size = Size(12f * s, 12f * s),
                    cornerRadius = CornerRadius(2.2f * s, 2.2f * s),
                    style = Fill,
                )
            }

            GlyphIcon.Folder -> {
                val path = Path().apply {
                    moveTo(3.5f * s, 18.5f * s)
                    lineTo(3.5f * s, 7.5f * s)
                    quadraticTo(3.5f * s, 5.5f * s, 5.5f * s, 5.5f * s)
                    lineTo(9.5f * s, 5.5f * s)
                    lineTo(11.5f * s, 8f * s)
                    lineTo(18.5f * s, 8f * s)
                    quadraticTo(20.5f * s, 8f * s, 20.5f * s, 10f * s)
                    lineTo(20.5f * s, 18.5f * s)
                    quadraticTo(20.5f * s, 20.5f * s, 18.5f * s, 20.5f * s)
                    lineTo(5.5f * s, 20.5f * s)
                    quadraticTo(3.5f * s, 20.5f * s, 3.5f * s, 18.5f * s)
                    close()
                }
                drawPath(path, color = tint, style = stroke)
            }

            GlyphIcon.Phone -> {
                drawRoundRect(
                    color = tint,
                    topLeft = point(6.5f, 2.8f),
                    size = Size(11f * s, 18.4f * s),
                    cornerRadius = CornerRadius(3f * s, 3f * s),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = point(10.5f, 18.2f),
                    end = point(13.5f, 18.2f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
            }

            GlyphIcon.Close -> {
                drawLine(
                    color = tint,
                    start = point(6f, 6f),
                    end = point(18f, 18f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = point(18f, 6f),
                    end = point(6f, 18f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
