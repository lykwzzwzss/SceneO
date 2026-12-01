package com.omarea.vtools.activities

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.ViewPager
import com.omarea.Scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.omarea.common.shared.MagiskExtend
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.KernelProrp
import com.omarea.common.shell.RootFile
import com.omarea.common.ui.DialogHelper
import com.omarea.permissions.CheckRootStatus
import com.omarea.store.SpfConfig
import com.omarea.ui.TabIconHelper2
import com.omarea.utils.ElectricityUnit
import com.omarea.vtools.R
import com.omarea.vtools.dialogs.DialogMonitor
import com.omarea.vtools.dialogs.DialogPower
import com.omarea.vtools.fragments.*

class ActivityMain : ActivityBase() {
    private val tab_list: com.google.android.material.tabs.TabLayout get() = findViewById(R.id.tab_list)
    private val action_graph: android.widget.ImageButton get() = findViewById(R.id.action_graph)
    private val action_power: android.widget.ImageButton get() = findViewById(R.id.action_power)
    private val action_settings: android.widget.ImageButton get() = findViewById(R.id.action_settings)
    private val tab_content: androidx.viewpager.widget.ViewPager get() = findViewById(R.id.tab_content)
    private lateinit var globalSPF: SharedPreferences
    private var pagerIdle = true
    private var foreground = false
    private var pagerInitialized = false

    private class ThermalCheckThread(private var context: Activity) : Thread() {
        private fun deleteThermalCopyWarn(onYes: Runnable) {
            Scene.post {
                if (!context.isFinishing) {
                    val view = LayoutInflater.from(context).inflate(R.layout.dialog_delete_thermal, null)
                    val dialog = DialogHelper.customDialog(context, view)
                    view.findViewById<View>(R.id.btn_no).setOnClickListener {
                        dialog.dismiss()
                    }
                    view.findViewById<View>(R.id.btn_yes).setOnClickListener {
                        dialog.dismiss()
                        onYes.run()
                    }
                    dialog.setCancelable(false)
                }
            }
        }

        override fun run() {
            sleep(500)
            if (
                    MagiskExtend.magiskSupported() &&
                    KernelProrp.getProp("${MagiskExtend.MAGISK_PATH}system/vendor/etc/thermal.current.ini") != ""
            ) {
                when {
                    RootFile.list("/data/thermal/config").size > 0 -> {
                        deleteThermalCopyWarn {
                            KeepShellPublic.doCmdSync(
                                    "chattr -R -i /data/thermal 2> /dev/null\n" +
                                            "rm -rf /data/thermal 2> /dev/null\n" +
                                            "sync;svc power reboot || reboot;"
                            )
                        }
                    }
                    RootFile.list("/data/vendor/thermal/config").size > 0 -> {
                        if (
                                RootFile.fileEquals(
                                        "/data/vendor/thermal/config/thermal-normal.conf",
                                        MagiskExtend.getMagiskReplaceFilePath("/system/vendor/etc/thermal-normal.conf")
                                )
                        ) {
                            // Scene.toast("文件相同，跳过温控清理", Toast.LENGTH_SHORT)
                            return
                        } else {
                            deleteThermalCopyWarn {
                                KeepShellPublic.doCmdSync(
                                        "chattr -R -i /data/vendor/thermal 2> /dev/null\n" +
                                                "rm -rf /data/vendor/thermal 2> /dev/null\n" +
                                                "sync;svc power reboot || reboot;"
                                )
                            }
                        }
                    }
                    else -> return
                }
            }
        }
    }

    @SuppressLint("ResourceAsColor")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!ActivityStartSplash.finished) {
            val intent = Intent(this.applicationContext, ActivityStartSplash::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY)
            // intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            startActivity(intent)
            finish()
            return
        }

        /*
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()   // or .detectAll() for all detectable problems
                .penaltyLog()
                .build());
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder()
                .detectLeakedSqlLiteObjects()
                .detectLeakedClosableObjects()
                .penaltyLog()
                .penaltyDeath()
                .detectAll()
                .build());
        */

        globalSPF = getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        if (!globalSPF.contains(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT)) {
            globalSPF.edit().putInt(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, ElectricityUnit().getDefaultElectricityUnit(this)).apply()
        }

        setContentView(R.layout.activity_main)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        val tabIconHelper2 = TabIconHelper2(
            tab_list, tab_content, this, supportFragmentManager, R.layout.list_item_tab2,
            fadeDistantTabs = true
        )
        tabIconHelper2.newTabSpec(getString(R.string.app_nav), getDrawable(R.drawable.app_menu)!!, FragmentNav.createPage(themeMode))
        tabIconHelper2.newTabSpec(getString(R.string.app_home), getDrawable(R.drawable.app_home)!!, (if (CheckRootStatus.lastCheckResult) {
            FragmentHome()
        } else {
            FragmentNotRoot()
        }))
        tabIconHelper2.newTabSpec(getString(R.string.app_tuner), getDrawable(R.drawable.app_settings)!!, FragmentCpuModes())
        tab_content.offscreenPageLimit = 2
        tab_content.adapter = tabIconHelper2.adapter
        if (savedInstanceState == null) tab_content.setCurrentItem(1, false)
        tab_content.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageScrollStateChanged(state: Int) {
                pagerIdle = state == ViewPager.SCROLL_STATE_IDLE
                updatePagerPages()
            }

            override fun onPageSelected(position: Int) {
                updatePagerPages()
            }
        })
        pagerInitialized = true

        if (CheckRootStatus.lastCheckResult) {
            lifecycleScope.launch {
                try {
                    val shouldPromptMagisk = withContext(Dispatchers.IO) {
                        !globalSPF.getBoolean("magisk_dot_show", false) &&
                            MagiskExtend.magiskSupported() &&
                            !MagiskExtend.moduleInstalled()
                    }
                    if (shouldPromptMagisk && !isFinishing && !isDestroyed) {
                        DialogHelper.confirm(this@ActivityMain,
                            getString(R.string.magisk_install_title),
                            getString(R.string.magisk_install_desc),
                            {
                                MagiskExtend.magiskModuleInstall(this@ActivityMain)
                            })
                        // 不再提示 globalSPF.edit().putBoolean("magisk_dot_show", true).apply()
                    }
                } catch (ex: Exception) {
                    if (!isFinishing && !isDestroyed) {
                        DialogHelper.alert(
                            this@ActivityMain,
                            getString(R.string.sorry),
                            "启动应用失败\n" + ex.message
                        ) {
                            recreate()
                        }
                    }
                }
            }
            ThermalCheckThread(this).start()
        }

        action_graph.setOnClickListener {
            actionGraph()
        }
        action_power.setOnClickListener {
            DialogPower(this).showPowerMenu()
        }
        action_settings.setOnClickListener {
            startActivity(Intent(this.applicationContext, ActivityOtherSettings::class.java))
        }
    }

    private fun actionGraph() {
        if (!CheckRootStatus.lastCheckResult) {
            com.omarea.common.ui.AppToast.show(this, getString(R.string.not_root_disabled), Toast.LENGTH_SHORT)
            return
        }
        if (com.omarea.library.permissions.GeneralPermissions(this).ensureOverlayPermission()) {
            DialogMonitor(this).show()
        } else {
            val intent = Intent()
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.action = "android.settings.APPLICATION_DETAILS_SETTINGS"
            intent.data = Uri.fromParts("package", this.packageName, null)
            com.omarea.Scene.toast(getString(R.string.permission_float), Toast.LENGTH_LONG)
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        if (pagerInitialized) tab_content.post { updatePagerPages() }
    }

    private fun updatePagerPages() {
        if (!pagerInitialized) return
        val page = if (foreground && pagerIdle) tab_content.currentItem else -1
        for (fragment in supportFragmentManager.fragments) {
            when (fragment) {
                is FragmentHome -> fragment.setPagerReady(page == 1)
                is FragmentCpuModes -> fragment.setPagerReady(page == 2)
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
    }

    //返回键事件
    override fun onBackPressed() {
        try {
            when {
                supportFragmentManager.backStackEntryCount > 0 -> {
                    supportFragmentManager.popBackStack()
                }
                else -> {
                    excludeFromRecent()
                    super.onBackPressed()
                }
            }
        } catch (ex: Exception) {
            ex.stackTrace
        }
    }

    public override fun onPause() {
        foreground = false
        updatePagerPages()
        super.onPause()
        if (!CheckRootStatus.lastCheckResult) {
            finish()
        }
    }

    override fun onDestroy() {
        val fragmentManager = supportFragmentManager
        fragmentManager.fragments.clear()
        super.onDestroy()
    }
}
