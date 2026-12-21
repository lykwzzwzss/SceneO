package com.omarea.vtools.activities

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.util.Xml
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.omarea.common.shared.MagiskExtend
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile
import com.omarea.common.ui.AppToast
import com.omarea.common.ui.DialogHelper
import com.omarea.common.ui.ProgressBarDialog
import com.omarea.library.device.MiuiThermalAESUtil
import com.omarea.vtools.R
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.nio.charset.Charset
import java.security.MessageDigest

class ActivityMiuiThermal : ActivityBase() {
    private val thermal_config: EditText get() = findViewById(R.id.thermal_config)
    private val thermal_search_bar: LinearLayout get() = findViewById(R.id.thermal_search_bar)
    private val thermal_search_input: EditText get() = findViewById(R.id.thermal_search_input)
    private val thermal_rescue_badge: TextView get() = findViewById(R.id.thermal_rescue_badge)
    private val thermal_file_path: TextView get() = findViewById(R.id.thermal_file_path)
    private val thermal_file_meta: TextView get() = findViewById(R.id.thermal_file_meta)

    private val REQUEST_EXPORT_TXT = 2
    private val REQUEST_IMPORT_TXT = 3

    private var currentFile = ""
    private var encrypted = false
    private var originalLineCount = 0
    private var searchCursor = 0

    companion object {
        private const val PREFS_NAME = "thermal_editor_prefs"
        private const val KEY_RESCUE_PROMPT_SHOWN = "rescue_prompt_shown"
        private const val RESCUE_ASSET_PATH = "module/scene_anti_bootloop.zip"
        private const val RESCUE_MODULE_ID = "scene_anti_bootloop"

        private const val TAG_EXPORT_V1 = "@SCENE_THERMAL_EXPORT_V1"
        private const val TAG_ORIGINAL_PATH = "@ORIGINAL_PATH:"
        private const val TAG_ENCRYPTED = "@ENCRYPTED:"
        private const val TAG_LINE_COUNT = "@LINE_COUNT:"
        private const val TAG_AI_SUMMARY = "@SCENE_AI_SUMMARY"
        private const val TAG_BEGIN = "@SCENE_THERMAL_BEGIN"
        private const val TAG_END = "@SCENE_THERMAL_END"

        private val THERMAL_EXTENSIONS = setOf("conf", "xml", "cfg", "txt")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_miui_thermal)

        setBackArrow()
        onViewCreated()
        checkRescueModuleOnFirstVisit()
    }

    private fun onViewCreated() {
        findViewById<View>(R.id.thermal_disclaimer_bar).setOnClickListener {
            showDisclaimerDialog()
        }
        thermal_rescue_badge.setOnClickListener {
            showRescueModuleDialog(isFirstPrompt = false)
        }
        findViewById<Button>(R.id.btn_thermal_open).setOnClickListener {
            openDir()
        }
        findViewById<Button>(R.id.btn_thermal_export).setOnClickListener {
            exportForAi()
        }
        findViewById<Button>(R.id.btn_thermal_import).setOnClickListener {
            importFromAi()
        }
        findViewById<Button>(R.id.btn_thermal_search).setOnClickListener {
            toggleSearchBar()
        }
        findViewById<Button>(R.id.btn_thermal_save).setOnClickListener {
            showSaveOrApplyDialog()
        }
        findViewById<Button>(R.id.btn_search_next).setOnClickListener {
            findNextMatch()
        }
        thermal_search_input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                findNextMatch()
                true
            } else {
                false
            }
        }
        updateRescueBadgeAsync()
        updateFileInfoHeader()
    }

    private fun shellLiteral(value: String): String {
        return "'" + value.replace("'", "'\"'\"'") + "'"
    }

    private fun updateFileInfoHeader() {
        if (currentFile.isEmpty()) {
            thermal_file_path.text = "未打开温控文件"
            thermal_file_meta.text = "点击底部「打开温控」选择文件，再进行编辑或 AI 导出/导入"
        } else {
            thermal_file_path.text = currentFile
            val lineCount = normalizedEditorContent().let { if (it.isEmpty()) 0 else it.lines().size }
            val encTag = if (encrypted) "MIUI AES 加密" else "UTF-8 明文"
            val modeTag = if (isReadOnlyPartitionPath(currentFile)) "Systemless 覆盖" else "直接写入"
            thermal_file_meta.text = "$encTag  ·  $lineCount 行  ·  $modeTag"
        }
    }

    override fun onResume() {
        super.onResume()
        title = if (currentFile.isNotEmpty()) File(currentFile).name else getString(R.string.menu_miui_thermal)
        updateRescueBadgeAsync()
        updateFileInfoHeader()
    }

    private fun isRescueModuleInstalled(): Boolean {
        return RootFile.fileExists("/data/adb/modules/$RESCUE_MODULE_ID/module.prop") ||
                RootFile.fileExists("/data/adb/modules_update/$RESCUE_MODULE_ID/module.prop")
    }

    private fun updateRescueBadgeAsync() {
        Thread {
            val installed = isRescueModuleInstalled()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    thermal_rescue_badge.text = if (installed) "救砖已安装" else "安装救砖"
                }
            }
        }.start()
    }

    private fun checkRescueModuleOnFirstVisit() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_RESCUE_PROMPT_SHOWN, false)) {
            prefs.edit().putBoolean(KEY_RESCUE_PROMPT_SHOWN, true).apply()
            Thread {
                val installed = isRescueModuleInstalled()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && !installed) {
                        showRescueModuleDialog(isFirstPrompt = true)
                    }
                }
            }.start()
        }
    }

    private fun showRescueModuleDialog(isFirstPrompt: Boolean) {
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在检查救砖模块状态...")
        Thread {
            val installed = isRescueModuleInstalled()
            runOnUiThread {
                progress.hideDialog()
                if (isFinishing || isDestroyed) return@runOnUiThread

                val statusText = if (installed) {
                    "当前状态：已检测到「Scene 救砖保护模块」。"
                } else {
                    "当前状态：尚未安装「Scene 救砖保护模块」。"
                }
                val titleText = if (isFirstPrompt) "建议先安装内置救砖模块" else "Scene 救砖保护模块"
                val message = """
                    $statusText

                    修改温控配置属于高风险操作，可能导致设备过热、异常掉频或无法开机（卡米/变砖）。推荐安装内置救砖模块：连续 3 次开机失败或开机超时 240 秒时，将自动禁用第三方模块并重启恢复。

                    【免责声明】即使已安装救砖模块，也无法保证在所有系统版本、内核或硬件环境下 100% 恢复。请务必提前做好重要数据备份，一切修改风险与后果由使用者自行承担。
                """.trimIndent()

                val positiveText = if (installed) "重新安装" else "一键安装救砖模块"
                DialogHelper.confirm(
                        this,
                        titleText,
                        message,
                        DialogHelper.DialogButton(positiveText, onClick = {
                            installBundledRescueModule()
                        }),
                        DialogHelper.DialogButton("暂不安装")
                )
            }
        }.start()
    }

    private fun installBundledRescueModule() {
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在释放并安装救砖模块...")
        Thread {
            val tempZip = File(filesDir, "scene_anti_bootloop.zip")
            var copied = false
            try {
                assets.open(RESCUE_ASSET_PATH).use { input ->
                    tempZip.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                copied = tempZip.exists() && tempZip.length() > 0
            } catch (_: Exception) {
                copied = false
            }

            if (!copied) {
                runOnUiThread {
                    progress.hideDialog()
                    AppToast.show(this, "释放内置救砖模块失败！", Toast.LENGTH_LONG)
                }
                return@Thread
            }

            val zipQuoted = shellLiteral(tempZip.absolutePath)
            val cmd = """
                if command -v magisk >/dev/null 2>&1; then
                    magisk --install-module $zipQuoted && echo "INSTALL_OK"
                elif [ -x /data/adb/magisk/magisk64 ]; then
                    /data/adb/magisk/magisk64 --install-module $zipQuoted && echo "INSTALL_OK"
                elif [ -x /data/adb/magisk/magisk32 ]; then
                    /data/adb/magisk/magisk32 --install-module $zipQuoted && echo "INSTALL_OK"
                elif command -v ksud >/dev/null 2>&1; then
                    ksud module install $zipQuoted && echo "INSTALL_OK"
                elif [ -x /data/adb/ksud ]; then
                    /data/adb/ksud module install $zipQuoted && echo "INSTALL_OK"
                elif command -v apd >/dev/null 2>&1; then
                    apd module install $zipQuoted && echo "INSTALL_OK"
                elif [ -x /data/adb/apd ]; then
                    /data/adb/apd module install $zipQuoted && echo "INSTALL_OK"
                else
                    echo "NO_CLI"
                fi
            """.trimIndent()
            val out = KeepShellPublic.doCmdSync(cmd).trim()
            tempZip.delete()

            runOnUiThread {
                progress.hideDialog()
                updateRescueBadgeAsync()
                when {
                    out.contains("INSTALL_OK") -> {
                        DialogHelper.helpInfo(
                                this,
                                "安装成功",
                                "救砖模块已安装，重启手机后正式生效。\n\n提醒：修改温控依然存在风险，请谨慎操作。"
                        )
                    }
                    out.contains("NO_CLI") -> {
                        exportRescueZipToDownload()
                    }
                    else -> {
                        AppToast.show(this, "模块安装未成功，请确认已授予 Root 权限，或手动刷入。", Toast.LENGTH_LONG)
                    }
                }
            }
        }.start()
    }

    private fun exportRescueZipToDownload() {
        val outFile = File("/sdcard/Download/scene_anti_bootloop.zip")
        try {
            assets.open(RESCUE_ASSET_PATH).use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            DialogHelper.helpInfo(
                    this,
                    "需手动刷入",
                    "未检测到受支持的命令行安装器，已将救砖模块保存至：\n${outFile.absolutePath}\n\n请在 Magisk / KernelSU / APatch 管理器中选择该压缩包刷入。"
            )
        } catch (ex: Exception) {
            AppToast.show(this, "导出救砖模块失败：${ex.message}", Toast.LENGTH_LONG)
        }
    }

    private fun showDisclaimerDialog() {
        DialogHelper.helpInfo(
                this,
                "温控编辑说明与免责声明",
                getString(R.string.miui_thermal_desc)
        )
    }

    private fun isAllowedThermalFileName(name: String): Boolean {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        return ext in THERMAL_EXTENSIONS || lower.contains("thermal")
    }

    private fun openDir() {
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在扫描可用温控目录...")
        Thread {
            val allOptions = applicationContext.resources.getStringArray(R.array.start_dir_options)
            val available = allOptions.filter { dir ->
                dir == "/sdcard" || RootFile.dirExists(dir)
            }.ifEmpty { listOf("/sdcard") }.toTypedArray()

            runOnUiThread {
                progress.hideDialog()
                if (isFinishing || isDestroyed) return@runOnUiThread

                var currentIndex = 0
                DialogHelper.animDialog(
                        AlertDialog.Builder(this)
                                .setTitle("选择温控配置目录")
                                .setSingleChoiceItems(available, currentIndex) { _, index ->
                                    currentIndex = index
                                }.setPositiveButton("列出温控文件") { _, _ ->
                                    if (currentIndex >= 0 && currentIndex < available.size) {
                                        openRootFilePicker(available[currentIndex])
                                    }
                                }.setNegativeButton("取消", null)
                )
            }
        }.start()
    }

    private fun openRootFilePicker(dir: String) {
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在读取目录：$dir")
        Thread {
            val dirQuoted = shellLiteral(dir)
            val rawList = KeepShellPublic.doCmdSync(
                    "ls -1p $dirQuoted 2>/dev/null"
            )
            val entries = rawList.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.endsWith("/") && isAllowedThermalFileName(it) }
                    .sortedWith(compareByDescending<String> { it.lowercase().contains("thermal") }.thenBy { it })

            runOnUiThread {
                progress.hideDialog()
                if (isFinishing || isDestroyed) return@runOnUiThread

                if (entries.isEmpty()) {
                    AppToast.show(this, "目录 $dir 下未找到温控配置文件（.conf/.xml/.cfg/.txt）", Toast.LENGTH_LONG)
                    return@runOnUiThread
                }

                val displayItems = entries.toTypedArray()
                var selectedIdx = 0
                DialogHelper.animDialog(
                        AlertDialog.Builder(this)
                                .setTitle("选择文件 ($dir)")
                                .setSingleChoiceItems(displayItems, selectedIdx) { _, index ->
                                    selectedIdx = index
                                }
                                .setPositiveButton("打开") { _, _ ->
                                    if (selectedIdx in entries.indices) {
                                        val fullPath = dir.trimEnd('/') + "/" + entries[selectedIdx]
                                        loadThermalFile(fullPath)
                                    }
                                }
                                .setNegativeButton("取消", null)
                )
            }
        }.start()
    }

    @SuppressLint("RestrictedApi")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_EXPORT_TXT && resultCode == Activity.RESULT_OK && data?.data != null) {
            writeExportTxtToUri(data.data!!)
        } else if (requestCode == REQUEST_IMPORT_TXT && resultCode == Activity.RESULT_OK && data?.data != null) {
            readAndValidateImportedTxt(data.data!!)
        }
    }

    private fun readFileBytesWithRoot(path: String): ByteArray? {
        val direct = File(path)
        if (direct.exists() && direct.canRead()) {
            return try {
                direct.readBytes()
            } catch (_: Exception) {
                null
            }
        }
        val tmp = File(filesDir, "thermal_read_tmp.bin")
        val cmd = "cp -f ${shellLiteral(path)} ${shellLiteral(tmp.absolutePath)} && chmod 644 ${shellLiteral(tmp.absolutePath)} && echo READ_OK"
        val res = KeepShellPublic.doCmdSync(cmd).trim()
        return try {
            if (res.contains("READ_OK") && tmp.exists() && tmp.canRead()) tmp.readBytes() else null
        } finally {
            tmp.delete()
        }
    }

    private fun looksLikeReadableText(text: String): Boolean {
        if (text.isEmpty()) return false
        var controlCount = 0
        val sampleLen = minOf(text.length, 512)
        for (i in 0 until sampleLen) {
            val ch = text[i]
            if (ch == '\uFFFD' || (ch.code < 32 && ch != '\n' && ch != '\r' && ch != '\t')) {
                controlCount++
            }
        }
        return controlCount * 20 <= sampleLen
    }

    private fun loadThermalFile(path: String) {
        if (!isAllowedThermalFileName(File(path).name)) {
            AppToast.show(this, "不支持的文件类型，请选择温控配置文件", Toast.LENGTH_LONG)
            return
        }
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在读取并解析配置...")
        Thread {
            val bytes = readFileBytesWithRoot(path)
            if (bytes == null) {
                runOnUiThread {
                    progress.hideDialog()
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    AppToast.show(this, "无法读取文件，请检查 Root 权限！", Toast.LENGTH_LONG)
                }
                return@Thread
            }

            var decryptedText: String? = null
            var isEnc = false
            try {
                val out = MiuiThermalAESUtil.decrypt(bytes)
                val candidate = String(out, Charset.forName("UTF-8"))
                if (looksLikeReadableText(candidate)) {
                    decryptedText = candidate
                    isEnc = true
                }
            } catch (_: Exception) {
            }

            val rawText = String(bytes, Charset.forName("UTF-8"))
            if (decryptedText == null && !looksLikeReadableText(rawText)) {
                runOnUiThread {
                    progress.hideDialog()
                    DialogHelper.helpInfo(
                            this,
                            "无法识别的文件格式",
                            "文件「${File(path).name}」解密失败，且不是可读的 UTF-8 文本配置。为避免写入乱码导致系统异常，已拒绝以明文打开。"
                    )
                }
                return@Thread
            }

            val finalText = (decryptedText ?: rawText)
                    .replace("\r\n", "\n")
                    .trim()
            val backupSaved = ensureOriginalBackup(path, bytes)

            runOnUiThread {
                progress.hideDialog()
                if (isFinishing || isDestroyed) return@runOnUiThread

                currentFile = path
                title = File(path).name
                encrypted = isEnc
                thermal_config.setText(finalText)
                originalLineCount = if (finalText.isEmpty()) 0 else finalText.lines().size
                updateFileInfoHeader()
                if (!backupSaved) {
                    AppToast.show(this, "警告：初始备份写入失败，请手动做好备份", Toast.LENGTH_LONG)
                }
            }
        }.start()
    }

    private fun getBackupFile(targetPath: String): File {
        val backupDir = File(filesDir, "thermal_backup")
        if (!backupDir.exists()) backupDir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
                .digest(targetPath.toByteArray(Charset.forName("UTF-8")))
                .take(8)
                .joinToString("") { "%02x".format(it) }
        val safeBase = File(targetPath).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(backupDir, "${digest}_${safeBase}.orig")
    }

    private fun ensureOriginalBackup(targetPath: String, rawBytes: ByteArray): Boolean {
        val backup = getBackupFile(targetPath)
        if (backup.exists() && backup.length() > 0) return true
        // 先写同目录临时文件并 fsync，校验长度后再改名：避免写到一半断电/磁盘满留下
        // 长度大于 0 的残缺备份被后续打开当成「已备份」。
        return try {
            val tmp = writePrivateTemp(backup.name + ".tmp", rawBytes)
            val ok = tmp.length() == rawBytes.size.toLong()
            if (ok && !tmp.renameTo(backup)) {
                backup.delete()
                if (!tmp.renameTo(backup)) {
                    tmp.delete()
                    return false
                }
            }
            ok && backup.exists() && backup.length() == rawBytes.size.toLong()
        } catch (_: Exception) {
            false
        }
    }

    /** 将内容写入应用私有目录下的临时文件并 fsync，返回该文件；调用方负责删除。失败时清理残留并抛出。 */
    private fun writePrivateTemp(prefix: String, content: ByteArray): File {
        val tmp = File.createTempFile(prefix, ".conf", filesDir)
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(content)
                out.flush()
                out.fd.sync()
            }
        } catch (ex: Exception) {
            tmp.delete()
            throw ex
        }
        return tmp
    }

    private fun restoreBackup() {
        if (currentFile.isEmpty()) {
            AppToast.show(this, "请先打开一个温控文件", Toast.LENGTH_SHORT)
            return
        }
        val backup = getBackupFile(currentFile)
        if (!backup.exists()) {
            AppToast.show(this, "未找到该文件的初始备份", Toast.LENGTH_SHORT)
            return
        }
        val fileName = File(currentFile).name
        val hotPath = "/data/vendor/thermal/config/$fileName"
        DialogHelper.confirm(
                this,
                "恢复初始备份",
                "将恢复「$fileName」到初始备份内容，并同时清理可能存在的 Systemless 覆盖与热配置副本（$hotPath），是否继续？",
                DialogHelper.DialogButton("完整恢复", onClick = {
                    val progress = ProgressBarDialog(this)
                    progress.showDialog("正在恢复备份并清理覆盖副本...")
                    Thread {
                        val bytes = try {
                            backup.readBytes()
                        } catch (_: Exception) {
                            null
                        }
                        if (bytes == null) {
                            runOnUiThread {
                                progress.hideDialog()
                                AppToast.show(this, "读取备份文件失败", Toast.LENGTH_LONG)
                            }
                            return@Thread
                        }

                        var restored: String? = null
                        var isEnc = false
                        try {
                            val out = MiuiThermalAESUtil.decrypt(bytes)
                            val candidate = String(out, Charset.forName("UTF-8"))
                            if (looksLikeReadableText(candidate)) {
                                restored = candidate
                                isEnc = true
                            }
                        } catch (_: Exception) {
                        }

                        var restoreOk = true
                        if (isReadOnlyPartitionPath(currentFile)) {
                            MagiskExtend.cancelReplace(currentFile)
                        } else {
                            val tmp = File(filesDir, "thermal_restore_tmp.bin")
                            tmp.writeBytes(bytes)
                            val targetTmp = "$currentFile.scene_tmp"
                            val cmdRes = KeepShellPublic.doCmdSync(
                                    "cp -f ${shellLiteral(tmp.absolutePath)} ${shellLiteral(targetTmp)} && chmod 644 ${shellLiteral(targetTmp)} && mv -f ${shellLiteral(targetTmp)} ${shellLiteral(currentFile)} && echo OK"
                            )
                            tmp.delete()
                            restoreOk = cmdRes.trim().endsWith("OK")
                        }

                        val sameAsHot = try {
                            File(currentFile).canonicalPath == File(hotPath).canonicalPath
                        } catch (_: Exception) {
                            currentFile == hotPath
                        }
                        if (restoreOk && !sameAsHot && RootFile.fileExists(hotPath)) {
                            val rmRes = KeepShellPublic.doCmdSync("rm -f ${shellLiteral(hotPath)} && echo OK")
                            restoreOk = rmRes.trim().endsWith("OK")
                        }

                        val text = (restored ?: String(bytes, Charset.forName("UTF-8"))).replace("\r\n", "\n").trim()
                        runOnUiThread {
                            progress.hideDialog()
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (!restoreOk) {
                                AppToast.show(this, "恢复备份失败", Toast.LENGTH_LONG)
                                return@runOnUiThread
                            }
                            encrypted = isEnc
                            thermal_config.setText(text)
                            updateFileInfoHeader()
                            AppToast.show(this, "已恢复初始备份并清理覆盖副本（系统分区覆盖需重启生效）", Toast.LENGTH_LONG)
                        }
                    }.start()
                }),
                DialogHelper.DialogButton("取消")
        )
    }

    private fun isReadOnlyPartitionPath(path: String): Boolean {
        return path.startsWith("/system/") ||
                path.startsWith("/vendor/") ||
                path.startsWith("/product/") ||
                path.startsWith("/odm/") ||
                path.startsWith("/system_ext/") ||
                path.startsWith("/my_product/")
    }

    private fun normalizedEditorContent(): String {
        return thermal_config.text.toString()
                .trim()
                .replace("\r\n", "\n")
                .replace("\r\t", "\t")
    }

    /**
     * 校验温控配置格式，返回 null 表示通过，否则返回具体错误说明。
     */
    private fun validateConfigContent(content: String, targetPath: String): String? {
        if (content.isBlank()) {
            return "配置内容为空"
        }
        if (content.any { it.code < 32 && it != '\n' && it != '\r' && it != '\t' }) {
            return "配置中包含非法控制字符，可能存在解码损坏"
        }
        val lines = content.lines()
        if (lines.any { val t = it.trim(); t == "..." || t.contains("...省略") || t.contains("省略...") }) {
            return "检测到省略占位符（...），内容疑似不完整"
        }
        if (targetPath.endsWith(".xml", ignoreCase = true)) {
            try {
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(StringReader(content))
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    event = parser.next()
                }
            } catch (ex: Exception) {
                return "XML 语法校验失败：${ex.message}"
            }
        } else if (targetPath.endsWith(".conf", ignoreCase = true)) {
            val hasValidEntry = lines.any { raw ->
                val t = raw.trim()
                t.isNotEmpty() && !t.startsWith("#") && (
                        (t.startsWith("[") && t.endsWith("]")) ||
                                t.contains("=") ||
                                t.contains(":") ||
                                t.contains(" ") ||
                                t.contains("\t")
                        )
            }
            if (!hasValidEntry) {
                return "未检测到有效的 .conf 配置节段或键值行"
            }
        }
        return null
    }

    private fun checkSystemlessMountCapability(): String? {
        val modPath = MagiskExtend.MAGISK_PATH.trimEnd('/')
        if (RootFile.fileExists("$modPath/skip_mount")) {
            return "scene_systemless 存在 skip_mount 标记，模块挂载已被跳过"
        }
        val ksuWithoutMeta = KeepShellPublic.doCmdSync(
                "if (command -v ksud >/dev/null 2>&1 || [ -x /data/adb/ksud ]) && [ ! -d /data/adb/metamodule ]; then echo NO_META; fi"
        ).trim()
        if (ksuWithoutMeta == "NO_META") {
            return "检测到 KernelSU 但缺少 metamodule 挂载支持，Systemless 文件覆盖可能不会在重启后挂载"
        }
        return null
    }

    private fun saveConfig() {
        if (currentFile.isEmpty()) {
            AppToast.show(this, "请先打开温控文件", Toast.LENGTH_SHORT)
            return
        }
        val currentContent = normalizedEditorContent()
        val validationError = validateConfigContent(currentContent, currentFile)
        if (validationError != null) {
            DialogHelper.helpInfo(this, "配置校验未通过", "已阻止保存：\n$validationError")
            return
        }

        val targetPath = currentFile
        val isEnc = encrypted
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在保存温控配置...")

        Thread {
            // 准备阶段（AES、磁盘写入）失败时不能静默杀死线程进程，也不能让进度框永久停留。
            val prepared = try {
                val bytes = currentContent.toByteArray(Charset.forName("UTF-8"))
                val data = if (isEnc) MiuiThermalAESUtil.encrypt(bytes) else bytes
                // 每次保存用独立临时文件，避免快速连点/并发保存互相覆盖同一份待写内容。
                Pair(writePrivateTemp("thermal-save-", data), data)
            } catch (ex: Exception) {
                android.util.Log.e("ActivityMiuiThermal", "prepare save failed", ex)
                runOnUiThread {
                    progress.hideDialog()
                    if (!isFinishing && !isDestroyed) {
                        AppToast.show(this, "保存失败：${ex.message ?: ex.javaClass.simpleName}", Toast.LENGTH_LONG)
                    }
                }
                return@Thread
            }
            val tempFile = prepared.first
            val data = prepared.second

            if (isReadOnlyPartitionPath(targetPath)) {
                if (MagiskExtend.magiskSupported()) {
                    if (!MagiskExtend.moduleInstalled()) {
                        tempFile.delete()
                        runOnUiThread {
                            progress.hideDialog()
                            DialogHelper.confirm(
                                    this,
                                    "需要安装或启用 Systemless 模块",
                                    "当前文件位于只读系统分区（$targetPath），且 scene_systemless 模块未安装或已被禁用。\n\n是否安装/启用 Scene Systemless 模块以覆盖该文件？",
                                    DialogHelper.DialogButton("安装并继续", onClick = {
                                        MagiskExtend.magiskModuleInstall(this)
                                        if (MagiskExtend.moduleInstalled()) {
                                            saveConfig()
                                        } else {
                                            AppToast.show(this, "Systemless 模块安装失败或仍处于禁用状态", Toast.LENGTH_LONG)
                                        }
                                    }),
                                    DialogHelper.DialogButton("取消")
                            )
                        }
                        return@Thread
                    }

                    val mountWarning = checkSystemlessMountCapability()
                    if (mountWarning != null) {
                        tempFile.delete()
                        runOnUiThread {
                            progress.hideDialog()
                            DialogHelper.helpInfo(this, "Systemless 挂载受限", "已取消保存：\n$mountWarning")
                        }
                        return@Thread
                    }

                    val ok = MagiskExtend.replaceSystemFile(targetPath, tempFile.absolutePath)
                    val replaceTarget = MagiskExtend.getMagiskReplaceFilePath(targetPath)
                    val readBack = if (ok) readFileBytesWithRoot(replaceTarget) else null
                    val verified = ok && readBack != null && readBack.contentEquals(data)
                    tempFile.delete()

                    runOnUiThread {
                        progress.hideDialog()
                        if (verified) {
                            AppToast.show(this, "已写入 Systemless 模块目录并校验一致（重启后生效）", Toast.LENGTH_LONG)
                        } else {
                            AppToast.show(this, "Systemless 写入或回读校验失败，请检查 Root 权限与模块状态", Toast.LENGTH_LONG)
                        }
                    }
                    return@Thread
                }

                val targetTmp = "$targetPath.scene_tmp"
                val result = KeepShellPublic.doCmdSync(
                        "busybox mount -o rw,remount / 2>/dev/null\n" +
                                "mount -o rw,remount /system 2>/dev/null\n" +
                                "mount -o rw,remount /vendor 2>/dev/null\n" +
                                "cp -f ${shellLiteral(tempFile.absolutePath)} ${shellLiteral(targetTmp)} && " +
                                "chmod 644 ${shellLiteral(targetTmp)} && " +
                                "mv -f ${shellLiteral(targetTmp)} ${shellLiteral(targetPath)} && " +
                                "cmp -s ${shellLiteral(tempFile.absolutePath)} ${shellLiteral(targetPath)} && echo SAVE_OK"
                ).trim()
                tempFile.delete()
                runOnUiThread {
                    progress.hideDialog()
                    if (result.contains("SAVE_OK")) {
                        AppToast.show(this, "保存成功（若重启被还原请改用 Magisk/KernelSU Systemless）", Toast.LENGTH_LONG)
                    } else {
                        AppToast.show(this, "保存失败：系统分区只读，建议安装 Magisk/KernelSU/APatch", Toast.LENGTH_LONG)
                    }
                }
            } else {
                val targetTmp = "$targetPath.scene_tmp"
                val result = KeepShellPublic.doCmdSync(
                        "cp -f ${shellLiteral(tempFile.absolutePath)} ${shellLiteral(targetTmp)} && " +
                                "chmod 644 ${shellLiteral(targetTmp)} && " +
                                "mv -f ${shellLiteral(targetTmp)} ${shellLiteral(targetPath)} && " +
                                "cmp -s ${shellLiteral(tempFile.absolutePath)} ${shellLiteral(targetPath)} && echo SAVE_OK"
                ).trim()
                tempFile.delete()
                runOnUiThread {
                    progress.hideDialog()
                    if (result.contains("SAVE_OK")) {
                        AppToast.show(this, "保存成功并已校验一致~", Toast.LENGTH_LONG)
                    } else {
                        AppToast.show(this, "保存失败，请检查 Root 权限与目标目录状态！", Toast.LENGTH_LONG)
                    }
                }
            }
        }.start()
    }

    private fun readDecryptSnapshot(): String {
        return KeepShellPublic.doCmdSync(
                "if [ -f /data/vendor/thermal/decrypt.txt ]; then stat -c '%Y:%s' /data/vendor/thermal/decrypt.txt 2>/dev/null; md5sum /data/vendor/thermal/decrypt.txt 2>/dev/null; fi"
        ).trim()
    }

    private fun applyThermal(saveToo: Boolean) {
        if (currentFile.isEmpty()) {
            AppToast.show(this, "请先打开温控文件", Toast.LENGTH_SHORT)
            return
        }
        val currentContent = normalizedEditorContent()
        val validationError = validateConfigContent(currentContent, currentFile)
        if (validationError != null) {
            DialogHelper.helpInfo(this, "配置校验未通过", "已阻止热应用：\n$validationError")
            return
        }

        val targetPath = currentFile
        val isEnc = encrypted
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在热应用温控配置...")

        Thread {
            if (!RootFile.dirExists("/data/vendor/thermal/config")) {
                runOnUiThread {
                    progress.hideDialog()
                    AppToast.show(this, "当前系统不存在 /data/vendor/thermal/config，无法热应用", Toast.LENGTH_LONG)
                }
                return@Thread
            }

            val daemonAlive = KeepShellPublic.doCmdSync(
                    "if pidof mi_thermald >/dev/null 2>&1 || pgrep -f 'mi_thermald|thermal-engine' >/dev/null 2>&1; then echo ALIVE; fi"
            ).trim()
            if (daemonAlive != "ALIVE") {
                runOnUiThread {
                    progress.hideDialog()
                    AppToast.show(this, "未检测到运行中的 mi_thermald / thermal-engine 守护进程，已取消热应用", Toast.LENGTH_LONG)
                }
                return@Thread
            }

            val beforeSnapshot = readDecryptSnapshot()
            val tempFile = try {
                val bytes = currentContent.toByteArray(Charset.forName("UTF-8"))
                val data = if (isEnc) MiuiThermalAESUtil.encrypt(bytes) else bytes
                writePrivateTemp("thermal-apply-", data)
            } catch (ex: Exception) {
                android.util.Log.e("ActivityMiuiThermal", "prepare apply failed", ex)
                runOnUiThread {
                    progress.hideDialog()
                    if (!isFinishing && !isDestroyed) {
                        AppToast.show(this, "热应用失败：${ex.message ?: ex.javaClass.simpleName}", Toast.LENGTH_LONG)
                    }
                }
                return@Thread
            }

            val fileName = File(targetPath).name
            val outPath = "/data/vendor/thermal/config/$fileName"
            val outTmp = "$outPath.scene_tmp"
            val result = KeepShellPublic.doCmdSync(
                    "cp -f ${shellLiteral(tempFile.absolutePath)} ${shellLiteral(outTmp)} && " +
                            "chmod 664 ${shellLiteral(outTmp)} && " +
                            "mv -f ${shellLiteral(outTmp)} ${shellLiteral(outPath)} && " +
                            "cmp -s ${shellLiteral(tempFile.absolutePath)} ${shellLiteral(outPath)} && echo APPLY_OK"
            ).trim()
            tempFile.delete()

            if (!result.contains("APPLY_OK")) {
                runOnUiThread {
                    progress.hideDialog()
                    AppToast.show(this, "热配置写入或校验失败，已终止操作（未执行持久保存）！", Toast.LENGTH_LONG)
                }
                return@Thread
            }

            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
            }
            val afterSnapshot = readDecryptSnapshot()
            val decryptBytes = readFileBytesWithRoot("/data/vendor/thermal/decrypt.txt")
            val decryptContent = decryptBytes?.let { String(it, Charset.forName("UTF-8")).replace("\r\n", "\n").trim() } ?: ""

            val confirmedByDaemon = afterSnapshot.isNotEmpty() &&
                    afterSnapshot != beforeSnapshot &&
                    decryptContent == currentContent

            runOnUiThread {
                progress.hideDialog()
                if (confirmedByDaemon) {
                    AppToast.show(this, "热应用已生效（守护进程已刷新 decrypt.txt）", Toast.LENGTH_LONG)
                } else {
                    AppToast.show(this, "已写入 $outPath，但未检测到守护进程刷新 decrypt.txt，无法确认是否已生效", Toast.LENGTH_LONG)
                }
                if (saveToo) {
                    saveConfig()
                }
            }
        }.start()
    }

    private fun showSaveOrApplyDialog() {
        if (currentFile.isEmpty()) {
            AppToast.show(this, "请先打开一个温控文件", Toast.LENGTH_SHORT)
            return
        }
        val progress = ProgressBarDialog(this)
        progress.showDialog("正在检查热配置目录...")
        Thread {
            val hasHotDir = RootFile.dirExists("/data/vendor/thermal/config")
            runOnUiThread {
                progress.hideDialog()
                if (isFinishing || isDestroyed) return@runOnUiThread

                if (hasHotDir) {
                    val view = layoutInflater.inflate(R.layout.dialog_apply_thermal, null)
                    val dialog = DialogHelper.customDialog(this, view)
                    view.findViewById<View>(R.id.btn_cancel).setOnClickListener { dialog.dismiss() }
                    view.findViewById<View>(R.id.btn_applay).setOnClickListener {
                        val saveToo = view.findViewById<CompoundButton>(R.id.save_thermal).isChecked
                        dialog.dismiss()
                        applyThermal(saveToo)
                    }
                } else {
                    DialogHelper.confirm(
                            this,
                            "保存修改",
                            "将保存修改至「${File(currentFile).name}」（系统分区将优先使用 Systemless 覆盖）。\n\n确认继续？",
                            DialogHelper.DialogButton("保存", onClick = { saveConfig() }),
                            DialogHelper.DialogButton("取消")
                    )
                }
            }
        }.start()
    }

    private fun exportForAi() {
        val content = normalizedEditorContent()
        if (currentFile.isEmpty() || content.isEmpty()) {
            AppToast.show(this, "请先打开需要导出的温控文件", Toast.LENGTH_SHORT)
            return
        }
        val baseName = File(currentFile).nameWithoutExtension.ifEmpty { "thermal" }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "Scene_Thermal_${baseName}.txt")
        }
        startActivityForResult(intent, REQUEST_EXPORT_TXT)
    }

    private fun writeExportTxtToUri(uri: android.net.Uri) {
        val content = normalizedEditorContent()
        val lineCount = content.lines().size
        val exportText = buildString {
            appendLine("# ==========================================")
            appendLine("# $TAG_EXPORT_V1")
            appendLine("# $TAG_ORIGINAL_PATH $currentFile")
            appendLine("# $TAG_ENCRYPTED $encrypted")
            appendLine("# $TAG_LINE_COUNT $lineCount")
            appendLine("#")
            appendLine("# 【给 AI 的重写规则（请严格遵守）】")
            appendLine("# 1. 请仅修改温度阈值、降频档位、电流/亮度限制等数值参数；")
            appendLine("# 2. 严禁删除或重命名原有传感器名称、节流动作字段、节段结构，严禁截断或省略配置（不要写 \"...省略...\"）；")
            appendLine("# 3. 输出必须保持纯文本配置，保留下方的 $TAG_BEGIN 与 $TAG_END 标记；")
            appendLine("# 4. 不要在 BEGIN 和 END 之间添加 Markdown 代码块标记（```）或中文注释；")
            appendLine("# 5. 可在 $TAG_AI_SUMMARY 与 $TAG_BEGIN 之间用简短几行说明你修改了哪些项。")
            appendLine("# ==========================================")
            appendLine()
            appendLine(TAG_AI_SUMMARY)
            appendLine("（AI 可在此简述改动点，导入时将展示给用户确认）")
            appendLine()
            appendLine(TAG_BEGIN)
            appendLine(content)
            appendLine(TAG_END)
        }

        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(exportText.toByteArray(Charset.forName("UTF-8")))
            }
            AppToast.show(this, "已导出 .txt，可直接发给 AI 按规则修改后导入", Toast.LENGTH_LONG)
        } catch (ex: Exception) {
            AppToast.show(this, "导出失败：${ex.message}", Toast.LENGTH_LONG)
        }
    }

    private fun importFromAi() {
        if (currentFile.isEmpty()) {
            AppToast.show(this, "请先打开目标温控文件，再导入 AI 配置", Toast.LENGTH_LONG)
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "text/*"))
        }
        startActivityForResult(intent, REQUEST_IMPORT_TXT)
    }

    private fun readAndValidateImportedTxt(uri: android.net.Uri) {
        val raw = try {
            contentResolver.openInputStream(uri)?.use { input ->
                String(input.readBytes(), Charset.forName("UTF-8"))
            } ?: ""
        } catch (ex: Exception) {
            AppToast.show(this, "读取 .txt 失败：${ex.message}", Toast.LENGTH_LONG)
            return
        }

        val normalized = raw.replace("\r\n", "\n")
        val lines = normalized.lines()

        var metaPath = ""
        var metaEncrypted: Boolean? = null
        var metaLineCount = 0

        for (line in lines.take(30)) {
            val trimmed = line.trim().removePrefix("#").trim()
            when {
                trimmed.startsWith(TAG_ORIGINAL_PATH) ->
                    metaPath = trimmed.removePrefix(TAG_ORIGINAL_PATH).trim()
                trimmed.startsWith(TAG_ENCRYPTED) ->
                    metaEncrypted = trimmed.removePrefix(TAG_ENCRYPTED).trim().toBooleanStrictOrNull()
                trimmed.startsWith(TAG_LINE_COUNT) ->
                    metaLineCount = trimmed.removePrefix(TAG_LINE_COUNT).trim().toIntOrNull() ?: 0
            }
        }

        val summaryIdx = lines.indexOfFirst { it.trim() == TAG_AI_SUMMARY }
        val beginIdx = lines.indexOfFirst { it.trim() == TAG_BEGIN }
        val endIdx = lines.indexOfLast { it.trim() == TAG_END }

        if (beginIdx == -1 || endIdx <= beginIdx) {
            AppToast.show(this, "导入失败：未找到 $TAG_BEGIN / $TAG_END 标记，请让 AI 严格按导出格式输出！", Toast.LENGTH_LONG)
            return
        }

        val summaryText = if (summaryIdx != -1 && summaryIdx < beginIdx) {
            lines.subList(summaryIdx + 1, beginIdx)
                    .joinToString("\n")
                    .trim()
                    .takeIf { it.isNotEmpty() && !it.startsWith("（AI 可在此") }
                    ?: "未填写改动摘要"
        } else {
            "未填写改动摘要"
        }

        val extractedLines = lines.subList(beginIdx + 1, endIdx).toMutableList()
        while (extractedLines.isNotEmpty() && extractedLines.first().trim().startsWith("```")) {
            extractedLines.removeAt(0)
        }
        while (extractedLines.isNotEmpty() && extractedLines.last().trim().startsWith("```")) {
            extractedLines.removeAt(extractedLines.lastIndex)
        }

        val importedContent = extractedLines.joinToString("\n").trim()
        val formatError = validateConfigContent(importedContent, currentFile)
        if (formatError != null) {
            DialogHelper.helpInfo(this, "导入校验失败", "已拒绝导入：\n$formatError")
            return
        }

        val newLines = importedContent.lines()
        val warnings = mutableListOf<String>()

        if (metaPath.isNotEmpty() && metaPath != currentFile) {
            warnings.add("导入文档记录的原路径为「$metaPath」，与当前打开的「$currentFile」不一致；本次不会更改写入目标。")
        }
        if (metaEncrypted != null && metaEncrypted != encrypted) {
            warnings.add("导入文档记录的加密标志为 $metaEncrypted，与当前文件（$encrypted）不一致；本次将保持当前文件编码方式。")
        }

        val refLines = when {
            originalLineCount > 0 -> originalLineCount
            metaLineCount > 0 -> metaLineCount
            else -> 0
        }
        if (refLines > 20 && newLines.size < (refLines * 0.7).toInt()) {
            warnings.add("行数明显减少（原 $refLines 行 → 新 ${newLines.size} 行），请确认未被截断！")
        }

        val oldLines = normalizedEditorContent().let { if (it.isEmpty()) emptyList() else it.lines() }
        val changedCount = if (oldLines.isEmpty()) {
            newLines.size
        } else {
            val maxLen = maxOf(oldLines.size, newLines.size)
            (0 until maxLen).count { idx -> oldLines.getOrNull(idx) != newLines.getOrNull(idx) }
        }

        val previewMsg = buildString {
            appendLine("当前目标：$currentFile")
            appendLine("编码方式：${if (encrypted) "MIUI AES 加密" else "UTF-8 明文"}（已锁定）")
            appendLine("行数变化：${if (refLines > 0) refLines else oldLines.size} 行 → ${newLines.size} 行（约 $changedCount 处差异）")
            appendLine()
            appendLine("【AI 改动摘要】")
            appendLine(summaryText)
            if (warnings.isNotEmpty()) {
                appendLine()
                appendLine("【校验警告】")
                warnings.forEach { appendLine("• $it") }
            }
        }.trim()

        DialogHelper.confirm(
                this,
                if (warnings.isEmpty()) "确认导入 AI 配置" else "导入存在校验警告",
                previewMsg,
                DialogHelper.DialogButton("确认导入到编辑器", onClick = {
                    thermal_config.setText(importedContent)
                    updateFileInfoHeader()
                    AppToast.show(this, "已导入，请检查后点击「保存/应用」", Toast.LENGTH_LONG)
                }),
                DialogHelper.DialogButton("取消")
        )
    }

    private fun toggleSearchBar() {
        if (thermal_search_bar.visibility == View.VISIBLE) {
            thermal_search_bar.visibility = View.GONE
        } else {
            thermal_search_bar.visibility = View.VISIBLE
            thermal_search_input.requestFocus()
        }
    }

    private fun findNextMatch() {
        val query = thermal_search_input.text.toString()
        if (query.isEmpty()) return
        val fullText = thermal_config.text.toString()
        if (fullText.isEmpty()) return

        var idx = fullText.indexOf(query, startIndex = searchCursor, ignoreCase = true)
        if (idx == -1 && searchCursor > 0) {
            idx = fullText.indexOf(query, startIndex = 0, ignoreCase = true)
        }
        if (idx >= 0) {
            thermal_config.requestFocus()
            thermal_config.setSelection(idx, idx + query.length)
            searchCursor = idx + query.length
        } else {
            AppToast.show(this, "未找到 \"$query\"", Toast.LENGTH_SHORT)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_miui_thermal, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_open -> {
                openDir()
                true
            }
            R.id.action_export_ai -> {
                exportForAi()
                true
            }
            R.id.action_import_ai -> {
                importFromAi()
                true
            }
            R.id.action_save -> {
                saveConfig()
                true
            }
            R.id.action_apply -> {
                if (currentFile.isNotEmpty()) {
                    showSaveOrApplyDialog()
                } else {
                    AppToast.show(this, "请先打开一个温控文件", Toast.LENGTH_SHORT)
                }
                true
            }
            R.id.action_restore_backup -> {
                restoreBackup()
                true
            }
            R.id.action_install_rescue -> {
                showRescueModuleDialog(isFirstPrompt = false)
                true
            }
            R.id.action_hele -> {
                showDisclaimerDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
