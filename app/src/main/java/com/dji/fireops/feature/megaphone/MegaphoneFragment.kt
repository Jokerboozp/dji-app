package com.dji.fireops.feature.megaphone

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dji.fireops.R
import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.databinding.FragmentMegaphoneBinding
import com.dji.fireops.dji.MegaphoneGateway
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class MegaphoneFragment : Fragment() {

    @Inject lateinit var megaphoneGateway: MegaphoneGateway
    @Inject lateinit var storageManager: AppStorageManager

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: FragmentMegaphoneBinding? = null
    private val binding get() = _binding!!

    private var pendingMicAction: (() -> Unit)? = null
    private var localRecordingJob: Job? = null
    private var isLocalRecording = false

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingMicAction?.invoke()
        } else {
            flightViewModel.notify("需要录音权限才可使用实时喊话或本地录音")
        }
        pendingMicAction = null
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMegaphoneBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.seekMegaphoneVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                _binding?.tvMegaphoneVolume?.text = "广播音量: $progress%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val vol = seekBar?.progress ?: return
                viewLifecycleOwner.lifecycleScope.launch {
                    megaphoneGateway.setVolume(vol)
                }
            }
        })

        binding.btnMegaphoneLoopToggle.setOnClickListener {
            val nextLoop = !megaphoneGateway.megaphoneState.value.playModeLoop
            viewLifecycleOwner.lifecycleScope.launch {
                val res = megaphoneGateway.setPlayModeLoop(nextLoop)
                if (res is AppResult.Failure) {
                    flightViewModel.notify("切换播放模式失败：${res.error.message}")
                }
            }
        }

        binding.btnMegaphoneSpeakToggle.setOnClickListener {
            ensureMicPermission { toggleRealtimeSpeak() }
        }

        binding.btnRecordVoiceClip.setOnClickListener {
            if (isLocalRecording) {
                stopLocalRecording()
            } else {
                ensureMicPermission { startLocalRecording() }
            }
        }

        binding.btnMegaphoneStopAll.setOnClickListener {
            if (isLocalRecording) stopLocalRecording()
            viewLifecycleOwner.lifecycleScope.launch {
                megaphoneGateway.stopRealtimeSpeak()
                megaphoneGateway.stopPlay()
            }
        }

        binding.btnSendTts.setOnClickListener {
            val text = binding.etTtsText.text.toString().trim()
            if (text.isBlank()) {
                binding.etTtsText.error = "请输入 TTS 播报内容"
                return@setOnClickListener
            }
            viewLifecycleOwner.lifecycleScope.launch {
                megaphoneGateway.pushTtsText(text)
                    .catch { ex -> flightViewModel.notify("TTS 播报失败：${ex.message}") }
                    .collect { }
            }
        }

        refreshSavedClipsList()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                megaphoneGateway.megaphoneState.collect { st ->
                    val b = _binding ?: return@collect
                    b.tvMegaphoneStatus.text = "喊话器 [${st.workModeLabel}]：${st.statusText}"
                    b.tvMegaphoneVolume.text = "广播音量: ${st.volume}%"
                    if (b.seekMegaphoneVolume.progress != st.volume) {
                        b.seekMegaphoneVolume.progress = st.volume
                    }
                    b.btnMegaphoneLoopToggle.text = if (st.playModeLoop) "模式: 循环播放" else "模式: 单次播放"

                    if (st.isSpeakingRealtime) {
                        b.btnMegaphoneSpeakToggle.text = "结束喊话"
                        b.btnMegaphoneSpeakToggle.setBackgroundResource(R.drawable.bg_pill_amber)
                        b.btnMegaphoneSpeakToggle.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_amber))
                    } else {
                        b.btnMegaphoneSpeakToggle.text = "实时喊话"
                        b.btnMegaphoneSpeakToggle.setBackgroundResource(R.drawable.bg_pill_green)
                        b.btnMegaphoneSpeakToggle.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_ok))
                    }
                    if (st.isUploadingFile) {
                        b.progressMegaphoneUpload.visibility = View.VISIBLE
                        b.progressMegaphoneUpload.progress = st.uploadProgress
                    } else {
                        b.progressMegaphoneUpload.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun ensureMicPermission(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            pendingMicAction = action
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun toggleRealtimeSpeak() {
        val isSpeaking = megaphoneGateway.megaphoneState.value.isSpeakingRealtime
        viewLifecycleOwner.lifecycleScope.launch {
            val res = if (isSpeaking) {
                megaphoneGateway.stopRealtimeSpeak()
            } else {
                megaphoneGateway.startRealtimeSpeak()
            }
            if (res is AppResult.Failure) {
                flightViewModel.notify("喊话失败：${res.error.message}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocalRecording() {
        if (isLocalRecording) return
        isLocalRecording = true
        binding.btnRecordVoiceClip.text = "保存录音"
        binding.btnRecordVoiceClip.setBackgroundResource(R.drawable.bg_pill_amber)
        binding.btnRecordVoiceClip.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_amber))

        localRecordingJob = viewLifecycleOwner.lifecycleScope.launch {
            val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
            val outFile = File(storageManager.audioDir(), "voice_clip_$stamp.wav")
            val pcmBytes = withContext(Dispatchers.IO) {
                val sampleRate = 16_000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(2048)
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
                val baos = ByteArrayOutputStream()
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    val buf = ByteArray(minBuf)
                    runCatching {
                        recorder.startRecording()
                        while (isActive && isLocalRecording) {
                            val read = recorder.read(buf, 0, buf.size)
                            if (read > 0) baos.write(buf, 0, read)
                        }
                    }
                    runCatching { recorder.stop() }
                }
                runCatching { recorder.release() }
                baos.toByteArray()
            }

            if (pcmBytes.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    writePcmAsWavFile(outFile, pcmBytes, sampleRate = 16_000)
                }
                flightViewModel.notify("已保存本地录音：${outFile.name}")
            } else {
                flightViewModel.notify("录音未采集到有效音频帧（请确认设备麦克风）")
            }
            refreshSavedClipsList()
        }
    }

    private fun stopLocalRecording() {
        isLocalRecording = false
        _binding?.let { b ->
            b.btnRecordVoiceClip.text = "录制音频"
            b.btnRecordVoiceClip.setBackgroundResource(R.drawable.bg_pill_cyan)
            b.btnRecordVoiceClip.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_cyan))
        }
    }

    private fun refreshSavedClipsList() {
        val container = _binding?.layoutSavedClips ?: return
        container.removeAllViews()
        val files = storageManager.audioDir()
            .listFiles { f -> f.isFile && (f.name.endsWith(".wav") || f.name.endsWith(".opus")) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

        if (files.isEmpty()) {
            val emptyTv = TextView(requireContext()).apply {
                text = "暂无本地录音（点击上方「录制音频」采集，或直接使用「实时喊话 / TTS 播报」）"
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(requireContext(), R.color.text_muted))
            }
            container.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        files.forEach { file ->
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_pill_dark)
                val padH = (8 * density).toInt()
                val padV = (5 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (5 * density).toInt() }
            }
            val title = TextView(requireContext()).apply {
                text = "${file.name} (${file.length() / 1024}KB)"
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val playBtn = TextView(requireContext()).apply {
                text = "▶ 播报"
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(requireContext(), R.color.status_ok))
                setBackgroundResource(R.drawable.bg_pill_green)
                setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * density).toInt() }
                setOnClickListener {
                    viewLifecycleOwner.lifecycleScope.launch {
                        megaphoneGateway.pushRecordedAudio(file, file.name)
                            .catch { ex -> flightViewModel.notify("播报失败：${ex.message}") }
                            .collect { }
                    }
                }
            }
            val delBtn = TextView(requireContext()).apply {
                text = "删除"
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(requireContext(), R.color.status_danger))
                setPadding((6 * density).toInt(), (3 * density).toInt(), (6 * density).toInt(), (3 * density).toInt())
                setOnClickListener {
                    runCatching { file.delete() }
                    refreshSavedClipsList()
                }
            }
            row.addView(title)
            row.addView(playBtn)
            row.addView(delBtn)
            container.addView(row)
        }
    }

    private fun writePcmAsWavFile(outFile: File, pcm: ByteArray, sampleRate: Int) {
        val totalAudioLen = pcm.size
        val totalDataLen = totalAudioLen + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(totalAudioLen)
        }.array()
        FileOutputStream(outFile).use { fos ->
            fos.write(header)
            fos.write(pcm)
        }
    }

    override fun onDestroyView() {
        stopLocalRecording()
        localRecordingJob?.cancel()
        if (megaphoneGateway.megaphoneState.value.isSpeakingRealtime) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                megaphoneGateway.stopRealtimeSpeak()
            }
        }
        super.onDestroyView()
        _binding = null
    }
}
