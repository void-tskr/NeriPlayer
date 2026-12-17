package com.dsh.unzip.ui

import android.app.Activity
import android.content.DialogInterface
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Backspace
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.theme.background.CustomBackground
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.common.NeriSwitch
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** 私密相册的独立存储目录。 */
internal fun prologuePrivateRoot(ctx: Context): File =
    File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "私密相册").apply { mkdirs() }

/** 私密相册的密码/解锁方式存储。密码只存随机盐 + PBKDF2 哈希。 */
internal object ProloguePrivateAuth {
    const val METHOD_FINGERPRINT = "fingerprint"
    const val METHOD_FACE = "face"
    const val METHOD_PASSWORD = "password"

    private const val PREFS = "prologue_private"
    private const val K_SALT = "pin_salt"
    private const val K_HASH = "pin_hash"
    private const val K_LEN = "pin_len"
    private const val K_PASSWORD = "unlock_password"
    private const val K_FINGERPRINT = "unlock_fingerprint"
    private const val K_FACE = "unlock_face"
    private const val ITERATIONS = 20_000

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasPassword(ctx: Context): Boolean = prefs(ctx).getString(K_HASH, null) != null

    fun pinLength(ctx: Context): Int =
        prefs(ctx).getInt(K_LEN, 6).takeIf { it in 4..6 } ?: 6

    fun isEnabled(ctx: Context, method: String): Boolean = when (method) {
        METHOD_PASSWORD -> prefs(ctx).getBoolean(K_PASSWORD, true)
        METHOD_FINGERPRINT -> prefs(ctx).getBoolean(K_FINGERPRINT, false)
        METHOD_FACE -> prefs(ctx).getBoolean(K_FACE, false)
        else -> false
    }

    fun setEnabled(ctx: Context, method: String, enabled: Boolean) {
        val editor = prefs(ctx).edit()
        val key = when (method) {
            METHOD_PASSWORD -> K_PASSWORD
            METHOD_FINGERPRINT -> K_FINGERPRINT
            METHOD_FACE -> K_FACE
            else -> return
        }
        editor.putBoolean(key, enabled).apply()
    }

    fun enabledCount(ctx: Context): Int = listOf(METHOD_PASSWORD, METHOD_FINGERPRINT, METHOD_FACE)
        .count { isEnabled(ctx, it) && (it != METHOD_FINGERPRINT || fingerprintAvailable(ctx)) && (it != METHOD_FACE || faceAvailable(ctx)) }

    fun setPassword(ctx: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2(pin, salt)
        val p = prefs(ctx)
        val editor = p.edit()
            .putString(K_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(K_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putInt(K_LEN, pin.length)
            .putBoolean(K_PASSWORD, true)
        // 第一次设置密码时只默认打开指纹；人脸是否可用取决于系统是否开放给应用，
        // 不默认打开，避免出现“开着人脸但系统只弹指纹”的误解
        if (!p.contains(K_FINGERPRINT)) editor.putBoolean(K_FINGERPRINT, fingerprintAvailable(ctx))
        if (!p.contains(K_FACE)) editor.putBoolean(K_FACE, false)
        editor.apply()
    }

    fun verify(ctx: Context, pin: String): Boolean {
        val p = prefs(ctx)
        val salt = p.getString(K_SALT, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        val stored = p.getString(K_HASH, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        return MessageDigest.isEqual(stored, pbkdf2(pin, salt))
    }

    private fun pbkdf2(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun fingerprintAvailable(ctx: Context): Boolean =
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)

    fun faceAvailable(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_FACE)

    fun biometricAvailable(ctx: Context): Boolean {
        val pm = ctx.packageManager
        val hasHardware = pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm.hasSystemFeature(PackageManager.FEATURE_FACE))
        if (!hasHardware) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ctx.getSystemService(BiometricManager::class.java)
                ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            val bm = ctx.getSystemService(BiometricManager::class.java)
            @Suppress("DEPRECATION")
            bm?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        } else {
            true
        }
    }

    fun biometricEnabled(ctx: Context): Boolean =
        (isEnabled(ctx, METHOD_FINGERPRINT) && fingerprintAvailable(ctx)) ||
            (isEnabled(ctx, METHOD_FACE) && faceAvailable(ctx))
}

private tailrec fun Context.prologueActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.prologueActivity()
    else -> null
}

/** 调系统指纹/人脸验证；取消、失败都走 onFailed，由界面回退到密码键盘。 */
private fun requestBiometric(
    ctx: Context,
    onSuccess: () -> Unit,
    onFailed: () -> Unit
): Boolean {
    val activity = ctx.prologueActivity() ?: return false
    if (!ProloguePrivateAuth.biometricAvailable(ctx)) return false
    return try {
        val executor = androidx.core.content.ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("私密相册")
            .setSubtitle("请验证指纹或人脸")
            .setNegativeButton(
                "使用密码",
                executor,
                DialogInterface.OnClickListener { _, _ -> onFailed() }
            )
            .build()
        prompt.authenticate(
            CancellationSignal(),
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onFailed()
                }

                override fun onAuthenticationFailed() {
                    // 一次指纹没对上，系统还会继续，不直接退回密码
                }
            }
        )
        true
    } catch (_: Exception) {
        false
    }
}

/** 全屏锁屏：没设过密码时走首次设置；已设密码时先尝试已开启的生物识别，失败/取消退回数字键盘。 */
@Composable
internal fun ProloguePrivateLockScreen(
    onCancel: () -> Unit,
    onUnlocked: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var setup by remember { mutableStateOf(!ProloguePrivateAuth.hasPassword(ctx)) }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var biometricTried by remember { mutableStateOf(false) }
    var setupLength by remember { mutableStateOf(6) }
    val pinLength = remember { ProloguePrivateAuth.pinLength(ctx) }
    val targetLength = firstPin?.length ?: if (setup) setupLength else pinLength

    fun finishSetup() {
        val pin = firstPin
        if (pin != null) {
            ProloguePrivateAuth.setPassword(ctx, pin)
            onUnlocked()
        }
    }

    fun submit(pin: String) {
        if (setup) {
            if (ProloguePrivateAuth.hasPassword(ctx)) {
                // 已有密码，改密/验证由调用方处理
            }
            if (firstPin == null) {
                firstPin = pin
                input = ""
                message = "请再输入一次"
            } else if (pin == firstPin) {
                finishSetup()
            } else {
                firstPin = null
                input = ""
                message = "两次输入不一致，请重新设置"
            }
        } else {
            if (ProloguePrivateAuth.verify(ctx, pin)) {
                onUnlocked()
            } else {
                input = ""
                message = "密码错误，请重试"
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!setup && !biometricTried) {
            biometricTried = true
            if (ProloguePrivateAuth.biometricEnabled(ctx)) {
                val launched = requestBiometric(ctx, onSuccess = { onUnlocked() }, onFailed = {})
                if (!launched) message = "生物识别不可用，请输入密码"
            }
        }
    }

    BackHandler { onCancel() }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
    Box(
        Modifier
            .fillMaxSize()
    ) {
        ProloguePrivateBackdrop(Modifier.fillMaxSize())
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCancel) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                }
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(24.dp))
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                when {
                    setup && firstPin == null -> "设置私密相册密码"
                    setup -> "再次输入密码"
                    else -> "输入密码"
                },
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    setup -> "请选择 4 位或 6 位密码"
                    else -> "解锁私密相册"
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(28.dp))
            if (setup && firstPin == null) {
                CleanSegmentedTabs(
                    labels = listOf("4 位", "6 位"),
                    selectedIndex = if (setupLength == 4) 0 else 1,
                    onSelected = {
                        setupLength = if (it == 0) 4 else 6
                        input = ""
                    },
                    modifier = Modifier.width(200.dp)
                )
                Spacer(Modifier.height(18.dp))
            }
            PinDots(count = targetLength, filled = input.length)
            if (message != null) {
                Spacer(Modifier.height(12.dp))
                Text(message!!, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.weight(1f))
            PinKeypad(
                onDigit = {
                    if (input.length < targetLength) {
                        input += it
                        message = null
                        if (input.length == targetLength) {
                            submit(input)
                        }
                    }
                },
                onBackspace = {
                    if (input.isNotEmpty()) input = input.dropLast(1)
                }
            )
            if (setup && firstPin != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(
                    enabled = input.length == firstPin?.length,
                    onClick = { input = ""; firstPin = null; message = null }
                ) { Text("重新输入") }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "忘记密码只能清空应用数据，无法找回",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
        }
    }
    }
}

@Composable
private fun PinDots(count: Int, filled: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(count) { index ->
            Box(
                Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(
                        if (index < filled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                    )
            )
        }
    }
}

/** OPPO 风格数字键盘：0-9 三列，左下空位、右下退格。 */
@Composable
private fun PinKeypad(
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit
) {
    val rows = listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9')
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                row.forEach { digit ->
                    Box(
                        Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .clickable { onDigit(digit) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(digit.toString(), fontSize = 26.sp)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Spacer(Modifier.size(72.dp))
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .clickable { onDigit('0') },
                contentAlignment = Alignment.Center
            ) {
                Text("0", fontSize = 26.sp)
            }
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .clickable { onBackspace() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Backspace, contentDescription = "删除")
            }
        }
    }
}

/** 私密相册设置：解锁方式开关 + 修改密码（复用 App 设置页的卡片与行样式）。 */
@Composable
internal fun ProloguePrivateSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var version by remember { mutableStateOf(0) }
    var changing by remember { mutableStateOf(false) }
    val fingerprintAvailable = ProloguePrivateAuth.fingerprintAvailable(ctx)
    val faceAvailable = ProloguePrivateAuth.faceAvailable(ctx)

    Dialog(
        onDismissRequest = { if (changing) changing = false else onBack() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            Modifier
                .fillMaxSize()
        ) {
            ProloguePrivateBackdrop(Modifier.fillMaxSize())
            if (changing) {
                PrologueChangePasswordScreen(
                    onDone = { changing = false },
                    onCancel = { changing = false }
                )
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 20.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                        }
                        Text(
                            "私密相册设置",
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    MiuixSettingsSectionCard {
                        MiuixSettingsSectionIntro(
                            title = "解锁方式",
                            description = "至少保留一种；生物识别不可用时仍会回到密码"
                        )
                        PrivateSwitchRow(
                            icon = Icons.Outlined.Fingerprint,
                            title = "指纹解锁",
                            supporting = if (fingerprintAvailable) null else "本机不支持指纹",
                            checked = ProloguePrivateAuth.isEnabled(
                                ctx, ProloguePrivateAuth.METHOD_FINGERPRINT
                            ),
                            enabled = fingerprintAvailable,
                            onCheckedChange = {
                                ProloguePrivateAuth.setEnabled(
                                    ctx, ProloguePrivateAuth.METHOD_FINGERPRINT, it
                                )
                                version++
                            }
                        )
                        PrivateSwitchRow(
                            icon = Icons.Outlined.Face,
                            title = "人脸解锁",
                            supporting = if (faceAvailable) "部分机型系统只提供指纹，以系统弹窗为准" else "本机未开放人脸给应用",
                            checked = ProloguePrivateAuth.isEnabled(
                                ctx, ProloguePrivateAuth.METHOD_FACE
                            ),
                            enabled = faceAvailable,
                            onCheckedChange = {
                                ProloguePrivateAuth.setEnabled(
                                    ctx, ProloguePrivateAuth.METHOD_FACE, it
                                )
                                version++
                            }
                        )
                        PrivateSwitchRow(
                            icon = Icons.Outlined.Lock,
                            title = "密码解锁",
                            supporting = null,
                            checked = ProloguePrivateAuth.isEnabled(
                                ctx, ProloguePrivateAuth.METHOD_PASSWORD
                            ),
                            enabled = true,
                            onCheckedChange = {
                                ProloguePrivateAuth.setEnabled(
                                    ctx, ProloguePrivateAuth.METHOD_PASSWORD, it
                                )
                                version++
                            }
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    MiuixSettingsSectionCard {
                        ListItem(
                            headlineContent = { Text("修改密码") },
                            supportingContent = { Text("验证旧密码后设置新的 4 位或 6 位密码") },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { changing = true }
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(version) {
        if (ProloguePrivateAuth.enabledCount(ctx) == 0) {
            ProloguePrivateAuth.setEnabled(ctx, ProloguePrivateAuth.METHOD_PASSWORD, true)
            Toast.makeText(ctx, "至少保留一种解锁方式，已为你打开密码", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun PrivateSwitchRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    supporting: String?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (supporting != null) {
            { Text(supporting) }
        } else {
            null
        },
        leadingContent = {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp)
            )
        },
        trailingContent = {
            MiuixSettingsSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

/** 修改密码：验证旧密码 → 输入新密码（4-6 位）→ 再输一次。 */
@Composable
private fun PrologueChangePasswordScreen(
    onDone: () -> Unit,
    onCancel: () -> Unit
) {
    val ctx = LocalContext.current
    var stage by remember { mutableStateOf(0) } // 0 旧密码 1 新密码 2 再确认 3 完成
    var input by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val oldLength = remember { ProloguePrivateAuth.pinLength(ctx) }
    var newLength by remember { mutableStateOf(6) }
    val targetLength = when (stage) {
        0 -> oldLength
        1 -> newLength
        2 -> firstPin?.length ?: 6
        else -> 6
    }

    fun reset() {
        input = ""
        message = null
    }

    BackHandler { onCancel() }

    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
            }
            Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(20.dp))
        Text(
            when (stage) {
                0 -> "验证旧密码"
                1 -> "设置新密码"
                2 -> "再次输入新密码"
                else -> "密码已修改"
            },
            fontSize = 20.sp,
            fontWeight = FontWeight.Medium
        )
        if (stage == 1) {
            Spacer(Modifier.height(6.dp))
            Text(
                "选择 4 位或 6 位，再输入新密码",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(24.dp))
        if (stage == 1) {
            CleanSegmentedTabs(
                labels = listOf("4 位", "6 位"),
                selectedIndex = if (newLength == 4) 0 else 1,
                onSelected = {
                    newLength = if (it == 0) 4 else 6
                    input = ""
                },
                modifier = Modifier.width(200.dp)
            )
            Spacer(Modifier.height(18.dp))
        }
        PinDots(count = targetLength, filled = input.length)
        if (message != null) {
            Spacer(Modifier.height(12.dp))
            Text(message!!, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.weight(1f))
        if (stage <= 2) {
            PinKeypad(
                onDigit = {
                    if (input.length < targetLength) {
                        input += it
                        message = null
                        if (input.length == targetLength) {
                            when (stage) {
                                0 -> {
                                    if (ProloguePrivateAuth.verify(ctx, input)) {
                                        stage = 1
                                        reset()
                                    } else {
                                        reset()
                                        message = "旧密码不正确"
                                    }
                                }
                                1 -> {
                                    firstPin = input
                                    stage = 2
                                    reset()
                                }
                                2 -> {
                                    if (input == firstPin) {
                                        if (firstPin != null) ProloguePrivateAuth.setPassword(ctx, firstPin!!)
                                        stage = 3
                                        reset()
                                    } else {
                                        stage = 1
                                        firstPin = null
                                        reset()
                                        message = "两次输入不一致，请重新设置"
                                    }
                                }
                            }
                        }
                    }
                },
                onBackspace = { if (input.isNotEmpty()) input = input.dropLast(1) }
            )
        }
        when (stage) {
            2 -> {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = {
                    firstPin = null
                    stage = 1
                    reset()
                }) { Text("重新设置") }
            }
            3 -> {
                TextButton(onClick = onDone) { Text("完成") }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** 私密相册这几个全屏覆盖层里复用 App 的自定义背景图（不显示为纯黑）。 */
@Composable
internal fun ProloguePrivateBackdrop(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val repo = remember { AppContainer.settingsRepo }
    val imageUri by repo.backgroundImageUriFlow.collectAsStateWithLifecycle(initialValue = null)
    val blur by repo.backgroundImageBlurFlow.collectAsStateWithLifecycle(initialValue = 0f)
    val darkAlpha by repo.backgroundImageAlphaFlow.collectAsStateWithLifecycle(initialValue = 0.2f)
    val prefs = remember {
        ctx.getSharedPreferences("prologue_bg_alpha", Context.MODE_PRIVATE)
    }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val effectiveAlpha = if (isDark) darkAlpha else prefs.getFloat("light", 1f)
    Box(modifier.background(MaterialTheme.colorScheme.background)) {
        if (imageUri != null) {
            CustomBackground(
                imageUri = imageUri,
                blur = blur,
                alpha = effectiveAlpha
            )
            // 私密页的文字/键盘直接压在背景图上，加一层主题底色保证可读
            Box(
                Modifier
                    .matchParentSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.35f))
            )
        }
    }
}
