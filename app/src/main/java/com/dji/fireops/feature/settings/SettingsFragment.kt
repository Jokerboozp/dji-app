package com.dji.fireops.feature.settings

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Spinner
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dji.fireops.BuildConfig
import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.databinding.FragmentSettingsBinding
import com.dji.fireops.domain.model.LiveQualityOption
import com.dji.fireops.domain.model.TlsTrustMode
import com.dji.fireops.logging.RollingFileTimberTree
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class SettingsFragment : Fragment() {

    @Inject lateinit var preferences: AppPreferencesRepository
    @Inject lateinit var blackboxTree: RollingFileTimberTree
    @Inject lateinit var storageManager: AppStorageManager

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private var boundInitialValues = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.layoutMockRcSn.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE

        setupSpinner(
            binding.spinnerTlsMode,
            listOf("仅系统 CA (严格)", "内置私有 CA (推荐)", "信任内网私有 Host")
        )
        setupSpinner(binding.spinnerFlyToMode, listOf("0 · 安全垂直爬升 (SAFELY)", "1 · 倾斜直飞 (POINT_TO_POINT)"))
        setupSpinner(
            binding.spinnerFinishAction,
            listOf("0 · 自动返航 (GO_HOME)", "1 · 退出悬停 (NO_ACTION)", "2 · 原地降落 (AUTO_LAND)", "3 · 回首航点 (GOTO_FIRST)")
        )
        setupSpinner(binding.spinnerRcLostBehavior, listOf("0 · 执行失控动作", "1 · 继续执行航线 (GO_ON)"))
        setupSpinner(binding.spinnerRcLostAction, listOf("0 · 返航 (GO_BACK)", "1 · 降落 (LANDING)", "2 · 悬停 (HOVER)"))
        setupSpinner(binding.spinnerLiveQuality, LiveQualityOption.entries.map { it.label })

        binding.switchLiveAutoBitrate.setOnCheckedChangeListener { _, isChecked ->
            updateBitrateUi(isChecked, binding.seekLiveBitrate.progress)
        }

        binding.seekLiveBitrate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateBitrateUi(binding.switchLiveAutoBitrate.isChecked, progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnSaveSettings.setOnClickListener { saveSettings() }
        binding.btnResetSettings.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                preferences.resetDefaults()
                boundInitialValues = false
                flightViewModel.notify("已恢复默认配置参数")
            }
        }
        binding.btnCleanCache.setOnClickListener {
            storageManager.cleanupExpiredFiles(maxLogAgeDays = 14, maxArtifactAgeDays = 1)
            refreshStorageInfo()
            flightViewModel.notify("已清理过期航线 / 截屏 / 缓存文件")
        }
        binding.btnExportLogs.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val zipFile = blackboxTree.exportLogsZip(storageManager.exportsDir())
                flightViewModel.notify("日志包已生成：${zipFile.name}")
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        requireContext(),
                        "${requireContext().packageName}.fileprovider",
                        zipFile
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "分享飞行黑匣子日志"))
                }
            }
        }

        refreshStorageInfo()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    preferences.config.collect { cfg ->
                        if (!boundInitialValues) {
                            boundInitialValues = true
                            val b = _binding ?: return@collect
                            b.switchDemoMode.isChecked = cfg.demoModeEnabled
                            b.switchRemoteTakeoffConfirm.isChecked = cfg.remoteTakeoffConfirmRequired
                            b.etHttpUrl.setText(cfg.httpBaseUrl)
                            b.etEmqxUrl.setText(cfg.emqxBrokerUrl)
                            b.etEmqxUser.setText(cfg.emqxUsername)
                            b.etEmqxPass.setText(cfg.emqxPassword)
                            b.etH5Url.setText(cfg.h5BaseUrl)
                            b.etRtmpHost.setText(cfg.rtmpHostPrefix)
                            b.switchManagedMedia.isChecked = cfg.managedMediaEnabled
                            b.etMediaGatewayUrl.setText(cfg.mediaGatewayUrl)
                            b.etMediaApiKey.setText(cfg.mediaApiKey)
                            b.etLiveKitWsUrl.setText(cfg.liveKitWsUrl)
                            b.switchLiveAutoReconnect.isChecked = cfg.liveAutoReconnect
                            b.etLiveMaxReconnect.setText(cfg.liveMaxReconnectAttempts.toString())
                            b.etMockRcSn.setText(cfg.mockRcSn)
                            b.spinnerTlsMode.setSelection(cfg.tlsTrustMode.ordinal.coerceIn(0, 2))

                            b.etSecurityTakeoffHeight.setText(cfg.securityTakeOffHeightMeters.toString())
                            b.etTransitionalSpeed.setText(cfg.globalTransitionalSpeedMps.toString())
                            b.etRthHeight.setText(cfg.globalRthHeightMeters.toString())
                            b.etDefaultHeight.setText(cfg.globalFlightHeightMeters.toString())
                            b.etDefaultSpeed.setText(cfg.autoFlightSpeedMps.toString())
                            b.etSafetyMargin.setText(cfg.fireSafetyMarginMeters.toString())
                            b.spinnerFlyToMode.setSelection(cfg.flyToWaylineMode.coerceIn(0, 1))
                            b.spinnerFinishAction.setSelection(cfg.finishAction.coerceIn(0, 3))
                            b.spinnerRcLostBehavior.setSelection(cfg.rcLostBehavior.coerceIn(0, 1))
                            b.spinnerRcLostAction.setSelection(cfg.rcLostAction.coerceIn(0, 2))

                            val qIdx = LiveQualityOption.entries.indexOfFirst { it.code == cfg.liveQualityCode }
                                .takeIf { it >= 0 } ?: 1
                            b.spinnerLiveQuality.setSelection(qIdx)
                            b.switchLiveAutoBitrate.isChecked = cfg.liveAutoBitrate
                            b.seekLiveBitrate.progress = cfg.liveBitrateProgress
                            updateBitrateUi(cfg.liveAutoBitrate, cfg.liveBitrateProgress)
                        }
                    }
                }
                launch {
                    blackboxTree.recentLogs.collect { logs ->
                        val tail = logs.takeLast(12).joinToString("\n") { entry ->
                            "${entry.timestamp} ${entry.level}/${entry.tag}: ${entry.message}"
                        }
                        _binding?.tvBlackboxLogTail?.text = tail.ifBlank { "暂无黑匣子日志" }
                    }
                }
            }
        }
    }

    private fun setupSpinner(spinner: Spinner, items: List<String>) {
        spinner.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            items
        )
    }

    private fun updateBitrateUi(autoBitrate: Boolean, progress: Int) {
        val b = _binding ?: return
        b.seekLiveBitrate.isEnabled = !autoBitrate
        b.seekLiveBitrate.alpha = if (autoBitrate) 0.45f else 1.0f
        val bps = (8 * 1024 * 2048 * (0.1 + 0.9 * progress.coerceIn(0, 100) / 100.0)).toInt()
        b.tvLiveBitrateLabel.text = if (autoBitrate) {
            "RTMP 码率模式：AUTO（关闭自适应开关即可启用手动码率）"
        } else {
            "RTMP 手动目标码率: $progress% (${bps / 1000} kbps)"
        }
    }

    private fun refreshStorageInfo() {
        val usedMb = storageManager.totalUsedBytes() / (1024.0 * 1024.0)
        val sdkVer = flightViewModel.sdkState.value.sdkVersion
        _binding?.tvStorageAndVersionInfo?.text = String.format(
            Locale.US,
            "App v%s (%d) | MSDK %s\n专属目录占用: %.2f MB\n日志路径: %s",
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            sdkVer,
            usedMb,
            storageManager.logsDir().absolutePath
        )
    }

    private fun saveSettings() {
        val b = _binding ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val selectedTls = TlsTrustMode.entries.getOrElse(b.spinnerTlsMode.selectedItemPosition) {
                TlsTrustMode.BUNDLED_PRIVATE_CA
            }
            val selectedQuality = LiveQualityOption.entries.getOrElse(b.spinnerLiveQuality.selectedItemPosition) {
                LiveQualityOption.HD
            }
            preferences.updateConfig { cur ->
                cur.copy(
                    demoModeEnabled = b.switchDemoMode.isChecked,
                    remoteTakeoffConfirmRequired = b.switchRemoteTakeoffConfirm.isChecked,
                    httpBaseUrl = b.etHttpUrl.text.toString(),
                    emqxBrokerUrl = b.etEmqxUrl.text.toString(),
                    emqxUsername = b.etEmqxUser.text.toString(),
                    emqxPassword = b.etEmqxPass.text.toString(),
                    h5BaseUrl = b.etH5Url.text.toString(),
                    rtmpHostPrefix = b.etRtmpHost.text.toString(),
                    managedMediaEnabled = b.switchManagedMedia.isChecked,
                    mediaGatewayUrl = b.etMediaGatewayUrl.text.toString(),
                    mediaApiKey = b.etMediaApiKey.text.toString(),
                    liveKitWsUrl = b.etLiveKitWsUrl.text.toString(),
                    liveAutoReconnect = b.switchLiveAutoReconnect.isChecked,
                    liveMaxReconnectAttempts = b.etLiveMaxReconnect.text.toString().toIntOrNull()
                        ?: cur.liveMaxReconnectAttempts,
                    mockRcSn = if (BuildConfig.DEBUG) b.etMockRcSn.text.toString() else cur.mockRcSn,
                    tlsTrustMode = selectedTls,
                    securityTakeOffHeightMeters = b.etSecurityTakeoffHeight.text.toString().toDoubleOrNull()
                        ?: cur.securityTakeOffHeightMeters,
                    globalTransitionalSpeedMps = b.etTransitionalSpeed.text.toString().toDoubleOrNull()
                        ?: cur.globalTransitionalSpeedMps,
                    globalRthHeightMeters = b.etRthHeight.text.toString().toDoubleOrNull()
                        ?: cur.globalRthHeightMeters,
                    globalFlightHeightMeters = b.etDefaultHeight.text.toString().toDoubleOrNull()
                        ?: cur.globalFlightHeightMeters,
                    autoFlightSpeedMps = b.etDefaultSpeed.text.toString().toDoubleOrNull()
                        ?: cur.autoFlightSpeedMps,
                    fireSafetyMarginMeters = b.etSafetyMargin.text.toString().toDoubleOrNull()
                        ?: cur.fireSafetyMarginMeters,
                    flyToWaylineMode = b.spinnerFlyToMode.selectedItemPosition.coerceIn(0, 1),
                    finishAction = b.spinnerFinishAction.selectedItemPosition.coerceIn(0, 3),
                    rcLostBehavior = b.spinnerRcLostBehavior.selectedItemPosition.coerceIn(0, 1),
                    rcLostAction = b.spinnerRcLostAction.selectedItemPosition.coerceIn(0, 2),
                    liveQualityCode = selectedQuality.code,
                    liveAutoBitrate = b.switchLiveAutoBitrate.isChecked,
                    liveBitrateProgress = b.seekLiveBitrate.progress
                )
            }
            flightViewModel.notify("全部 23 项配置已保存并应用")
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
