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
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private const val MAX_PAIRED_PHONES = 2
private const val USAGE_HISTORY_POINTS = 72
private const val USAGE_SAMPLE_MS = 500L

private enum class ScreenView { Setup, Pair, Home }
private enum class ToastKind { Info, Success, Error }
private enum class GlyphIcon { Copy, Check, Warning, Info, Refresh, Trash, Play, Stop, Folder, Phone, Close, Settings, Download, Plus }

private data class ToastMessage(val id: Long, val text: String, val kind: ToastKind)

private data class UsageSample(
    val cpuPercent: Float,
    val memoryBytes: Long,
    val activeStreams: Int,
    val running: Boolean,
)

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
    val updateStatus by AppUpdater.status.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }
    val audioGranted = remember(refreshTick) { granted(context, audioPermission()) }
    val notificationsGranted = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(context, Manifest.permission.POST_NOTIFICATIONS)
    }
    val batteryIgnored = remember(refreshTick) { isIgnoringBatteryOptimizations(context) }
    val canInstallUpdates = remember(refreshTick) {
        AppUpdater.canRequestPackageInstalls(context)
    }
    var autoStart by remember { mutableStateOf(Prefs.isAutoStartEnabled(context)) }
    var localMessage by remember { mutableStateOf<String?>(null) }
    var dismissedError by remember { mutableStateOf<String?>(null) }
    var phoneToRemove by remember { mutableStateOf<PairedPhone?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showAddPhone by remember { mutableStateOf(false) }
    var dismissedUpdatePrompt by remember { mutableStateOf("") }
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "—"
    }
    var toast by remember { mutableStateOf<ToastMessage?>(null) }
    var toastSeq by remember { mutableLongStateOf(0L) }

    val showToast: (String, ToastKind) -> Unit = { message, kind ->
        toastSeq += 1
        toast = ToastMessage(toastSeq, message, kind)
    }

    val startUpdateInstall: () -> Unit = {
        when (AppUpdater.install(context)) {
            InstallResult.Started -> Unit
            InstallResult.NeedsPermission -> showToast(
                "Allow installs from MyMusicServer, then return to finish the update.",
                ToastKind.Info,
            )
            InstallResult.Failed -> showToast(
                "Could not open the update installer. Try again.",
                ToastKind.Error,
            )
        }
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

    // Automatic update check shortly after launch, mirroring MyPlayer.
    LaunchedEffect(Unit) {
        delay(1500)
        AppUpdater.check(false)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
                AppUpdater.continuePendingInstall(context)
            }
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
    val pairedCount = snapshot.pairedDevices.size
    LaunchedEffect(view, pairedCount) {
        if (view != ScreenView.Home || pairedCount >= MAX_PAIRED_PHONES) {
            showAddPhone = false
        }
    }
    val scrollState = rememberScrollState()
    LaunchedEffect(view, showSettings) { scrollState.scrollTo(0) }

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
            ScreenHeader(
                settingsOpen = showSettings,
                onSettingsClick = { showSettings = !showSettings },
            )

            if (banner != null) {
                ErrorBanner(
                    message = banner,
                    onDismiss = {
                        if (snapshot.error != null) dismissedError = snapshot.error
                        localMessage = null
                    },
                )
            }

            if (showSettings) {
                SettingsView(
                    snapshot = snapshot,
                    versionName = versionName,
                    updateStatus = updateStatus,
                    canInstallUpdates = canInstallUpdates,
                    audioGranted = audioGranted,
                    notificationsGranted = notificationsGranted,
                    autoStart = autoStart,
                    batteryIgnored = batteryIgnored,
                    onChooseFolder = { folderPicker.launch(null) },
                    onRescan = { ServerController.rescan() },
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
                    onRefreshNetwork = {
                        ServerController.refreshNetworkNow()
                        showToast("Network refreshed.", ToastKind.Success)
                    },
                    onCheckUpdate = { AppUpdater.check(true) },
                    onDownloadUpdate = { AppUpdater.download() },
                    onInstallUpdate = startUpdateInstall,
                    onToast = showToast,
                    onDone = { showSettings = false },
                )
            } else {
                when (view) {
                    ScreenView.Setup -> SetupView(
                        snapshot = snapshot,
                        onStart = {
                            if (snapshot.folder == null) {
                                showToast("Choose a music folder in Settings first.", ToastKind.Info)
                            } else {
                                ServerController.requestStart()
                            }
                        },
                        onOpenSettings = { showSettings = true },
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
                        showAddPhone = showAddPhone,
                        onToggleAddPhone = { showAddPhone = !showAddPhone },
                        onStop = {
                            ServerController.requestStop()
                            showToast("Server stopped.", ToastKind.Info)
                        },
                        onRescan = {
                            ServerController.rescan()
                            showToast("Rescanning music…", ToastKind.Info)
                        },
                        onRemoveDevice = { phoneToRemove = it },
                        onToast = showToast,
                    )
                }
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

    val removingPhone = phoneToRemove
    if (removingPhone != null) {
        ConfirmRemoveDialog(
            deviceName = removingPhone.deviceName,
            onDismiss = { phoneToRemove = null },
            onConfirm = {
                phoneToRemove = null
                ServerController.removeDevice(removingPhone.id)
                showToast("Phone removed. A new pairing code is ready.", ToastKind.Success)
            },
        )
    }

    val updatePromptKey = when (updateStatus.state) {
        AppUpdateState.Available -> "download:${updateStatus.version.orEmpty()}"
        AppUpdateState.Ready -> "install:${updateStatus.version.orEmpty()}"
        else -> null
    }
    if (updatePromptKey != null && updatePromptKey != dismissedUpdatePrompt) {
        UpdatePromptDialog(
            ready = updateStatus.state == AppUpdateState.Ready,
            version = updateStatus.version.orEmpty(),
            currentVersion = updateStatus.currentVersion,
            onLater = { dismissedUpdatePrompt = updatePromptKey },
            onConfirm = {
                dismissedUpdatePrompt = updatePromptKey
                if (updateStatus.state == AppUpdateState.Ready) {
                    startUpdateInstall()
                } else {
                    AppUpdater.download()
                }
            },
        )
    }
}

@Composable
private fun ScreenHeader(
    settingsOpen: Boolean,
    onSettingsClick: () -> Unit,
) {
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
            text = if (settingsOpen) "SETTINGS" else "PHONE SERVER",
            color = MyMusicPalette.faint,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.1.sp,
        )
        IconBox(
            icon = if (settingsOpen) GlyphIcon.Close else GlyphIcon.Settings,
            onClick = onSettingsClick,
            tint = if (settingsOpen) MyMusicPalette.ink else MyMusicPalette.muted,
            boxSize = 32.dp,
            glyphSize = 16.dp,
            bordered = true,
            backgroundTint = if (settingsOpen) MyMusicPalette.on else MyMusicPalette.fillSoft,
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
                text = "$deviceName will be signed out immediately and its active streams will stop. Any other paired phone stays connected, and a new pairing code will be created.",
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
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PairingCard(
            snapshot = snapshot,
            eyebrow = "PAIR YOUR PHONE",
            onToast = onToast,
        )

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
private fun PairingCard(
    snapshot: ServerSnapshot,
    eyebrow: String,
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
    val locked =
        snapshot.lockoutSeconds > 0 && snapshot.pairedDevices.size < MAX_PAIRED_PHONES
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

    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(
                text = if (scanning) "SCANNING YOUR MUSIC" else eyebrow,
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
    val device = snapshot.pairedNames.ifEmpty { null }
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
    showAddPhone: Boolean,
    onToggleAddPhone: () -> Unit,
    onStop: () -> Unit,
    onRescan: () -> Unit,
    onRemoveDevice: (PairedPhone) -> Unit,
    onToast: (String, ToastKind) -> Unit,
) {
    val phones = snapshot.pairedDevices.ifEmpty {
        listOfNotNull(snapshot.pairedDevice?.let { PairedPhone(0L, it) })
    }
    val scanning = snapshot.scanning
    val statusText = when {
        scanning -> "Connected · scanning library"
        snapshot.status == "streaming" -> "Streaming now"
        else -> "Connected"
    }
    val canAddPhone = phones.size < MAX_PAIRED_PHONES
    val addingPhone = showAddPhone && canAddPhone

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Label("PAIRED PHONES")
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${phones.size} of $MAX_PAIRED_PHONES connected",
                    color = MyMusicPalette.muted,
                    fontSize = 10.sp,
                )
            }
            if (canAddPhone) {
                IconBox(
                    icon = if (addingPhone) GlyphIcon.Close else GlyphIcon.Plus,
                    onClick = onToggleAddPhone,
                    tint = if (addingPhone) MyMusicPalette.ink else MyMusicPalette.muted,
                    boxSize = 32.dp,
                    glyphSize = 16.dp,
                    bordered = true,
                    backgroundTint = if (addingPhone) MyMusicPalette.on else MyMusicPalette.fillSoft,
                )
            }
        }

        if (addingPhone) {
            PairingCard(
                snapshot = snapshot,
                eyebrow = "ADD A PHONE",
                onToast = onToast,
            )
        }

        phones.forEachIndexed { index, phone ->
            val name = phone.deviceName.ifBlank { "Phone" }
            ConnectedPhoneCard(
                label = if (phones.size > 1) {
                    "CONNECTED PHONE ${index + 1} OF ${phones.size}"
                } else {
                    "CONNECTED PHONE"
                },
                device = name,
                initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P",
                statusText = statusText,
                onRemovePhone = { onRemoveDevice(phone) },
            )
        }

        UsageGraphCard(snapshot)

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
private fun UsageGraphCard(snapshot: ServerSnapshot) {
    val history = remember { mutableStateListOf<UsageSample>() }
    val latest by rememberUpdatedState(snapshot)

    LaunchedEffect(Unit) {
        fun record() {
            val current = latest
            history.add(
                UsageSample(
                    cpuPercent = current.cpuPercent.coerceIn(0f, 100f),
                    memoryBytes = current.memoryBytes.coerceAtLeast(0L),
                    activeStreams = current.activeStreams.coerceAtLeast(0),
                    running = current.running,
                ),
            )
            while (history.size > USAGE_HISTORY_POINTS) history.removeAt(0)
        }
        record()
        while (isActive) {
            delay(USAGE_SAMPLE_MS)
            record()
        }
    }

    val current = history.lastOrNull()
    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(text = "LIVE SERVER USAGE", modifier = Modifier.weight(1f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                StatusDot(color = MyMusicPalette.violet, size = 6.dp, pulsing = true)
                Text(
                    text = "Live",
                    color = MyMusicPalette.muted,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        val plotShape = RoundedCornerShape(12.dp)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(122.dp)
                .clip(plotShape)
                .background(Color.Black.copy(alpha = 0.22f))
                .border(1.dp, MyMusicPalette.lineSoft, plotShape),
        ) {
            drawUsageGraph(history)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UsageLegendItem(
                color = MyMusicPalette.green,
                label = "CPU",
                value = current?.let { formatUsagePercent(it.cpuPercent) } ?: "—",
                modifier = Modifier.weight(1f),
            )
            UsageLegendItem(
                color = MyMusicPalette.blue,
                label = "Memory",
                value = current?.let { formatUsageBytes(it.memoryBytes) } ?: "—",
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UsageLegendItem(
                color = MyMusicPalette.amber,
                label = "Active streams",
                value = current?.activeStreams?.toString() ?: "—",
                modifier = Modifier.weight(1f),
            )
            UsageLegendItem(
                color = MyMusicPalette.violet,
                label = "Server running",
                value = current?.let { if (it.running) "Running" else "Stopped" } ?: "—",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun UsageLegendItem(
    color: Color,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(11.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(50))
                    .background(color),
            )
            Text(
                text = label,
                color = MyMusicPalette.muted,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            color = MyMusicPalette.ink,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}

private fun DrawScope.drawUsageGraph(samples: List<UsageSample>) {
    val padX = 8.dp.toPx()
    val padY = 9.dp.toPx()
    val plotWidth = (size.width - padX * 2f).coerceAtLeast(1f)
    val plotHeight = (size.height - padY * 2f).coerceAtLeast(1f)

    // Dashed guide lines at the top, middle and bottom of the plot.
    val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()), 0f)
    repeat(3) { line ->
        val y = padY + plotHeight * line / 2f
        drawLine(
            color = Color.White.copy(alpha = 0.07f),
            start = Offset(padX, y),
            end = Offset(padX + plotWidth, y),
            strokeWidth = 1.dp.toPx(),
            pathEffect = dash,
        )
    }
    if (samples.isEmpty()) return

    // Every line auto-scales to its own recent peak so small readings stay readable.
    val cpuPeak = samples.maxOf { it.cpuPercent.toDouble() }
    val memoryPeakMb = samples.maxOf { it.memoryBytes } / 1048576.0
    val streamsPeak = samples.maxOf { it.activeStreams.toDouble() }
    val cpuMax = minOf(100.0, maxOf(5.0, niceCeiling(maxOf(cpuPeak * 1.25, 5.0))))
    val memoryMax = niceCeiling(maxOf(memoryPeakMb * 1.25, 4.0))
    val streamsMax = maxOf(4.0, niceCeiling(streamsPeak * 1.25))

    val count = samples.size
    val stepX = plotWidth / (USAGE_HISTORY_POINTS - 1).coerceAtLeast(1)
    val startX = padX + plotWidth - (count - 1) * stepX

    fun paint(
        color: Color,
        max: Double,
        step: Boolean = false,
        value: (UsageSample) -> Double,
    ) {
        if (!(max > 0.0)) return
        fun pointX(index: Int): Float = startX + index * stepX
        fun pointY(sample: UsageSample): Float {
            val fraction = (value(sample) / max).coerceIn(0.0, 1.0).toFloat()
            return padY + plotHeight - fraction * plotHeight
        }
        if (count == 1) {
            drawCircle(
                color = color,
                radius = 2.2.dp.toPx(),
                center = Offset(pointX(0), pointY(samples[0])),
            )
            return
        }
        val path = Path()
        path.moveTo(pointX(0), pointY(samples[0]))
        for (index in 1 until count) {
            val x = pointX(index)
            if (step) {
                path.lineTo(x, pointY(samples[index - 1]))
                path.lineTo(x, pointY(samples[index]))
            } else {
                path.lineTo(x, pointY(samples[index]))
            }
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = 1.8.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
        val last = count - 1
        drawCircle(
            color = color,
            radius = 2.2.dp.toPx(),
            center = Offset(pointX(last), pointY(samples[last])),
        )
    }

    paint(MyMusicPalette.violet, 100.0, step = true) { if (it.running) 100.0 else 0.0 }
    paint(MyMusicPalette.amber, streamsMax) { it.activeStreams.toDouble() }
    paint(MyMusicPalette.blue, memoryMax) { it.memoryBytes / 1048576.0 }
    paint(MyMusicPalette.green, cpuMax) { it.cpuPercent.toDouble() }
}

private fun niceCeiling(value: Double): Double {
    if (!(value > 0.0)) return 1.0
    val exponent = floor(log10(value))
    val base = 10.0.pow(exponent)
    val fraction = value / base
    val nice = when {
        fraction <= 1.0 -> 1.0
        fraction <= 2.0 -> 2.0
        fraction <= 2.5 -> 2.5
        fraction <= 5.0 -> 5.0
        else -> 10.0
    }
    return nice * base
}

private fun formatUsagePercent(value: Float): String =
    String.format(Locale.US, "%.1f%%", value.coerceIn(0f, 100f))

private fun formatUsageBytes(bytes: Long): String {
    val value = bytes.coerceAtLeast(0L)
    return when {
        value >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", value / 1_073_741_824.0)
        value >= 1_048_576L -> String.format(Locale.US, "%.1f MB", value / 1_048_576.0)
        value >= 1024L -> String.format(Locale.US, "%.0f KB", value / 1024.0)
        else -> "$value B"
    }
}

@Composable
private fun ConnectedPhoneCard(
    label: String,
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
            Label(label)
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
    onStart: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val folder = snapshot.folder
    val scanning = snapshot.scanning
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Label(text = "SERVER STOPPED", modifier = Modifier.weight(1f))
                Text(
                    text = when {
                        scanning -> "Scanning…"
                        folder != null -> "Ready"
                        else -> "Setup needed"
                    },
                    color = MyMusicPalette.faint,
                    fontSize = 10.sp,
                )
            }
            FolderLine(folder)
            Text(
                text = when {
                    scanning -> "Scanning your music folder…"
                    folder != null ->
                        "${formatCount(snapshot.songCount)} ${if (snapshot.songCount == 1) "song" else "songs"} found in your folder. Open Settings for folder, port and Tailscale details."
                    else -> "Open Settings to choose your music folder, port and Tailscale."
                },
                color = MyMusicPalette.muted,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
            GlassButton(
                text = "Start server",
                onClick = onStart,
                modifier = Modifier.fillMaxWidth(),
                icon = GlyphIcon.Play,
                primary = true,
                enabled = !scanning,
            )
            GlassButton(
                text = "Server settings",
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
                icon = GlyphIcon.Settings,
            )
        }
    }
}

@Composable
private fun SettingsView(
    snapshot: ServerSnapshot,
    versionName: String,
    updateStatus: AppUpdateStatus,
    canInstallUpdates: Boolean,
    audioGranted: Boolean,
    notificationsGranted: Boolean,
    autoStart: Boolean,
    batteryIgnored: Boolean,
    onChooseFolder: () -> Unit,
    onRescan: () -> Unit,
    onSetPort: (Int) -> Unit,
    onAutoStartChange: (Boolean) -> Unit,
    onBatteryExemption: () -> Unit,
    onGrantPermissions: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onToast: (String, ToastKind) -> Unit,
    onDone: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Label("MYMUSICSERVER")
                Text(
                    text = "Settings",
                    color = MyMusicPalette.ink,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            GlassButton(text = "Done", onClick = onDone, compact = true)
        }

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
            text = "Refresh network",
            onClick = onRefreshNetwork,
            modifier = Modifier.fillMaxWidth(),
            icon = GlyphIcon.Refresh,
        )

        UpdateCard(
            status = updateStatus,
            canInstallUpdates = canInstallUpdates,
            onCheck = onCheckUpdate,
            onDownload = onDownloadUpdate,
            onInstall = onInstallUpdate,
        )

        DetailsCard(snapshot = snapshot, versionName = versionName)
    }
}

@Composable
private fun DetailsCard(snapshot: ServerSnapshot, versionName: String) {
    val skipped = snapshot.skippedCount
    val library = buildString {
        append(formatCount(snapshot.songCount))
        append(if (snapshot.songCount == 1) " song" else " songs")
        if (skipped > 0) {
            append(" · ")
            append(formatCount(skipped))
            append(" skipped")
        }
    }
    GlassCard {
        Label("SERVER DETAILS")
        DetailRow("Version", versionName)
        DetailRow("Status", snapshot.statusTitle())
        DetailRow("Music folder", snapshot.folder ?: "Not chosen")
        DetailRow("Library", library)
        DetailRow("Port", snapshot.port.toString())
        DetailRow("Wi-Fi address", snapshot.lanIp ?: "Not detected")
        DetailRow("Tailscale address", snapshot.tailscaleIp ?: "Not detected")
        DetailRow("Server address", snapshot.url ?: "Not available yet")
        DetailRow("Paired phones", snapshot.pairedNames.ifEmpty { "None" })
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            color = MyMusicPalette.muted,
            fontSize = 10.5.sp,
            modifier = Modifier.weight(0.8f),
        )
        SelectionContainer(Modifier.weight(1.2f)) {
            Text(
                text = value,
                color = MyMusicPalette.ink,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun UpdateCard(
    status: AppUpdateStatus,
    canInstallUpdates: Boolean,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
) {
    val state = status.state
    val current = status.currentVersion.takeIf { it.isNotBlank() }?.let(::versionLabel) ?: "—"
    val latest = status.version?.takeIf { it.isNotBlank() }?.let(::versionLabel)
    val badge = when (state) {
        AppUpdateState.Idle -> "Not checked"
        AppUpdateState.Checking -> "Checking…"
        AppUpdateState.Available -> "Update available"
        AppUpdateState.Downloading -> "Downloading…"
        AppUpdateState.Ready -> "Ready"
        AppUpdateState.Error -> "Check failed"
        AppUpdateState.Current -> "Up to date"
    }
    val message = when (state) {
        AppUpdateState.Idle -> "Check for the newest MyMusicServer release."
        AppUpdateState.Checking -> "Checking for updates…"
        AppUpdateState.Available -> status.message ?: "${latest ?: "A new version"} is available."
        AppUpdateState.Downloading -> "${latest ?: "Update"} — ${status.percent.coerceIn(0, 100)}% downloaded."
        AppUpdateState.Ready -> status.message ?: "${latest ?: "Update"} is ready. Open the installer to finish."
        AppUpdateState.Error -> status.message
            ?: "Couldn't check for updates. Check your connection and try again."
        AppUpdateState.Current -> "You're up to date (${latest ?: current})."
    }

    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label("APPLICATION UPDATE", Modifier.weight(1f))
            Badge(badge)
        }
        DetailRow("Installed", current)
        if (latest != null) DetailRow("Latest", latest)

        when (state) {
            AppUpdateState.Checking -> UpdateProgressBar(null)
            AppUpdateState.Downloading -> UpdateProgressBar(status.percent)
            AppUpdateState.Ready -> UpdateProgressBar(100)
            else -> Unit
        }

        Text(
            text = message,
            color = MyMusicPalette.muted,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
        )

        when (state) {
            AppUpdateState.Available -> GlassButton(
                text = "Download update",
                onClick = onDownload,
                modifier = Modifier.fillMaxWidth(),
                icon = GlyphIcon.Download,
                primary = true,
            )

            AppUpdateState.Downloading -> GlassButton(
                text = "Downloading ${status.percent.coerceIn(0, 100)}%…",
                onClick = {},
                modifier = Modifier.fillMaxWidth(),
                icon = GlyphIcon.Download,
                enabled = false,
            )

            AppUpdateState.Ready -> {
                GlassButton(
                    text = if (canInstallUpdates) "Install update" else "Allow installs & update",
                    onClick = onInstall,
                    modifier = Modifier.fillMaxWidth(),
                    icon = if (canInstallUpdates) GlyphIcon.Check else GlyphIcon.Download,
                    primary = true,
                )
                if (!canInstallUpdates) {
                    Text(
                        text = "Android needs permission to install updates from MyMusicServer. You'll be taken to the system setting, then returned here to finish.",
                        color = MyMusicPalette.muted,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                    )
                }
            }

            AppUpdateState.Checking -> GlassButton(
                text = "Checking…",
                onClick = {},
                modifier = Modifier.fillMaxWidth(),
                icon = GlyphIcon.Refresh,
                enabled = false,
            )

            AppUpdateState.Error -> GlassButton(
                text = "Try again",
                onClick = onCheck,
                modifier = Modifier.fillMaxWidth(),
                icon = GlyphIcon.Refresh,
            )

            else -> GlassButton(
                text = "Check for updates",
                onClick = onCheck,
                modifier = Modifier.fillMaxWidth(),
                icon = GlyphIcon.Refresh,
            )
        }
    }
}

@Composable
private fun UpdateProgressBar(progress: Int?) {
    val shape = RoundedCornerShape(50)
    if (progress != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(shape)
                .background(MyMusicPalette.fillSoft)
                .border(1.dp, MyMusicPalette.lineSoft, shape),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0, 100) / 100f)
                    .height(6.dp)
                    .clip(shape)
                    .background(Brush.horizontalGradient(listOf(Color(0xFFD4D4D4), Color.White))),
            )
        }
    } else {
        val transition = rememberInfiniteTransition(label = "updateProgress")
        val shift by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1150, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "updateShift",
        )
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(shape)
                .background(MyMusicPalette.fillSoft)
                .border(1.dp, MyMusicPalette.lineSoft, shape),
        ) {
            val barWidth = size.width * 0.38f
            val start = -barWidth + (size.width + barWidth) * shift
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(start, 0f),
                size = Size(barWidth, size.height),
                cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
            )
        }
    }
}

@Composable
private fun UpdatePromptDialog(
    ready: Boolean,
    version: String,
    currentVersion: String,
    onLater: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onLater) {
        val shape = RoundedCornerShape(20.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(MyMusicPalette.modal)
                .border(1.dp, MyMusicPalette.line, shape)
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MyMusicPalette.on),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    icon = if (ready) GlyphIcon.Check else GlyphIcon.Download,
                    tint = MyMusicPalette.ink,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = if (ready) "UPDATE READY" else "UPDATE AVAILABLE",
                color = MyMusicPalette.faint,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
            Text(
                text = if (ready) "Install to finish updating" else "A new MyMusicServer is ready",
                color = MyMusicPalette.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = versionLabel(version),
                color = MyMusicPalette.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (ready) {
                    "The download is finished. Open the installer now to update MyMusicServer — it only takes a few seconds."
                } else {
                    "Download it now and keep using MyMusicServer while it downloads. You can also get it later from Settings."
                },
                color = MyMusicPalette.muted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
            )
            if (currentVersion.isNotBlank()) {
                Text(
                    text = "Installed ${versionLabel(currentVersion)}",
                    color = MyMusicPalette.faint,
                    fontSize = 10.sp,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassButton(
                    text = "Later",
                    onClick = onLater,
                    modifier = Modifier.weight(1f),
                )
                GlassButton(
                    text = if (ready) "Install now" else "Download now",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    primary = true,
                )
            }
        }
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

            GlyphIcon.Settings -> {
                drawCircle(
                    color = tint,
                    radius = 3.1f * s,
                    center = point(12f, 12f),
                    style = stroke,
                )
                drawCircle(
                    color = tint,
                    radius = 6.6f * s,
                    center = point(12f, 12f),
                    style = stroke,
                )
                for (angle in listOf(0f, 45f, 90f, 135f)) {
                    val radians = Math.toRadians(angle.toDouble())
                    val dx = kotlin.math.cos(radians).toFloat()
                    val dy = kotlin.math.sin(radians).toFloat()
                    drawLine(
                        color = tint,
                        start = point(12f + dx * 6.6f, 12f + dy * 6.6f),
                        end = point(12f + dx * 8.7f, 12f + dy * 8.7f),
                        strokeWidth = strokeWidth * s,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = tint,
                        start = point(12f - dx * 6.6f, 12f - dy * 6.6f),
                        end = point(12f - dx * 8.7f, 12f - dy * 8.7f),
                        strokeWidth = strokeWidth * s,
                        cap = StrokeCap.Round,
                    )
                }
            }

            GlyphIcon.Download -> {
                val path = Path().apply {
                    moveTo(12f * s, 4f * s)
                    lineTo(12f * s, 15f * s)
                    moveTo(8f * s, 11f * s)
                    lineTo(12f * s, 15f * s)
                    lineTo(16f * s, 11f * s)
                    moveTo(5f * s, 19.5f * s)
                    lineTo(19f * s, 19.5f * s)
                }
                drawPath(path, color = tint, style = stroke)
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

            GlyphIcon.Plus -> {
                drawLine(
                    color = tint,
                    start = point(12f, 5f),
                    end = point(12f, 19f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = point(5f, 12f),
                    end = point(19f, 12f),
                    strokeWidth = strokeWidth * s,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
