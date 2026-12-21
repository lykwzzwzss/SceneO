package com.omarea.utils

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.DaemonKernelClient
import com.omarea.common.shell.KeepShell
import com.omarea.library.basic.AccessibleServiceState
import com.omarea.library.device.BatteryCapacity
import com.omarea.model.BatteryStatus
import com.omarea.permissions.CheckRootStatus
import com.omarea.scene_mode.CpuConfigInstaller
import com.omarea.scene_mode.ModeSwitcher
import com.omarea.store.BatteryHistoryStore
import com.omarea.store.ChargeSpeedStore
import com.omarea.store.SpfConfig
import com.omarea.vtools.AccessibilityScenceMode
import com.omarea.vtools.services.KeepAliveService
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object KeepAliveManager {
    const val DAEMON_PROTOCOL = 4
    private const val CHARGE_UNIT_REVISION = "charge_unit_revision"
    private val curveImportLock = Any()
    private val statusLock = Any()
    // 独立 Root Shell，避免部署/停机等长耗时操作阻塞 KeepShellPublic 的全局锁（启动权限检查、UI 探测等）
    private val daemonShell by lazy { KeepShell(true) }
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pendingSync: Job? = null
    private val configListeners = ArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    private const val PKG = "com.omarea.vtools"
    private const val LOCK_PATH = "/data/adb/scene_daemon.lock"
    private const val BASE_DIR = "/data/adb/scene_daemon"
    private const val BIN_DIR = "$BASE_DIR/bin"
    private const val CONFIG_DIR = "$BASE_DIR/config"
    private const val RUN_DIR = "$BASE_DIR/run"
    private const val STATE_DIR = "$BASE_DIR/state"

    private const val DAEMON_BIN = "$BIN_DIR/scene_daemon"
    private const val ROOT_POWERCFG_PATH = "$BIN_DIR/powercfg.sh"
    private const val DAEMON_CONF = "$CONFIG_DIR/scene_daemon.conf"

/** 关保活时没有 Root、系统保活名单没还原，等下次拿到 Root 再补做 */
private const val KEEP_ALIVE_REVERT_PENDING = "keep_alive_revert_pending"

/** 无 Root 时清过历史，daemon 侧采样文件还留着，等 Root 回来补清 */
private const val CURVE_WIPE_PENDING_CHARGE = "curve_wipe_pending_charge"
private const val CURVE_WIPE_PENDING_POWER = "curve_wipe_pending_power"
    private const val APP_MODES_TSV = "$CONFIG_DIR/scene_app_modes.tsv"
    private const val CUSTOM_MODES_CONF = "$CONFIG_DIR/custom_modes.conf"
    private const val ACTIVE_CAPS_PATH = "$CONFIG_DIR/active_caps"
    private const val LIFECYCLE_CONF = "$CONFIG_DIR/lifecycle.conf"
    private const val BOOT_MARK_FILE = "$RUN_DIR/boot_started"
    private const val CHARGE_STATE_PATH = "$STATE_DIR/charge_state"
    private const val CHARGE_SAMPLES_PATH = "$STATE_DIR/charge_samples.tsv"
    private const val CHARGE_DRAIN_PATH = "$STATE_DIR/charge_drain.tsv"
    private const val POWER_SAMPLES_PATH = "$STATE_DIR/power_samples.tsv"
    private const val POWER_DRAIN_PATH = "$STATE_DIR/power_drain.tsv"
    private const val SERVICE_D_DIR = "/data/adb/service.d"
    private const val SERVICE_D_SCRIPT = "$SERVICE_D_DIR/scene_daemon.sh"
    private const val KEEP_ALIVE_JOURNAL = "/data/adb/scene_keep_alive_restore"

    // service.d 是唯一启动入口（Magisk / KernelSU / APatch 都会执行这里），不依赖附加模块

    @Volatile
    private var lastDaemonCheckMs: Long = 0L
    @Volatile
    private var lastA11yDaemonWakeMs: Long = 0L
    @Volatile
    private var lastDaemonBattery: DaemonBattery? = null
    @Volatile
    private var lastDaemonBatteryAt: Long = 0L
    @Volatile
    private var lastDaemonStatus: DaemonStatus = DaemonStatus(running = false)
    @Volatile
    private var committingCaps: Set<String> = emptySet()
    private val activeChargeWrites = java.util.concurrent.atomic.AtomicInteger(0)
    private val activeCurveWrites = java.util.concurrent.atomic.AtomicInteger(0)
    private val activeSchedWrites = java.util.concurrent.atomic.AtomicInteger(0)

    fun <T> runAppChargeWrite(context: Context, block: () -> T): T? {
        activeChargeWrites.incrementAndGet()
        return try {
            if (isDaemonManagingCharge(context)) null else block()
        } finally {
            activeChargeWrites.decrementAndGet()
        }
    }

    fun <T> runAppCurveWrite(context: Context, block: () -> T): T? {
        activeCurveWrites.incrementAndGet()
        return try {
            if (isDaemonManagingCurves(context)) null else block()
        } finally {
            activeCurveWrites.decrementAndGet()
        }
    }

    fun <T> runAppSchedWrite(context: Context, block: () -> T): T? {
        activeSchedWrites.incrementAndGet()
        return try {
            if (isDaemonManagingScheduler(context)) null else block()
        } finally {
            activeSchedWrites.decrementAndGet()
        }
    }

    private fun waitAppWritesQuiescent(caps: Set<String>, timeoutMs: Long = 3000L): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val chargeIdle = "charge" !in caps || activeChargeWrites.get() == 0
            val curveIdle = "curve" !in caps || activeCurveWrites.get() == 0
            val schedIdle = "sched" !in caps || activeSchedWrites.get() == 0
            if (chargeIdle && curveIdle && schedIdle) return true
            Thread.sleep(25)
        }
        return ("charge" !in caps || activeChargeWrites.get() == 0) &&
            ("curve" !in caps || activeCurveWrites.get() == 0) &&
            ("sched" !in caps || activeSchedWrites.get() == 0)
    }

    /** daemon 单源的电池快照；引擎不可用时为 null，由 App 自行兜底 */
    data class DaemonBattery(
        val capacity: Int,
        val currentMilliamps: Long,
        val temperatureC: Double,
        val millivolts: Int,
        val charging: Boolean
    )

    data class DaemonStatus(
        val running: Boolean,
        val proto: Int = 1,
        val buildId: String = "",
        val staged: Boolean = false,
        val statusUnknown: Boolean = false,
        val caps: Set<String> = emptySet(),
        val activeCaps: Set<String>? = null,
        val chargeReady: Boolean = false,
        val chargePaused: Boolean = false,
        val chargeRecoveryNeeded: Boolean = false,
        val curveReady: Boolean = false,
        val schedulerReady: Boolean = false,
        val pid: Int = -1,
        val appPid: Int = -1,
        val revives: Long = 0,
        val keepsAppAlive: Boolean = false,
        val battery: DaemonBattery? = null,
        val currentMode: String = "",
        val topApp: String = "",
        val manualSeq: Long = 0,
        val appliedManualSeq: Long = 0,
        val manualApplyOk: Boolean = true,
        /** daemon 已尝试但未成功的次数；>0 且 appliedManualSeq 未推进 = 仍在重试 */
        val manualTries: Long = 0,
        val raw: String = ""
    )

    enum class CommandOutcome {
        ACCEPTED,
        EXECUTED,
        /** 请求已受理、尚未确认，daemon 会继续重试 */
        RETRYING,
        FAILED
    }

    data class DaemonCommandResult(
        val outcome: CommandOutcome,
        val detail: String = "",
        /** SET_MODE 分配到的请求号，调用方据此继续跟踪重试结果 */
        val seq: Long = 0L
    ) {
        val succeeded: Boolean get() = outcome == CommandOutcome.EXECUTED
    }

    fun isDaemonAutostart(context: Context): Boolean {
        val spf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        ensureAutostartInitialized(spf)
        return spf.getBoolean(SpfConfig.GLOBAL_SPF_DAEMON_AUTOSTART, false)
    }

    private fun ensureAutostartInitialized(spf: android.content.SharedPreferences) {
        if (spf.getBoolean(SpfConfig.GLOBAL_SPF_DAEMON_AUTOSTART_INIT, false)) return
        val legacyEnhanced = spf.getBoolean(SpfConfig.GLOBAL_SPF_KEEP_ALIVE_ENHANCED, false)
        spf.edit()
            .putBoolean(SpfConfig.GLOBAL_SPF_DAEMON_AUTOSTART, legacyEnhanced)
            .putBoolean(SpfConfig.GLOBAL_SPF_DAEMON_AUTOSTART_INIT, true)
            .apply()
    }

    fun getPackagedBuildId(context: Context): String {
        val spf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        val stamp = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.longVersionCode}:${info.lastUpdateTime}"
        } catch (_: Exception) {
            "unknown"
        }
        val cachedStamp = spf.getString(SpfConfig.GLOBAL_SPF_DAEMON_BUILD_STAMP, null)
        val cachedId = spf.getString(SpfConfig.GLOBAL_SPF_DAEMON_BUILD_ID, null)
        if (cachedStamp == stamp && !cachedId.isNullOrEmpty()) {
            return cachedId
        }
        val srcBin = File(context.applicationInfo.nativeLibraryDir, "libscene_daemon.so")
        val extracted = extractBuildIdFromBinary(srcBin)
        if (extracted.isNotEmpty() && stamp != "unknown") {
            spf.edit()
                .putString(SpfConfig.GLOBAL_SPF_DAEMON_BUILD_STAMP, stamp)
                .putString(SpfConfig.GLOBAL_SPF_DAEMON_BUILD_ID, extracted)
                .apply()
        }
        return extracted
    }

    private fun extractBuildIdFromBinary(file: File): String {
        if (!file.exists()) return ""
        val marker = "SCENE_DAEMON_BUILD_ID=".toByteArray(Charsets.US_ASCII)
        return try {
            val bytes = file.readBytes()
            val idx = indexOfBytes(bytes, marker)
            if (idx < 0) return ""
            val start = idx + marker.size
            var end = start
            while (end < bytes.size && bytes[end] != 0.toByte() && end - start < 64) {
                end++
            }
            String(bytes, start, end - start, Charsets.US_ASCII)
        } catch (_: Exception) {
            ""
        }
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun hasGlobalBootDirectory(): Boolean =
        "YES" in daemonShell.doCmdSync("""[ -d "$SERVICE_D_DIR" ] && echo YES""").lines()

    fun daemonBootEntry(): String? {
        if (!CheckRootStatus.lastCheckResult) return null
        val out = daemonShell.doCmdSync("""
            if grep -Fxq 'autostart=1' "$LIFECYCLE_CONF" && [ -x "$SERVICE_D_SCRIPT" ]; then
              echo SERVICE_D
            fi
        """.trimIndent())
        return if ("SERVICE_D" in out.lines()) "service.d" else null
    }

    fun isBootVerifiedThisSession(context: Context): Boolean {
        if (!CheckRootStatus.lastCheckResult) return false
        val expectedBuildId = getPackagedBuildId(context)
        val out = daemonShell.doCmdSync("""
            (
              [ -f "$BOOT_MARK_FILE" ] || exit 1
              sys_boot=${'$'}(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
              mark_boot=${'$'}(sed -n 's/^boot_id=//p' "$BOOT_MARK_FILE" 2>/dev/null | head -n 1)
              mark_build=${'$'}(sed -n 's/^build_id=//p' "$BOOT_MARK_FILE" 2>/dev/null | head -n 1)
              [ -n "${'$'}sys_boot" ] && [ "${'$'}sys_boot" = "${'$'}mark_boot" ] || exit 2
              printf 'BUILD=%s\n' "${'$'}mark_build"
            )
        """.trimIndent())
        val markBuild = out.lines().firstOrNull { it.startsWith("BUILD=") }?.substringAfter("BUILD=") ?: return false
        if (expectedBuildId.isNotEmpty() && markBuild != expectedBuildId) return false
        return markBuild.isNotEmpty()
    }

    /**
     * 一级：保活模式（电池优化白名单 + 后台权限 + 已适配 ROM 自动补齐）
     */
    @Synchronized
    fun applyKeepAlive(context: Context): String {
        if (!keepAliveRequested(context)) return "保活模式已关闭"
        val hasRoot = CheckRootStatus.lastCheckResult
        if (!hasRoot) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$PKG")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
            }
            return if (ensureForegroundIfNeeded(context)) "已开启前台保活，请确认系统电池优化授权"
            else "Android 未确认启动前台保活服务"
        }

        val androidUser = context.applicationInfo.uid / 100000
        val script = """
            (
            umask 077
            touch "$KEEP_ALIVE_JOURNAL" || exit 1
            failed=0
            list=${'$'}(dumpsys deviceidle whitelist) || { echo "FAIL:电池白名单查询"; exit 1; }
            if ! printf '%s\n' "${'$'}list" | grep -Fq "user,$PKG,"; then
              if (grep -Fxq whitelist "$KEEP_ALIVE_JOURNAL" || echo whitelist >> "$KEEP_ALIVE_JOURNAL") &&
                  dumpsys deviceidle whitelist +$PKG >/dev/null &&
                  dumpsys deviceidle whitelist | grep -Fq "user,$PKG,"; then
                :
              else
                echo "FAIL:电池白名单"
                failed=1
              fi
            fi
            for op in RUN_IN_BACKGROUND RUN_ANY_IN_BACKGROUND 10008; do
              current=${'$'}(cmd appops get --user $androidUser $PKG "${'$'}op" </dev/null 2>/dev/null) || continue
              mode=${'$'}(printf '%s\n' "${'$'}current" | sed -n '/^Default mode:/d; s/^[^:]*: \([a-z]*\).*/\1/p' | head -n 1)
              default_mode=${'$'}(printf '%s\n' "${'$'}current" | sed -n 's/^Default mode: \([a-z]*\).*/\1/p')
              if [ -z "${'$'}mode" ]; then
                # An unregistered vendor op has neither an explicit mode nor a default.
                [ -n "${'$'}default_mode" ] || continue
                mode=default
              fi
              case "${'$'}mode" in allow) continue ;; ignore|deny|foreground|default) ;; *) continue ;; esac
              [ "${'$'}mode" = default ] && [ "${'$'}default_mode" = allow ] && continue
              if (grep -q "^appop ${'$'}op " "$KEEP_ALIVE_JOURNAL" ||
                  printf 'appop %s %s\n' "${'$'}op" "${'$'}mode" >> "$KEEP_ALIVE_JOURNAL") &&
                  cmd appops set --user $androidUser $PKG "${'$'}op" allow </dev/null >/dev/null &&
                  cmd appops get --user $androidUser $PKG "${'$'}op" </dev/null | grep -q '^[^:]*: allow'; then
                :
              else
                echo "FAIL:后台权限 ${'$'}op"
                failed=1
              fi
            done

            if [ -d /data/oplus/os/battery ]; then
              patch_xml() {
                f="${'$'}1"
                tag="${'$'}2"
                [ -f "${'$'}f" ] || return 0
                grep -Fq "$PKG" "${'$'}f" && return 0
                if grep -q '</gs>' "${'$'}f"; then
                  if sed -i "s|</gs>|${'$'}tag</gs>|" "${'$'}f"; then
                    printf 'xml %s\n' "${'$'}f" >> "$KEEP_ALIVE_JOURNAL" || failed=1
                  else
                    failed=1
                  fi
                else
                  echo "FAIL:系统保活名单 ${'$'}{f##*/}"
                  failed=1
                fi
              }
              patch_xml /data/oplus/os/battery/allow_prohibit_app.xml "<allow>$PKG</allow>"
              patch_xml /data/oplus/os/battery/not_restrict.xml "<p att=\"$PKG\" />"
              patch_xml /data/oplus/os/battery/startinfo_white.xml "<p att=\"$PKG\" />"
              patch_xml /data/oplus/os/battery/recent_lock.xml "<p att=\"$PKG\" />"
              patch_xml /data/oplus/os/battery/doze_wl_local.xml "<wl>$PKG</wl>"
            fi
            [ "${'$'}failed" = 0 ] && echo APPLIED
            )
        """.trimIndent()

        val out = daemonShell.doCmdSync(script)
        val foreground = ensureForegroundIfNeeded(context)
        val failures = out.lineSequence().filter { it.startsWith("FAIL:") }
            .map { it.removePrefix("FAIL:") }.joinToString("、")
        return when {
            failures.isNotEmpty() -> "以下保活设置失败：$failures"
            "APPLIED" !in out.lines() -> "保活设置失败：Root 命令未返回确认"
            !foreground -> "后台权限已配置，Android 拒绝启动前台保活服务"
            else -> "已开启 Scene App 保活"
        }
    }

    private fun keepAliveRequested(context: Context): Boolean =
        context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
            .getBoolean(SpfConfig.GLOBAL_SPF_KEEP_ALIVE, false)

    /** Root 恢复后补做上次没完成的系统保活名单还原 */
    /** Root 恢复后补清无 Root 时期没能清掉的 daemon 采样文件 */
    private fun completePendingCurveWipe(context: Context) {
        val prefs = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        for ((key, charge) in listOf(CURVE_WIPE_PENDING_CHARGE to true, CURVE_WIPE_PENDING_POWER to false)) {
            if (!prefs.getBoolean(key, false)) continue
            if (clearDaemonCurves(context, charge)) {
                prefs.edit().putBoolean(key, false).apply()
            }
        }
    }

    private fun completePendingKeepAliveRevert(context: Context): String? {
        val prefs = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEEP_ALIVE_REVERT_PENDING, false)) return null
        if (!CheckRootStatus.lastCheckResult) return null
        // 用户又打开了保活：现在的名单是对的，别把它还原掉
        if (keepAliveRequested(context)) {
            prefs.edit().putBoolean(KEEP_ALIVE_REVERT_PENDING, false).apply()
            return null
        }
        // 待办标记不在这里清：只有 disableKeepAlive() 确认系统设置全部还原（RESTORED）后才清，
        // 否则一次部分失败（journal 里还留着失败项）之后就再也没人自动重试了
        return disableKeepAlive(context)
    }

    @Synchronized
    fun disableKeepAlive(context: Context): String {
        if (keepAliveRequested(context)) return "保活仍处于开启状态"
        KeepAliveService.stopIfRunning(context)
        if (!CheckRootStatus.lastCheckResult) {
            // 系统保活名单（白名单 / OEM XML）只有 Root 能改回去。这里不能只说
            // 「已关闭」，否则用户以为干干净净，实际那些授权还挂着。
            context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE).edit()
                .putBoolean(KEEP_ALIVE_REVERT_PENDING, true)
                .apply()
            return "App 保活已关闭；系统保活名单未还原（无 Root），拿到 Root 后会自动补做"
        }
        val escapedPackage = PKG.replace(".", "\\.")
        val androidUser = context.applicationInfo.uid / 100000
        val revertScript = """
            (
            [ -f "$KEEP_ALIVE_JOURNAL" ] || { echo RESTORED; exit 0; }
            remaining="$KEEP_ALIVE_JOURNAL.tmp"
            umask 077
            : > "${'$'}remaining" || exit 1
            keep_failed() {
              echo "FAIL:${'$'}2"
              printf '%s\n' "${'$'}1" >> "${'$'}remaining" || exit 1
            }
            unpatch_xml() {
              f="${'$'}1"
              tag="${'$'}2"
              grep -F -x -q "xml ${'$'}f" "$KEEP_ALIVE_JOURNAL" || return 0
              [ -f "${'$'}f" ] || return 0
              if ! sed -i "s|${'$'}tag||g" "${'$'}f"; then
                keep_failed "xml ${'$'}f" "系统保活名单 ${'$'}{f##*/}"
              fi
            }
            unpatch_xml /data/oplus/os/battery/allow_prohibit_app.xml '<allow>$escapedPackage</allow>'
            unpatch_xml /data/oplus/os/battery/not_restrict.xml '<p att="$escapedPackage" />'
            unpatch_xml /data/oplus/os/battery/startinfo_white.xml '<p att="$escapedPackage" />'
            unpatch_xml /data/oplus/os/battery/recent_lock.xml '<p att="$escapedPackage" />'
            unpatch_xml /data/oplus/os/battery/doze_wl_local.xml '<wl>$escapedPackage</wl>'
            while read -r kind op previous <&3; do
              case "${'$'}kind" in
                whitelist)
                  list=${'$'}(dumpsys deviceidle whitelist) || { keep_failed whitelist "电池白名单查询"; continue; }
                  if printf '%s\n' "${'$'}list" | grep -Fq "user,$PKG,"; then
                    dumpsys deviceidle whitelist -$PKG >/dev/null
                    list=${'$'}(dumpsys deviceidle whitelist) || { keep_failed whitelist "电池白名单查询"; continue; }
                    if printf '%s\n' "${'$'}list" | grep -Fq "user,$PKG,"; then
                      keep_failed whitelist "电池白名单"
                    fi
                  fi ;;
                appop)
                  current=${'$'}(cmd appops get --user $androidUser $PKG "${'$'}op" </dev/null) ||
                    { keep_failed "appop ${'$'}op ${'$'}previous" "后台权限 ${'$'}op"; continue; }
                  if printf '%s\n' "${'$'}current" | grep -v '^Default mode:' | grep -q '^[^:]*: allow'; then
                    if ! cmd appops set --user $androidUser $PKG "${'$'}op" "${'$'}previous" </dev/null >/dev/null ||
                        ! current=${'$'}(cmd appops get --user $androidUser $PKG "${'$'}op" </dev/null); then
                      keep_failed "appop ${'$'}op ${'$'}previous" "后台权限 ${'$'}op"
                    elif printf '%s\n' "${'$'}current" | grep -v '^Default mode:' | grep -q '^[^:]*: allow'; then
                      keep_failed "appop ${'$'}op ${'$'}previous" "后台权限 ${'$'}op"
                    fi
                  fi ;;
              esac
            done 3< "$KEEP_ALIVE_JOURNAL"
            if [ -s "${'$'}remaining" ]; then
              mv -f "${'$'}remaining" "$KEEP_ALIVE_JOURNAL" || exit 1
            else
              rm -f "$KEEP_ALIVE_JOURNAL" "${'$'}remaining" && echo RESTORED
            fi
            )
        """.trimIndent()
        val out = daemonShell.doCmdSync(revertScript)
        if ("RESTORED" in out.lines()) {
            context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE).edit()
                .putBoolean(KEEP_ALIVE_REVERT_PENDING, false)
                .apply()
            return "已关闭 Scene App 保活，系统设置已还原"
        }
        // 没能确认系统设置全部还原：保留待办（失败项仍记录在 journal 中），
        // 下次拿到 Root 的 reconcile 入口会继续补做
        context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE).edit()
            .putBoolean(KEEP_ALIVE_REVERT_PENDING, true)
            .apply()
        val failures = out.lineSequence().filter { it.startsWith("FAIL:") }
            .map { it.removePrefix("FAIL:") }.joinToString("、")
        return if (failures.isNotEmpty()) "App 保活已关闭，以下设置尚未还原：$failures"
        else "App 保活已关闭，Root 命令未确认系统设置已还原"
    }

    /** 供设置页展示/一键恢复使用：真实的无障碍连接状态（不是 App 写进 conf 的旧值） */
    fun isAccessibilityServiceRunning(context: Context): Boolean = isAccessibilityRunning(context)

    private fun isAccessibilityRunning(context: Context): Boolean {
        return try {
            AccessibleServiceState().serviceRunning(context, "AccessibilityScenceMode")
        } catch (_: Exception) {
            false
        }
    }

    private fun ensureForegroundIfNeeded(context: Context): Boolean {
        fun isForeground() = KeepAliveService.isForegroundRunning()
        if (isForeground()) return true
        if (!KeepAliveService.start(context)) return false
        val deadline = SystemClock.elapsedRealtime() + 1500L
        while (!isForeground() && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(30)
        }
        return isForeground()
    }

    /**
     * 统一串行协调入口：一次性安装、版本升级与状态对账
     */
    @Synchronized
    fun reconcileInstalledDaemon(context: Context): Pair<Boolean, String> {
        if (!CheckRootStatus.lastCheckResult) {
            return Pair(false, "无 Root 权限")
        }
        // 上次关保活时没有 Root，系统保活名单还挂着，这里补做一次
        completePendingKeepAliveRevert(context)
        completePendingCurveWipe(context)
        daemonShell.doCmdSync("pkill -f libscene_sampler.so >/dev/null 2>&1 || killall libscene_sampler.so >/dev/null 2>&1 || true")
        val spf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        ensureAutostartInitialized(spf)

        val packagedBuildId = getPackagedBuildId(context)
        val status = queryDaemonStatus()

        if (status.running && !status.staged && status.proto == DAEMON_PROTOCOL &&
            (packagedBuildId.isEmpty() || status.buildId == packagedBuildId)
        ) {
            // 客户端可能因上一次连接失败正处于 30s 退避；这里已经确认引擎存活，立即解除退避，
            // 否则通知/状态读取还会继续走降级路径最多半分钟
            DaemonKernelClient.resetBackoff()
            syncDaemonConfig(context)
            syncAutostartScript(context)
            // 重装或被杀后，常驻通知服务不会自己回来：开关是开的时候就顺手恢复
            if (keepAliveRequested(context)) ensureForegroundIfNeeded(context)
            return Pair(true, "守护进程运行中 (PID ${status.pid})")
        }

        return deployOrMigrateDaemon(context)
    }

    @Synchronized
    fun deployOrMigrateDaemon(context: Context): Pair<Boolean, String> {
        if (!CheckRootStatus.lastCheckResult) return Pair(false, "引擎需要 Root 权限")
        val srcBin = File(context.applicationInfo.nativeLibraryDir, "libscene_daemon.so")
        val buildId = getPackagedBuildId(context)
        if (!srcBin.exists() || buildId.isEmpty()) return Pair(false, "无法验证内置守护进程")
        val control = shellQuote(srcBin.absolutePath)
        val autostart = isDaemonAutostart(context)
        val pending = shellQuote(buildLifecycleText(disabled = false, autostart = autostart, stage = "pending"))

        // Gate both boot entries before sending STOP. Keep hardware recovery records and curves in place.
        val stopOut = daemonShell.doCmdSync("""
            (
              umask 077
              mkdir -p "$CONFIG_DIR" && chmod 700 "$BASE_DIR" "$CONFIG_DIR" || exit 1
              ${writeLifecycleFile(pending)}
              $control --stop >/dev/null || exit 1
              rm -f "$ACTIVE_CAPS_PATH" || exit 1
              echo STOPPED
            )
        """.trimIndent())
        lastDaemonCheckMs = 0L
        if ("STOPPED" !in stopOut.lines()) {
            return Pair(false, "无法确认旧引擎停止并恢复充电，未完成部署")
        }

        val conf = shellQuote(buildConfigText(context, keepAliveRequested(context), isAccessibilityRunning(context)))
        val modes = shellQuote(buildAppModesText(context))
        val customModes = shellQuote(com.omarea.store.CpuConfigStorage(context).exportCustomModesConf())
        val expectedBuild = shellQuote(buildId)
        val prepareOut = daemonShell.doCmdSync("""
            (
              umask 077
              mkdir -p "$BIN_DIR" "$RUN_DIR" "$STATE_DIR" &&
                chmod 700 "$BIN_DIR" "$RUN_DIR" "$STATE_DIR" || exit 1
              cp $control "$DAEMON_BIN.new" && chmod 755 "$DAEMON_BIN.new" || exit 1
              [ "${'$'}("$DAEMON_BIN.new" --version)" = $expectedBuild ] || exit 1
              ${buildStageRootPowercfgCmd(context)}
              ${writeConfigFiles(conf, modes, customModes)}
              mv -f "$DAEMON_BIN.new" "$DAEMON_BIN" || exit 1
              "$DAEMON_BIN" --daemon --staged || exit 1
              for attempt in 1 2 3 4 5 6 7 8 9 10; do
                status=${'$'}("$DAEMON_BIN" --status 2>/dev/null)
                case " ${'$'}status " in
                  *" proto=$DAEMON_PROTOCOL "*" staged=1 "*" probed_caps=7 "*)
                    printf '%s\n' "${'$'}status"
                    exit 0 ;;
                esac
                sleep 0.25
              done
              exit 1
            )
        """.trimIndent())
        val staged = parseStatus(prepareOut)
        if (!staged.running || !staged.staged || staged.proto != DAEMON_PROTOCOL || staged.buildId != buildId) {
            return finishFailedDeployment(control, pending, "新版启动或验证失败")
        }

        if (autostart) {
            val (ok, message) = syncAutostartScript(context, writeLifecycle = false)
            if (!ok) return finishFailedDeployment(control, pending, message)
        }

        val readyCaps = buildList {
            if (staged.chargeReady) add("charge")
            if (staged.curveReady) add("curve")
            if (staged.schedulerReady) add("sched")
        }
        val caps = readyCaps.toSet()
        val committed = shellQuote(buildLifecycleText(disabled = false, autostart = autostart, stage = "committed", caps = readyCaps))
        committingCaps = caps
        try {
            if (!waitAppWritesQuiescent(caps)) {
                return finishFailedDeployment(control, pending, "等待 App 写入停止超时")
            }
            val commitOut = daemonShell.doCmdSync("""
                (
                  [ "${'$'}("$DAEMON_BIN" --commit ${shellQuote(readyCaps.joinToString(","))})" = "OK" ] || exit 1
                  ${writeLifecycleFile(committed)}
                  "$DAEMON_BIN" --status
                )
            """.trimIndent())
            val status = parseStatus(commitOut)
            if (!status.running || status.staged || status.proto != DAEMON_PROTOCOL ||
                status.buildId != buildId || status.activeCaps != caps) {
                return finishFailedDeployment(control, pending, "新版接管验证失败")
            }
            lastDaemonStatus = status
            lastDaemonCheckMs = SystemClock.elapsedRealtime()
            DaemonKernelClient.resetBackoff()
            if (keepAliveRequested(context)) ensureForegroundIfNeeded(context)
            return Pair(true, "引擎已重启并接管 (PID ${status.pid})")
        } finally {
            committingCaps = emptySet()
        }
    }

    private fun finishFailedDeployment(control: String, pending: String, reason: String): Pair<Boolean, String> {
        val out = daemonShell.doCmdSync("""
            (
              ${writeLifecycleFile(pending)}
              $control --stop >/dev/null || exit 1
              echo STOPPED
            )
        """.trimIndent())
        lastDaemonCheckMs = 0L
        return if ("STOPPED" in out.lines()) {
            Pair(false, "$reason，App 可继续使用，稍后可重试")
        } else {
            Pair(false, "$reason，尚未确认引擎停止或充电恢复")
        }
    }

    @Synchronized
    fun stopDaemon(context: Context): Pair<Boolean, String> {
        if (!CheckRootStatus.lastCheckResult) {
            return Pair(false, "无 Root 权限")
        }
        daemonShell.doCmdSync("pkill -f libscene_sampler.so >/dev/null 2>&1 || killall libscene_sampler.so >/dev/null 2>&1 || true")
        val control = packagedControl(context)
        val disabledLifecycle = shellQuote(buildLifecycleText(disabled = true, autostart = isDaemonAutostart(context), stage = "committed"))
        val stopScript = """
            (
              if [ -d "$CONFIG_DIR" ]; then
                ${writeLifecycleFile(disabledLifecycle)}
              fi
              rm -f "$SERVICE_D_SCRIPT" "$BOOT_MARK_FILE" || exit 1
              $control --stop >/dev/null || exit 1
              echo STOPPED
            )
        """.trimIndent()
        val out = daemonShell.doCmdSync(stopScript)
        lastDaemonCheckMs = 0L
        return when {
            out.lines().any { it == "STOPPED" } -> {
                context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(SpfConfig.GLOBAL_SPF_KEEP_ALIVE_ENHANCED, false)
                    .apply()

                lastDaemonStatus = DaemonStatus(running = false)
                lastDaemonCheckMs = SystemClock.elapsedRealtime()
                Pair(true, "已停止引擎并移除开机自启")
            }
            else -> Pair(false, "无法确认守护进程停止或充电恢复，可重试")
        }
    }

    @Synchronized
    fun uninstallAndCleanDaemon(context: Context): Pair<Boolean, String> {
        val (stopped, stopMsg) = stopDaemon(context)
        if (!stopped) return Pair(false, stopMsg)
        val cleanOut = daemonShell.doCmdSync("""
            (
              rm -rf "$BIN_DIR" "$CONFIG_DIR" "$STATE_DIR" || exit 1
              rm -f "$RUN_DIR/daemon.pid" "$BOOT_MARK_FILE" || exit 1
              echo CLEANED
            )
        """.trimIndent())
        return if (cleanOut.lines().any { it == "CLEANED" }) {
            // 引擎已是 App 的一部分，清空后立即重建，不留"未运行"的空窗期
            val (redeployed, redeployMsg) = deployOrMigrateDaemon(context)
            if (redeployed) Pair(true, "已重置并重新部署：$redeployMsg")
            else Pair(true, "引擎目录已清空，但重新部署失败：$redeployMsg")
        } else {
            Pair(false, "引擎已停止，但清理目录失败")
        }
    }

    @Synchronized
    fun setDaemonAutostart(context: Context, enabled: Boolean): Pair<Boolean, String> {
        if (!CheckRootStatus.lastCheckResult) return Pair(false, "需要 Root 权限才能设置开机自启")
        if (enabled && !hasGlobalBootDirectory()) {
            val created = daemonShell.doCmdSync("""mkdir -p "$SERVICE_D_DIR" && echo OK""")
            if ("OK" !in created.lines()) return Pair(false, "无法创建 /data/adb/service.d 目录")
        }
        val result = syncAutostartScript(context, enabled = enabled)
        if (result.first) {
            context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(SpfConfig.GLOBAL_SPF_DAEMON_AUTOSTART, enabled)
                .putBoolean(SpfConfig.GLOBAL_SPF_DAEMON_AUTOSTART_INIT, true)
                .apply()
        }
        return result
    }

    @Synchronized
    fun syncAutostartScript(
        context: Context,
        writeLifecycle: Boolean = true,
        enabled: Boolean = isDaemonAutostart(context)
    ): Pair<Boolean, String> {
        if (!CheckRootStatus.lastCheckResult) return Pair(false, "需要 Root 权限才能设置开机自启")
        val autostartEdit = if (writeLifecycle) """
            if [ -f "$LIFECYCLE_CONF" ]; then
              { grep -v '^autostart=' "$LIFECYCLE_CONF"; printf 'autostart=%s\n' "${if (enabled) 1 else 0}"; } \
                > "$LIFECYCLE_CONF.tmp" &&
                chmod 600 "$LIFECYCLE_CONF.tmp" && mv -f "$LIFECYCLE_CONF.tmp" "$LIFECYCLE_CONF" || exit 1
            fi
        """.trimIndent() else ""
        if (!enabled) {
            val out = daemonShell.doCmdSync("""
                (
                  $autostartEdit
                  rm -f "$SERVICE_D_SCRIPT" || exit 1
                  echo OK
                )
            """.trimIndent())
            return if ("OK" in out.lines()) Pair(true, "已关闭守护进程开机自启")
            else Pair(false, "关闭开机自启失败：无法更新启动脚本或状态文件")
        }
        val bootScript = try {
            context.assets.open("addin/scene_daemon_boot.sh").bufferedReader().use { it.readText() }
        } catch (_: java.io.IOException) {
            return Pair(false, "当前 APK 缺少开机启动脚本")
        }
        val script = "#!/system/bin/sh\n$bootScript"
        val out = daemonShell.doCmdSync("""
            (
              [ -x "$DAEMON_BIN" ] && [ -f "$LIFECYCLE_CONF" ] || exit 1
              mkdir -p "$SERVICE_D_DIR" || exit 1
              printf '%s' ${shellQuote(script)} > "$SERVICE_D_SCRIPT.tmp" &&
                chmod 755 "$SERVICE_D_SCRIPT.tmp" &&
                /system/bin/sh -n "$SERVICE_D_SCRIPT.tmp" &&
                mv -f "$SERVICE_D_SCRIPT.tmp" "$SERVICE_D_SCRIPT" || exit 1
              $autostartEdit
              echo OK
            )
        """.trimIndent())
        return if ("OK" in out.lines()) Pair(true, "已接入 service.d，重启后验证")
        else Pair(false, "无法写入 service.d 启动脚本")
    }

    private fun buildLifecycleText(
        disabled: Boolean,
        autostart: Boolean,
        stage: String,
        caps: List<String> = emptyList()
    ): String = buildString {
        append("disabled=").append(if (disabled) 1 else 0).append('\n')
        append("autostart=").append(if (autostart) 1 else 0).append('\n')
        append("stage=").append(stage).append('\n')
        if (stage == "committed") {
            append("caps=").append(caps.joinToString(",")).append('\n')
        }
    }

    private fun writeLifecycleFile(content: String): String = """
        printf '%s' $content > "$LIFECYCLE_CONF.tmp" && chmod 600 "$LIFECYCLE_CONF.tmp" &&
          mv -f "$LIFECYCLE_CONF.tmp" "$LIFECYCLE_CONF" || exit 1
    """.trimIndent()

    private fun writeConfigFiles(conf: String, modes: String, customModes: String): String = """
        printf '%s' $conf > "$DAEMON_CONF.tmp" && chmod 600 "$DAEMON_CONF.tmp" || exit 1
        printf '%s' $modes > "$APP_MODES_TSV.tmp" && chmod 600 "$APP_MODES_TSV.tmp" || exit 1
        printf '%s' $customModes > "$CUSTOM_MODES_CONF.tmp" && chmod 600 "$CUSTOM_MODES_CONF.tmp" || exit 1
        mv -f "$APP_MODES_TSV.tmp" "$APP_MODES_TSV" && mv -f "$CUSTOM_MODES_CONF.tmp" "$CUSTOM_MODES_CONF" && mv -f "$DAEMON_CONF.tmp" "$DAEMON_CONF" || exit 1
    """.trimIndent()

    fun observeConfig(context: Context) {
        if (configListeners.isNotEmpty()) return
        val app = context.applicationContext ?: context
        val keys = setOf(
            SpfConfig.GLOBAL_SPF_KEEP_ALIVE,
            SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL,
            SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DELAY, SpfConfig.GLOBAL_SPF_A11Y_KEEP, SpfConfig.GLOBAL_SPF_PROFILE_SOURCE,
            // a11y_keep = 动态调度 || 跳过广告，两者任一变化都要重新下发
            SpfConfig.GLOBAL_SPF_SKIP_AD,
            SpfConfig.GLOBAL_SPF_POWERCFG_FIRST_MODE, SpfConfig.GLOBAL_SPF_POWERCFG_SLEEP_MODE
        )
        for (name in listOf(SpfConfig.GLOBAL_SPF, SpfConfig.CHARGE_SPF, SpfConfig.POWER_CONFIG_SPF)) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (name != SpfConfig.GLOBAL_SPF || key in keys) requestConfigSync(app)
            }
            configListeners.add(listener)
            app.getSharedPreferences(name, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener)
        }
    }

    private val configRequestLock = Any()

    fun requestConfigSync(context: Context) {
        synchronized(configRequestLock) {
            pendingSync?.cancel()
            pendingSync = syncScope.launch {
                delay(150)
                syncDaemonConfig(context.applicationContext)
            }
        }
    }

    /**
     * 无障碍连上时确认引擎在跑（"开无障碍顺带拉起 daemon"）。
     * 幂等且节流：60s 内只跑一次，后台线程执行，无 Root 直接跳过。
     */
    fun ensureDaemonFromAccessibility(context: Context) {
        if (!CheckRootStatus.lastCheckResult) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastA11yDaemonWakeMs < 60_000L) return
        lastA11yDaemonWakeMs = now
        val appCtx = context.applicationContext ?: context
        Thread {
            try {
                reconcileInstalledDaemon(appCtx)
            } catch (_: Exception) {
            }
        }.start()
    }

    /**
     * 同步无障碍开关状态到 scene_daemon.conf 并通知热重载
     */
    @Synchronized
    fun syncDaemonConfig(context: Context) {
        if (!CheckRootStatus.lastCheckResult) return

        val confLiteral = shellQuote(buildConfigText(context, keepaliveEnabled = keepAliveRequested(context),
            a11yEnabled = isAccessibilityRunning(context)))
        val modesLiteral = shellQuote(buildAppModesText(context))
        val customModesLiteral = shellQuote(com.omarea.store.CpuConfigStorage(context).exportCustomModesConf())
        val stagePowercfgCmd = buildStageRootPowercfgCmd(context)
        val cmd = """
            (
              if [ -d "$CONFIG_DIR" ]; then
                $stagePowercfgCmd
                ${writeConfigFiles(confLiteral, modesLiteral, customModesLiteral)}
                if [ -x "$DAEMON_BIN" ]; then
                  "$DAEMON_BIN" --reload
                fi
              fi
            )
        """.trimIndent()
        val result = daemonShell.doCmdSync(cmd)
        lastDaemonCheckMs = 0L
        if ("OK" !in result.lines()) return

        val status = getCachedDaemonStatus(context)
        val active = status.activeCaps ?: return
        if (status.staged) return
        val ready = buildList {
            if (status.chargeReady) add("charge")
            if (status.curveReady) add("curve")
            if (status.schedulerReady) add("sched")
        }
        val acquiring = ready.toSet() - active
        if (acquiring.isEmpty()) return

        committingCaps = acquiring
        try {
            if (!waitAppWritesQuiescent(acquiring)) return
            daemonShell.doCmdSync("""
                "$DAEMON_BIN" --commit ${shellQuote(ready.joinToString(","))}
            """.trimIndent())
        } finally {
            lastDaemonCheckMs = 0L
            committingCaps = emptySet()
        }
    }

    fun pushTopAppHint(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val reply = DaemonKernelClient.sendCommand("SET_TOP_APP $packageName")
        if (reply != null) return reply == "OK"
        return daemonShell.doCmdSync(
            """[ -x "$DAEMON_BIN" ] && "$DAEMON_BIN" --set-top-app ${shellQuote(packageName)}"""
        ).trim() == "OK"
    }

    fun notifyDaemonPowerChanged(context: Context) {
        if (!CheckRootStatus.lastCheckResult) return
        DaemonKernelClient.sendCommand("POWER_CHANGED")
    }

    fun notifyScreenChanged(context: Context, screenOn: Boolean) {
        if (!CheckRootStatus.lastCheckResult) return
        DaemonKernelClient.sendCommand(if (screenOn) "SCREEN_CHANGED on" else "SCREEN_CHANGED off")
    }

    private val manualModeLock = Any()

    fun setManualMode(context: Context, mode: String, app: String): DaemonCommandResult = synchronized(manualModeLock) {
        if (!CheckRootStatus.lastCheckResult) {
            return DaemonCommandResult(CommandOutcome.FAILED, "daemon_disabled_or_no_root")
        }
        val pkgArg = if (app.isEmpty()) "-" else app
        val reply = (DaemonKernelClient.sendCommand("SET_MODE $mode $pkgArg 0")
            ?: daemonShell.doCmdSync(
                """[ -x "$DAEMON_BIN" ] && "$DAEMON_BIN" --set-mode ${shellQuote(mode)} ${shellQuote(pkgArg)} 0"""
            )).trim()
        if (!reply.startsWith("OK")) {
            val detail = reply.removePrefix("ERR ").ifEmpty { "unreachable" }
            return DaemonCommandResult(CommandOutcome.FAILED, detail)
        }
        val assignedSeq = reply.substringAfter("seq=", "").toLongOrNull() ?: 0L
        val deadline = SystemClock.elapsedRealtime() + 11000L
        var lastModeSeen = ""
        var polls = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            val status = queryDaemonStatus(context)
            lastDaemonStatus = status
            lastDaemonCheckMs = SystemClock.elapsedRealtime()
            lastModeSeen = status.currentMode
            // 被更新的一次请求替代：这是确定的最终结果，不能再等
            if (assignedSeq != 0L && status.manualSeq > assignedSeq) {
                return DaemonCommandResult(CommandOutcome.FAILED, "superseded", assignedSeq)
            }
            if (assignedSeq != 0L && status.appliedManualSeq >= assignedSeq) {
                return if (status.manualApplyOk) {
                    DaemonCommandResult(CommandOutcome.EXECUTED, status.currentMode.ifEmpty { mode }, assignedSeq)
                } else {
                    // 走到这里只有 cancel_manual_mode 路径：请求被取消，确定不会执行了
                    DaemonCommandResult(CommandOutcome.FAILED, "apply_failed", assignedSeq)
                }
            }
            // 已经试过一次没成功，daemon 仍在按 RETRY_DELAY 重试：报「仍在重试」，
            // 而不是把一次失败说成最终结果。
            if (status.manualTries > 0) {
                return DaemonCommandResult(CommandOutcome.RETRYING, lastModeSeen.ifEmpty { mode }, assignedSeq)
            }
            // 每次轮询都是一份完整 STATUS 往返。脚本通常几十毫秒就写完，前几次密一点，
            // 之后退避，别用 40ms 把 IPC 线程压满整个等待窗口。
            polls++
            Thread.sleep(if (polls <= 8) 40L else 150L)
        }
        return DaemonCommandResult(CommandOutcome.RETRYING, lastModeSeen.ifEmpty { mode }, assignedSeq)
    }

    fun setManualCharge(context: Context, paused: Boolean): DaemonCommandResult {
        if (!CheckRootStatus.lastCheckResult) {
            return DaemonCommandResult(CommandOutcome.FAILED, "daemon_disabled_or_no_root")
        }
        val command = if (paused) "CHARGE_PAUSE" else "CHARGE_RESUME"
        val arg = if (paused) "--charge-pause" else "--charge-resume"
        val reply = (DaemonKernelClient.sendCommand(command)
            ?: daemonShell.doCmdSync("""[ -x "$DAEMON_BIN" ] && "$DAEMON_BIN" $arg""").trim())
            .trim()
        lastDaemonCheckMs = 0L
        return when {
            reply == "OK" || reply.startsWith("OK ") -> DaemonCommandResult(CommandOutcome.EXECUTED, reply)
            reply == "ERR recovery_needed" -> DaemonCommandResult(CommandOutcome.FAILED, "recovery_needed")
            reply == "ERR unsupported" -> DaemonCommandResult(CommandOutcome.FAILED, "unsupported")
            reply.startsWith("ERR ") -> DaemonCommandResult(CommandOutcome.FAILED, reply.removePrefix("ERR "))
            reply.isEmpty() -> DaemonCommandResult(CommandOutcome.FAILED, "unreachable")
            else -> DaemonCommandResult(CommandOutcome.FAILED, reply)
        }
    }

    /**
     * 通知栏展开时的快刷路径：直接向 daemon 要一次即时电池读数（一次 sysfs 读，
     * abstract socket 往返，不 fork、不 Root），失败返回 null 由 App 自行兜底。
     */
    fun queryDaemonBattery(): DaemonBattery? {
        val reply = DaemonKernelClient.sendCommand("BATT") ?: return null
        if (!reply.startsWith("OK ")) return null
        var cap: Int? = null
        var ma: Long? = null
        var tempTenths: Int? = null
        var mv: Int? = null
        var charging = false
        for (token in reply.substringAfter(' ').split(' ')) {
            when {
                token.startsWith("batt_cap=") -> cap = token.substringAfter('=').toIntOrNull()
                token.startsWith("batt_ma=") -> ma = token.substringAfter('=').toLongOrNull()
                token.startsWith("batt_temp10=") -> tempTenths = token.substringAfter('=').toIntOrNull()
                token.startsWith("batt_mv=") -> mv = token.substringAfter('=').toIntOrNull()
                token == "batt_chg=1" -> charging = true
            }
        }
        val parsed = cap?.let {
            DaemonBattery(
                capacity = it,
                currentMilliamps = ma ?: 0L,
                temperatureC = (tempTenths ?: -10) / 10.0,
                millivolts = mv ?: 0,
                charging = charging
            )
        }
        if (parsed != null) {
            lastDaemonBattery = parsed
            lastDaemonBatteryAt = SystemClock.elapsedRealtime()
        }
        return parsed
    }

    /**
     * 最近一次成功取到的 daemon 电池快照。UI/广播回调里用它替代再发一次 IPC，
     * 避免在主线程做阻塞的 socket 往返。
     */
    fun cachedDaemonBattery(maxAgeMs: Long = 6000L): DaemonBattery? {
        val battery = lastDaemonBattery ?: return null
        return if (SystemClock.elapsedRealtime() - lastDaemonBatteryAt <= maxAgeMs) battery else null
    }

    fun getCachedDaemonStatus(context: Context): DaemonStatus {
        // 这里不按 Root 结果短路：abstract socket 不需要 Root，先问一次总比
        // 凭「还没探测完」就断言 daemon 没在跑更准。真连不上时，
        // queryDaemonStatus 会在无 Root 的情况下直接返回未运行，App 正常接管。
        val now = SystemClock.elapsedRealtime()
        if (lastDaemonCheckMs != 0L && now - lastDaemonCheckMs < 5000L) {
            return lastDaemonStatus
        }
        return synchronized(statusLock) {
            if (lastDaemonCheckMs != 0L && now - lastDaemonCheckMs < 5000L) {
                lastDaemonStatus
            } else {
                queryDaemonStatus(context).also {
                    lastDaemonStatus = it
                    lastDaemonCheckMs = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private fun daemonOwns(context: Context, cap: String): Boolean {
        if (cap in committingCaps) return true
        val status = getCachedDaemonStatus(context)
        return status.statusUnknown || (status.running && !status.staged &&
            (status.activeCaps?.contains(cap) ?: true))
    }

    fun isDaemonManagingCharge(context: Context): Boolean = daemonOwns(context, "charge")
    fun isDaemonManagingCurves(context: Context): Boolean = daemonOwns(context, "curve")
    fun isDaemonManagingScheduler(context: Context): Boolean = daemonOwns(context, "sched")

    fun updateCurrentUnit(context: Context, unit: Int): Boolean = synchronized(curveImportLock) {
        val prefs = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        val key = SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT
        val previous = prefs.getInt(key, SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT)
        val edit = prefs.edit().putInt(key, unit)
        if (unit != previous) {
            if (!ChargeSpeedStore(context).use { it.clearAll() }) return@synchronized false
            edit.putLong(CHARGE_UNIT_REVISION, prefs.getLong(CHARGE_UNIT_REVISION, 0L) + 1L)
        }
        edit.commit()
    }

    fun importDaemonCurves(context: Context, charge: Boolean): Boolean = synchronized(curveImportLock) {
        if (!CheckRootStatus.lastCheckResult) return@synchronized false
        val pending = if (charge) CHARGE_DRAIN_PATH else POWER_DRAIN_PATH
        val active = if (charge) CHARGE_SAMPLES_PATH else POWER_SAMPLES_PATH
        val command = if (charge) "--drain-charge" else "--drain-power"
        var imported = false
        val raw = daemonShell.doCmdSync("""
            if [ ! -f "$pending" ]; then
              if [ -x "$DAEMON_BIN" ]; then
                "$DAEMON_BIN" $command >/dev/null 2>&1
              fi
              if [ ! -f "$pending" ] && [ -s "$active" ] &&
                 [ "${'$'}(${packagedControl(context)} --is-stopped)" = STOPPED ]; then
                mv -f "$active" "$pending"
              fi
            fi
            ${readCurveBatch(pending)}
        """.trimIndent())
        commitCurveBatch(context, charge, pending, raw) || imported
    }

    fun clearDaemonCurves(context: Context, charge: Boolean): Boolean = synchronized(curveImportLock) {
        // 无 Root 时清不掉 daemon 的采样文件，但也不能因此禁止用户清空本地历史：
        // 没有 Root 的用户数据本来就全在本地库里。这里放行，同时记一笔，Root 恢复后
        // 把 daemon 侧残留清掉，否则那批旧样本会在下次导入时「复活」。
        if (!CheckRootStatus.lastCheckResult) {
            context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE).edit()
                .putBoolean(if (charge) CURVE_WIPE_PENDING_CHARGE else CURVE_WIPE_PENDING_POWER, true)
                .apply()
            return@synchronized true
        }
        val pending = if (charge) CHARGE_DRAIN_PATH else POWER_DRAIN_PATH
        val active = if (charge) CHARGE_SAMPLES_PATH else POWER_SAMPLES_PATH
        val clearArg = if (charge) "--clear-charge" else "--clear-power"
        val out = daemonShell.doCmdSync("""
            if [ "${'$'}(${packagedControl(context)} --is-stopped)" = STOPPED ]; then
              rm -f "$pending" "$active" || exit 1
            elif [ -x "$DAEMON_BIN" ]; then
              clear_out=${'$'}("$DAEMON_BIN" $clearArg 2>/dev/null) || exit 1
              [ "${'$'}clear_out" = "OK" ] || exit 1
            else
              exit 1
            fi
            echo CLEARED
        """.trimIndent())
        "CLEARED" in out.lines()
    }

    private fun readCurveBatch(path: String): String = """
        if [ -f "$path" ]; then
          cat "$path" && printf '\nSCENE_DRAIN_COMPLETE\n'
        fi
    """.trimIndent()

    private fun commitCurveBatch(context: Context, charge: Boolean, path: String, raw: String): Boolean {
        val marker = "\nSCENE_DRAIN_COMPLETE"
        if (!raw.endsWith(marker)) return false
        val payload = raw.removeSuffix(marker).trimEnd('\r', '\n')
        val committed = if (charge) importCharge(context, payload) else importPower(context, payload)
        if (!committed) return false
        return "REMOVED" in daemonShell.doCmdSync("""rm -f "$path" && echo REMOVED""").lines()
    }

    private fun importCharge(context: Context, payload: String): Boolean {
        val prefs = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        val revision = prefs.getLong(CHARGE_UNIT_REVISION, 0L)
        val samples = ArrayList<ChargeSpeedStore.ChargeSample>()
        var resetBeforeNextSample = false
        var newSession = false
        var discarded = false
        for (line in payload.lineSequence()) {
            if (line == "#RESET") {
                resetBeforeNextSample = true
                continue
            }
            val fields = line.split('\t')
            if (fields.size < 4) continue
            val time = fields[0].toLongOrNull() ?: continue
            val current = fields[1].toLongOrNull() ?: continue
            val capacity = fields[2].toIntOrNull() ?: continue
            val temperature = fields[3].toDoubleOrNull() ?: continue
            val duration = fields.getOrNull(4)?.toLongOrNull()?.coerceIn(1, 4000) ?: 1000L
            // Untagged legacy samples belong to the calibration before any recorded change.
            val sampleRevision = fields.getOrNull(5)?.toLongOrNull() ?: 0L
            if (sampleRevision != revision) {
                discarded = true
                continue
            }
            if (resetBeforeNextSample) {
                samples.clear()
                newSession = true
                resetBeforeNextSample = false
            }
            samples.add(ChargeSpeedStore.ChargeSample(time, current, capacity, temperature, duration))
        }
        // 解析不出任何可用样本（空批次 / 旧 revision 全被丢弃）属于「已消费」，
        // 返回 false 会让这个文件永远留在 pending 里，后面所有导入都堵死。
        if (samples.isEmpty()) return true
        val batch = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return ChargeSpeedStore(context).use { it.importBatch(batch, newSession, samples) }
    }

    private fun importPower(context: Context, payload: String): Boolean {
        val items = ArrayList<BatteryStatus>()
        for (line in payload.lineSequence()) {
            val fields = line.split('\t')
            if (fields.size < 9) continue
            val time = fields[0].toLongOrNull() ?: continue
            val temperature = fields[1].toDoubleOrNull() ?: continue
            val status = fields[2].toIntOrNull() ?: continue
            val current = fields[4].toIntOrNull() ?: continue
            val capacity = fields[7].toIntOrNull() ?: continue
            items.add(BatteryStatus().apply {
                this.time = time
                this.temperature = temperature
                this.status = status
                mode = fields[3]
                io = current
                packageName = fields[5]
                screenOn = fields[6] == "1"
                this.capacity = capacity
                powerMw = fields[8].toIntOrNull() ?: -1
            })
        }
        if (items.isEmpty()) return true
        return BatteryHistoryStore(context).use { it.insertBatch(items) }
    }

    fun queryDaemonStatus(context: Context = com.omarea.Scene.context): DaemonStatus {
        val direct = DaemonKernelClient.sendCommand("STATUS")
        if (direct?.startsWith("OK ") == true) return parseStatus(direct)
        if (!CheckRootStatus.lastCheckResult) {
            // 连不上就是明确"不在"：此时 App 必须自己接管采样与充电，不能撒手让功能静默停摆。
        // 真正的"未知"只留给下面的协议解析失败路径（daemon 在，但协议不兼容）。
        return DaemonStatus(running = false)
        }
        val control = packagedControl(context)
        val out = daemonShell.doCmdSync("""
            status=${'$'}($control --status 2>/dev/null)
            case "${'$'}status" in
              "OK "*) printf '%s\n' "${'$'}status" ;;
              *) $control --is-stopped ;;
            esac
        """.trimIndent())
        return if ("STOPPED" in out.lines()) DaemonStatus(running = false) else parseStatus(out)
    }

    private fun packagedControl(context: Context): String =
        shellQuote(File(context.applicationInfo.nativeLibraryDir, "libscene_daemon.so").absolutePath)

    private fun parseStatus(raw: String): DaemonStatus {
        val line = raw.lines().lastOrNull { it.trim().startsWith("OK ") }?.trim()
            ?: return DaemonStatus(running = false, statusUnknown = true, raw = raw.trim())
        var proto = 1
        var buildId = ""
        var staged = false
        var caps = emptySet<String>()
        var activeCaps: Set<String>? = null
        var chargeReady = false
        var chargePaused = false
        var chargeRecoveryNeeded = false
        var curveReady = false
        var schedulerReady = false
        var pid = -1
        var appPid = -1
        var revives = 0L
        var keepsAppAlive = false
        var battCapacity: Int? = null
        var battMa: Long? = null
        var battTempTenths: Int? = null
        var battMillivolts: Int? = null
        var battCharging = false
        var currentMode = ""
        var topApp = ""
        var manualSeq = 0L
        var appliedManualSeq = 0L
        var manualApplyOk = true
        var manualTries = 0L
        for (token in line.split(' ')) {
            when {
                token.startsWith("proto=") -> proto = token.substringAfter('=').toIntOrNull() ?: 1
                token.startsWith("build_id=") -> buildId = token.substringAfter('=')
                token == "staged=1" -> staged = true
                token.startsWith("caps=") -> caps = token.substringAfter('=').split(',').filter { it.isNotEmpty() }.toSet()
                token.startsWith("active_caps=") -> activeCaps = token.substringAfter('=').toIntOrNull()?.let { mask ->
                    buildSet {
                        if (mask and 1 != 0) add("charge")
                        if (mask and 2 != 0) add("curve")
                        if (mask and 4 != 0) add("sched")
                    }
                }
                token == "charge_ready=1" -> chargeReady = true
                token == "charge_paused=1" -> chargePaused = true
                token == "charge_recovery_needed=1" -> chargeRecoveryNeeded = true
                token == "curve_ready=1" -> curveReady = true
                token == "sched_ready=1" -> schedulerReady = true
                token == "keepalive=1" -> keepsAppAlive = true
                token.startsWith("batt_cap=") -> battCapacity = token.substringAfter('=').toIntOrNull()
                token.startsWith("batt_ma=") -> battMa = token.substringAfter('=').toLongOrNull()
                token.startsWith("batt_temp10=") -> battTempTenths = token.substringAfter('=').toIntOrNull()
                token.startsWith("batt_mv=") -> battMillivolts = token.substringAfter('=').toIntOrNull()
                token == "batt_chg=1" -> battCharging = true
                token.startsWith("pid=") -> pid = token.substringAfter('=').toIntOrNull() ?: -1
                token.startsWith("app_pid=") -> appPid = token.substringAfter('=').toIntOrNull() ?: -1
                token.startsWith("revives=") -> revives = token.substringAfter('=').toLongOrNull() ?: 0L
                token.startsWith("mode=") -> currentMode = token.substringAfter('=').let { if (it == "none") "" else it }
                token.startsWith("top_app=") -> topApp = token.substringAfter('=').let { if (it == "none") "" else it }
                token.startsWith("manual_seq=") -> manualSeq = token.substringAfter('=').toLongOrNull() ?: 0L
                token.startsWith("applied_manual_seq=") -> appliedManualSeq = token.substringAfter('=').toLongOrNull() ?: 0L
                token == "manual_ok=0" -> manualApplyOk = false
                token.startsWith("manual_tries=") -> manualTries = token.substringAfter('=').toLongOrNull() ?: 0L
            }
        }
        return DaemonStatus(
            running = pid > 0,
            proto = proto,
            buildId = buildId,
            staged = staged,
            caps = caps,
            activeCaps = activeCaps,
            chargeReady = chargeReady,
            chargePaused = chargePaused,
            chargeRecoveryNeeded = chargeRecoveryNeeded,
            curveReady = curveReady,
            schedulerReady = schedulerReady,
            pid = pid,
            appPid = appPid,
            revives = revives,
            keepsAppAlive = keepsAppAlive,
            battery = battCapacity?.let {
                DaemonBattery(
                    capacity = it,
                    currentMilliamps = battMa ?: 0L,
                    temperatureC = (battTempTenths ?: -10) / 10.0,
                    millivolts = battMillivolts ?: 0,
                    charging = battCharging
                )
            },
            currentMode = currentMode,
            topApp = topApp,
            manualSeq = manualSeq,
            appliedManualSeq = appliedManualSeq,
            manualApplyOk = manualApplyOk,
            manualTries = manualTries,
            raw = line
        )
    }

    private fun buildStageRootPowercfgCmd(context: Context): String {
        // 应用不再内置调度脚本：只清理旧版本残留在 bin 目录里的副本，
        // 外部模块的入口脚本由模块自己维护，这里不碰。
        return buildString {
            append("""rm -f "$ROOT_POWERCFG_PATH"""")
            for (name in listOf("powercfg-base.sh", "powercfg-utils.sh")) {
                append(""" "$BIN_DIR/$name"""")
            }
        }
    }

    private fun buildConfigText(context: Context, keepaliveEnabled: Boolean, a11yEnabled: Boolean): String {
        val globalSpf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        val chargeSpf = context.getSharedPreferences(SpfConfig.CHARGE_SPF, Context.MODE_PRIVATE)
        val bpEnabled = chargeSpf.getBoolean(SpfConfig.CHARGE_SPF_BP, false)
        val bpLevel = chargeSpf.getInt(SpfConfig.CHARGE_SPF_BP_LEVEL, SpfConfig.CHARGE_SPF_BP_LEVEL_DEFAULT)
        val qcEnabled = chargeSpf.getBoolean(SpfConfig.CHARGE_SPF_QC_BOOSTER, false)
        val qcLimit = chargeSpf.getInt(SpfConfig.CHARGE_SPF_QC_LIMIT, SpfConfig.CHARGE_SPF_QC_LIMIT_DEFAULT)
        val nightMode = chargeSpf.getBoolean(SpfConfig.CHARGE_SPF_NIGHT_MODE, false)
        val sleepMin = chargeSpf.getInt(SpfConfig.CHARGE_SPF_TIME_SLEEP, SpfConfig.CHARGE_SPF_TIME_SLEEP_DEFAULT)
        val getUpMin = chargeSpf.getInt(SpfConfig.CHARGE_SPF_TIME_GET_UP, SpfConfig.CHARGE_SPF_TIME_GET_UP_DEFAULT)
        val globalValues = globalSpf.all
        val currentUnit = globalValues[SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT] as? Int ?: SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT
        val chargeUnitRevision = globalValues[CHARGE_UNIT_REVISION] as? Long ?: 0L
        val batteryMah = try {
            BatteryCapacity().getBatteryCapacity(context).toInt().takeIf { it in 1000..20000 } ?: 4500
        } catch (_: Exception) {
            4500
        }

        val schedCustomEnabled = ModeSwitcher.getCurrentSource() == ModeSwitcher.SOURCE_SCENE_CUSTOM
        val schedEnabled = globalSpf.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL, SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DEFAULT)
        // 无障碍保活的意愿：用户开着动态调度或跳过广告，才允许 daemon 把被系统关掉的无障碍写回来
        val a11yKeep = (schedEnabled || globalSpf.getBoolean(SpfConfig.GLOBAL_SPF_SKIP_AD, false)) &&
            globalSpf.getBoolean(SpfConfig.GLOBAL_SPF_A11Y_KEEP, true)
        val schedDelay = globalSpf.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DELAY, false)
        val schedDefaultMode = globalSpf.getString(SpfConfig.GLOBAL_SPF_POWERCFG_FIRST_MODE, ModeSwitcher.BALANCE) ?: ModeSwitcher.BALANCE
        val schedSleepMode = globalSpf.getString(SpfConfig.GLOBAL_SPF_POWERCFG_SLEEP_MODE, ModeSwitcher.POWERSAVE) ?: ModeSwitcher.POWERSAVE
        val schedPowercfgPath = if (CpuConfigInstaller().outsideConfigInstalled()) {
            ModeSwitcher.outsideEntryPath()
        } else {
            // 没有外部模块就没有可执行的调度源，交给 daemon 判空
            ""
        }

        return buildString {
            append("keepalive_enabled=").append(if (keepaliveEnabled) "1" else "0").append('\n')
            append("a11y_enabled=").append(if (a11yEnabled) "1" else "0").append('\n')
            append("a11y_keep=").append(if (a11yKeep) "1" else "0").append('\n')
            append("oom_adj=-800\n")
            append("charge_bp_enabled=").append(if (bpEnabled) "1" else "0").append('\n')
            append("charge_bp_level=").append(bpLevel).append('\n')
            append("charge_qc_enabled=").append(if (qcEnabled) "1" else "0").append('\n')
            append("charge_qc_limit_ma=").append(qcLimit).append('\n')
            append("charge_night_mode=").append(if (nightMode) "1" else "0").append('\n')
            append("charge_sleep_min=").append(sleepMin).append('\n')
            append("charge_get_up_min=").append(getUpMin).append('\n')
            append("battery_capacity_mah=").append(batteryMah).append('\n')
            append("curve_enabled=1\n")
            append("current_unit=").append(currentUnit).append('\n')
            append("charge_unit_revision=").append(chargeUnitRevision).append('\n')
            append("sched_switch_delay=").append(if (schedDelay) "1" else "0").append('\n')
            append("sched_enabled=").append(if (schedEnabled) "1" else "0").append('\n')
            append("sched_custom_enabled=").append(if (schedCustomEnabled) "1" else "0").append('\n')
            append("sched_default_mode=").append(schedDefaultMode).append('\n')
            append("sched_sleep_mode=").append(schedSleepMode).append('\n')
            append("sched_powercfg_path=").append(schedPowercfgPath).append('\n')
        }
    }

    private fun buildAppModesText(context: Context): String {
        val powerSpf = context.getSharedPreferences(SpfConfig.POWER_CONFIG_SPF, Context.MODE_PRIVATE)
        val validModes = setOf(
            ModeSwitcher.POWERSAVE,
            ModeSwitcher.BALANCE,
            ModeSwitcher.PERFORMANCE,
            ModeSwitcher.FAST,
            ModeSwitcher.IGONED
        )
        return buildString {
            for ((pkg, value) in powerSpf.all) {
                val mode = value as? String ?: continue
                if (pkg.contains('.') && mode in validModes) {
                    append(pkg).append('\t').append(mode).append('\n')
                }
            }
        }
    }

    private fun shellQuote(text: String): String {
        return "'" + text.replace("'", "'\\''") + "'"
    }
}
