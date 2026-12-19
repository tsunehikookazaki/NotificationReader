package net.the_okazakis.notificationreader

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.view.Menu
import android.view.MenuItem
import android.util.Log
import android.app.TimePickerDialog
import android.Manifest
import android.os.Build
import android.speech.tts.TextToSpeech
import android.media.AudioManager
import java.util.Locale
import android.widget.Toast

data class AppInfo(
    val packageName: String,
    val appName: String,
    val icon: Drawable,
    var isEnabled: Boolean
)

class AppAdapter(
    private val context: Context,
    private val apps: MutableList<AppInfo>,
    private val onAppToggled: (AppInfo) -> Unit,
    private val onAppSettingsClicked: (AppInfo) -> Unit
) : RecyclerView.Adapter<AppAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivIcon: ImageView = view.findViewById(R.id.iv_app_icon)
        val tvName: TextView = view.findViewById(R.id.tv_app_name)
        val cbEnabled: CheckBox = view.findViewById(R.id.cb_enabled)
        val btnSettings: View = view.findViewById(R.id.btn_app_settings)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val app = apps[position]
        holder.ivIcon.setImageDrawable(app.icon)
        holder.tvName.text = app.appName
        
        holder.cbEnabled.setOnCheckedChangeListener(null)
        holder.cbEnabled.isChecked = app.isEnabled
        
        holder.cbEnabled.setOnCheckedChangeListener { _, isChecked ->
            app.isEnabled = isChecked
            onAppToggled(app)
        }
        
        holder.btnSettings.setOnClickListener {
            onAppSettingsClicked(app)
        }
    }

    override fun getItemCount() = apps.size
}

class MainActivity : AppCompatActivity() {

    private lateinit var adapter: AppAdapter
    private val appList = mutableListOf<AppInfo>()
    private var testTts: TextToSpeech? = null

    private val isDebuggable: Boolean
        get() = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun logD(message: String) {
        if (isDebuggable) {
            Log.d("MainActivity", message)
        }
    }

    private fun logE(message: String, throwable: Throwable? = null) {
        if (isDebuggable) {
            Log.e("MainActivity", message, throwable)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // ツールバーを設定（これで3点リーダーが表示されるようになります）
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        // 通知アクセス設定ボタン
        findViewById<Button>(R.id.btn_open_settings).setOnClickListener {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            startActivity(intent)
        }


        // Android 13以降の通知権限リクエスト
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }


        // 読み上げ間隔の設定処理
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val tvIntervalLabel = findViewById<TextView>(R.id.tv_interval_label)
        val sbIntervalMin = findViewById<SeekBar>(R.id.sb_interval_min)
        val sbIntervalSec = findViewById<SeekBar>(R.id.sb_interval_sec)

        val savedIntervalMin = prefs.getInt("read_interval", 0)
        val savedIntervalSec = prefs.getInt("read_interval_sec", 0)
        
        sbIntervalMin.progress = savedIntervalMin
        sbIntervalSec.progress = savedIntervalSec
        tvIntervalLabel.text = "同じ通知は ${savedIntervalMin}分${savedIntervalSec}秒間 読み上げない"

        val updateInterval = {
            val min = sbIntervalMin.progress
            val sec = sbIntervalSec.progress
            tvIntervalLabel.text = "同じ通知は ${min}分${sec}秒間 読み上げない"
            prefs.edit()
                .putInt("read_interval", min)
                .putInt("read_interval_sec", sec)
                .apply()
        }

        val seekBarChangeListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateInterval()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        sbIntervalMin.setOnSeekBarChangeListener(seekBarChangeListener)
        sbIntervalSec.setOnSeekBarChangeListener(seekBarChangeListener)

        // 読み上げ停止時間の設定処理
        val swQuietTime = findViewById<android.widget.Switch>(R.id.sw_quiet_time)
        val btnStartTime = findViewById<Button>(R.id.btn_start_time)
        val btnEndTime = findViewById<Button>(R.id.btn_end_time)

        swQuietTime.isChecked = prefs.getBoolean("quiet_time_enabled", false)
        swQuietTime.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("quiet_time_enabled", isChecked).apply()
        }

        var startHour = prefs.getInt("quiet_time_start_hour", 22)
        var startMin = prefs.getInt("quiet_time_start_min", 0)
        var endHour = prefs.getInt("quiet_time_end_hour", 7)
        var endMin = prefs.getInt("quiet_time_end_min", 0)

        fun updateTimeButtons() {
            btnStartTime.text = "開始: %02d:%02d".format(startHour, startMin)
            btnEndTime.text = "終了: %02d:%02d".format(endHour, endMin)
        }
        updateTimeButtons()

        btnStartTime.setOnClickListener {
            TimePickerDialog(this, { _, h, m ->
                startHour = h
                startMin = m
                prefs.edit().putInt("quiet_time_start_hour", h).putInt("quiet_time_start_min", m).apply()
                updateTimeButtons()
            }, startHour, startMin, true).show()
        }

        btnEndTime.setOnClickListener {
            TimePickerDialog(this, { _, h, m ->
                endHour = h
                endMin = m
                prefs.edit().putInt("quiet_time_end_hour", h).putInt("quiet_time_end_min", m).apply()
                updateTimeButtons()
            }, endHour, endMin, true).show()
        }

        // キーワードフィルタリングの設定処理
        val swKeywordFilter = findViewById<android.widget.Switch>(R.id.sw_keyword_filter)
        val swSpeakKeywords = findViewById<android.widget.Switch>(R.id.sw_speak_keywords)
        val etKeyword = findViewById<android.widget.EditText>(R.id.et_keyword)
        val btnAddKeyword = findViewById<Button>(R.id.btn_add_keyword)
        val tvKeywordsList = findViewById<TextView>(R.id.tv_keywords_list)
        val btnClearKeywords = findViewById<Button>(R.id.btn_clear_keywords)

        val isFilterEnabled = prefs.getBoolean("keyword_filter_enabled", false)
        swKeywordFilter.isChecked = isFilterEnabled

        swKeywordFilter.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("keyword_filter_enabled", isChecked).apply()
        }

        swSpeakKeywords.isChecked = prefs.getBoolean("speak_keywords_enabled", false)
        swSpeakKeywords.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("speak_keywords_enabled", isChecked).apply()
        }

        fun updateKeywordsDisplay() {
            val keywords = prefs.getStringSet("keywords", emptySet()) ?: emptySet()
            if (keywords.isEmpty()) {
                tvKeywordsList.text = "登録済み: なし"
            } else {
                tvKeywordsList.text = "登録済み: " + keywords.joinToString(", ")
            }
        }

        updateKeywordsDisplay()

        btnAddKeyword.setOnClickListener {
            val newWord = etKeyword.text.toString().trim()
            if (newWord.isNotEmpty()) {
                val keywords = prefs.getStringSet("keywords", emptySet())?.toMutableSet() ?: mutableSetOf()
                keywords.add(newWord)
                prefs.edit().putStringSet("keywords", keywords).apply()
                etKeyword.setText("")
                updateKeywordsDisplay()
            }
        }

        btnClearKeywords.setOnClickListener {
            prefs.edit().putStringSet("keywords", emptySet()).apply()
            updateKeywordsDisplay()
        }

        // 除外（NG）キーワードフィルタリングの設定処理
        val swNgKeywordFilter = findViewById<android.widget.Switch>(R.id.sw_ng_keyword_filter)
        val etNgKeyword = findViewById<android.widget.EditText>(R.id.et_ng_keyword)
        val btnAddNgKeyword = findViewById<Button>(R.id.btn_add_ng_keyword)
        val tvNgKeywordsList = findViewById<TextView>(R.id.tv_ng_keywords_list)
        val btnClearNgKeywords = findViewById<Button>(R.id.btn_clear_ng_keywords)

        val isNgFilterEnabled = prefs.getBoolean("ng_keyword_filter_enabled", false)
        swNgKeywordFilter.isChecked = isNgFilterEnabled

        swNgKeywordFilter.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("ng_keyword_filter_enabled", isChecked).apply()
        }

        fun updateNgKeywordsDisplay() {
            val ngKeywords = prefs.getStringSet("ng_keywords", emptySet()) ?: emptySet()
            if (ngKeywords.isEmpty()) {
                tvNgKeywordsList.text = "登録済み: なし"
            } else {
                tvNgKeywordsList.text = "登録済み: " + ngKeywords.joinToString(", ")
            }
        }

        updateNgKeywordsDisplay()

        btnAddNgKeyword.setOnClickListener {
            val newWord = etNgKeyword.text.toString().trim()
            if (newWord.isNotEmpty()) {
                val ngKeywords = prefs.getStringSet("ng_keywords", emptySet())?.toMutableSet() ?: mutableSetOf()
                ngKeywords.add(newWord)
                prefs.edit().putStringSet("ng_keywords", ngKeywords).apply()
                etNgKeyword.setText("")
                updateNgKeywordsDisplay()
            }
        }

        btnClearNgKeywords.setOnClickListener {
            prefs.edit().putStringSet("ng_keywords", emptySet()).apply()
            updateNgKeywordsDisplay()
        }

        // 端末のシステム音量設定（メディア・通知・アラーム）
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val sbSystemMusic = findViewById<SeekBar>(R.id.sb_system_music)
        val tvSystemMusicLabel = findViewById<TextView>(R.id.tv_system_music_label)
        val sbSystemNotif = findViewById<SeekBar>(R.id.sb_system_notification)
        val tvSystemNotifLabel = findViewById<TextView>(R.id.tv_system_notification_label)
        val sbSystemAlarm = findViewById<SeekBar>(R.id.sb_system_alarm)
        val tvSystemAlarmLabel = findViewById<TextView>(R.id.tv_system_alarm_label)
        val btnOpenSoundSettings = findViewById<Button>(R.id.btn_open_sound_settings)

        btnOpenSoundSettings.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "音量設定画面を開けませんでした", Toast.LENGTH_SHORT).show()
            }
        }

        fun setupSystemVolumeSeekBars() {
            // メディア音量
            val maxMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val curMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            sbSystemMusic.max = maxMusic
            sbSystemMusic.progress = curMusic
            tvSystemMusicLabel.text = "メディア音量: $curMusic / $maxMusic"
            sbSystemMusic.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        try {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                            tvSystemMusicLabel.text = "メディア音量: $progress / $maxMusic"
                        } catch (e: Exception) {
                            logE("Error setting music volume", e)
                        }
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })

            // 通知音量
            val maxNotif = audioManager.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION)
            val curNotif = audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            sbSystemNotif.max = maxNotif
            sbSystemNotif.progress = curNotif
            tvSystemNotifLabel.text = "通知音量: $curNotif / $maxNotif"
            sbSystemNotif.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        try {
                            audioManager.setStreamVolume(AudioManager.STREAM_NOTIFICATION, progress, 0)
                            tvSystemNotifLabel.text = "通知音量: $progress / $maxNotif"
                        } catch (e: Exception) {
                            logE("Error setting notification volume", e)
                        }
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })

            // アラーム音量
            val maxAlarm = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val curAlarm = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            sbSystemAlarm.max = maxAlarm
            sbSystemAlarm.progress = curAlarm
            tvSystemAlarmLabel.text = "アラーム音量: $curAlarm / $maxAlarm"
            sbSystemAlarm.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        try {
                            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, progress, 0)
                            tvSystemAlarmLabel.text = "アラーム音量: $progress / $maxAlarm"
                        } catch (e: Exception) {
                            logE("Error setting alarm volume", e)
                        }
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        setupSystemVolumeSeekBars()

        // 音声ボリュームの設定処理
        val tvVolumeLabel = findViewById<TextView>(R.id.tv_volume_label)
        val sbVolume = findViewById<SeekBar>(R.id.sb_volume)
        val rgStreamType = findViewById<android.widget.RadioGroup>(R.id.rg_stream_type)
        val rbStreamMusic = findViewById<android.widget.RadioButton>(R.id.rb_stream_music)
        val rbStreamNotification = findViewById<android.widget.RadioButton>(R.id.rb_stream_notification)
        val rbStreamAlarm = findViewById<android.widget.RadioButton>(R.id.rb_stream_alarm)
        val btnTestSpeech = findViewById<Button>(R.id.btn_test_speech)

        val savedVolume = prefs.getInt("tts_volume", 100)
        sbVolume.progress = savedVolume
        tvVolumeLabel.text = "読み上げ音量: ${savedVolume}%"

        val savedStream = prefs.getInt("tts_stream_type", AudioManager.STREAM_MUSIC)
        when (savedStream) {
            AudioManager.STREAM_NOTIFICATION -> rbStreamNotification.isChecked = true
            AudioManager.STREAM_ALARM -> rbStreamAlarm.isChecked = true
            else -> rbStreamMusic.isChecked = true
        }

        sbVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvVolumeLabel.text = "読み上げ音量: ${progress}%"
                prefs.edit().putInt("tts_volume", progress).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        rgStreamType.setOnCheckedChangeListener { _, checkedId ->
            val streamType = when (checkedId) {
                R.id.rb_stream_notification -> AudioManager.STREAM_NOTIFICATION
                R.id.rb_stream_alarm -> AudioManager.STREAM_ALARM
                else -> AudioManager.STREAM_MUSIC
            }
            prefs.edit().putInt("tts_stream_type", streamType).apply()
        }

        btnTestSpeech.setOnClickListener {
            val vol = sbVolume.progress
            val volFloat = vol.coerceIn(0, 100) / 100.0f
            val stream = when (rgStreamType.checkedRadioButtonId) {
                R.id.rb_stream_notification -> AudioManager.STREAM_NOTIFICATION
                R.id.rb_stream_alarm -> AudioManager.STREAM_ALARM
                else -> AudioManager.STREAM_MUSIC
            }

            fun playTest() {
                val params = Bundle()
                params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volFloat)
                params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, stream)
                testTts?.speak("音量のテスト再生です", TextToSpeech.QUEUE_FLUSH, params, "test_utterance_${System.currentTimeMillis()}")
            }

            if (testTts == null) {
                testTts = TextToSpeech(this) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        testTts?.language = Locale.JAPAN
                        playTest()
                    } else {
                        Toast.makeText(this, "TTSの初期化に失敗しました", Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                playTest()
            }
        }

        // 全て選択・解除ボタン
        findViewById<Button>(R.id.btn_select_all).setOnClickListener {
            setAllAppsEnabled(true)
        }
        findViewById<Button>(R.id.btn_deselect_all).setOnClickListener {
            setAllAppsEnabled(false)
        }

        setupRecyclerView()
        loadInstalledApps()
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        logD("onCreateOptionsMenu called")
        // メニュー項目を表示
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_help -> {
                // 使い方画面を開く
                val intent = Intent(this, HelpActivity::class.java)
                startActivity(intent)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setupRecyclerView() {
        val rvApps = findViewById<RecyclerView>(R.id.rv_apps)
        adapter = AppAdapter(this, appList, { app ->
            saveAppState(app.packageName, app.isEnabled)
        }, { app ->
            showAppKeywordDialog(app)
        })
        rvApps.layoutManager = LinearLayoutManager(this)
        rvApps.adapter = adapter
        // ScrollView内でもスムーズに動くように（後でXMLを調整する前提）
        rvApps.isNestedScrollingEnabled = false
    }

    private fun showAppKeywordDialog(app: AppInfo) {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val keyEnabled = "keyword_filter_enabled_${app.packageName}"
        val keyKeywords = "keywords_${app.packageName}"
        val keySpeakKeywords = "speak_keywords_enabled_${app.packageName}"
        
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_app_keywords, null)
        val swEnabled = dialogView.findViewById<android.widget.Switch>(R.id.sw_app_keyword_filter)
        val swSpeakKeywords = dialogView.findViewById<android.widget.Switch>(R.id.sw_app_speak_keywords)
        val etKeyword = dialogView.findViewById<android.widget.EditText>(R.id.et_app_keyword)
        val btnAdd = dialogView.findViewById<Button>(R.id.btn_app_add_keyword)
        val tvList = dialogView.findViewById<TextView>(R.id.tv_app_keywords_list)
        val btnClear = dialogView.findViewById<Button>(R.id.btn_app_clear_keywords)

        val isAppFilterEnabled = prefs.getBoolean(keyEnabled, false)
        swEnabled.isChecked = isAppFilterEnabled
        swSpeakKeywords.isChecked = if (isAppFilterEnabled && prefs.contains(keySpeakKeywords)) {
            prefs.getBoolean(keySpeakKeywords, false)
        } else {
            prefs.getBoolean("speak_keywords_enabled", false)
        }
        
        fun updateDisplay() {
            val keywords = prefs.getStringSet(keyKeywords, emptySet()) ?: emptySet()
            tvList.text = if (keywords.isEmpty()) "登録済み: なし" else "登録済み: " + keywords.joinToString(", ")
        }
        updateDisplay()

        btnAdd.setOnClickListener {
            val word = etKeyword.text.toString().trim()
            if (word.isNotEmpty()) {
                val keywords = prefs.getStringSet(keyKeywords, emptySet())?.toMutableSet() ?: mutableSetOf()
                keywords.add(word)
                prefs.edit().putStringSet(keyKeywords, keywords).apply()
                etKeyword.setText("")
                updateDisplay()
            }
        }

        btnClear.setOnClickListener {
            prefs.edit().putStringSet(keyKeywords, emptySet()).apply()
            updateDisplay()
        }

        android.app.AlertDialog.Builder(this)
            .setTitle("${app.appName} のキーワードフィルタ")
            .setView(dialogView)
            .setPositiveButton("閉じる") { _, _ ->
                val editor = prefs.edit()
                editor.putBoolean(keyEnabled, swEnabled.isChecked)
                if (swEnabled.isChecked) {
                    editor.putBoolean(keySpeakKeywords, swSpeakKeywords.isChecked)
                } else {
                    editor.remove(keySpeakKeywords)
                }
                editor.apply()
            }
            .show()
    }

    private fun loadInstalledApps() {
        val pm = packageManager
        val appPrefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)

        val launcherIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val launcherInfos = pm.queryIntentActivities(launcherIntent, 0)
        val launcherPackages = launcherInfos.map { it.activityInfo.packageName }.toSet()

        val installedApps = if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }

        appList.clear()

        for (appInfo in installedApps) {
            val packageName = appInfo.packageName
            if (packageName == this.packageName) continue

            val isSystemApp = (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystemApp && !launcherPackages.contains(packageName)) {
                continue
            }

            val appName = appInfo.loadLabel(pm).toString()
            val icon = appInfo.loadIcon(pm)
            val isEnabled = appPrefs.getBoolean(packageName, false)

            if (appList.none { it.packageName == packageName }) {
                appList.add(AppInfo(packageName, appName, icon, isEnabled))
            }
        }

        appList.sortWith(compareByDescending<AppInfo> { it.isEnabled }.thenBy { it.appName })
        adapter.notifyDataSetChanged()
    }

    private fun setAllAppsEnabled(enabled: Boolean) {
        val appPrefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val editor = appPrefs.edit()
        for (app in appList) {
            app.isEnabled = enabled
            editor.putBoolean(app.packageName, enabled)
        }
        editor.apply()
        appList.sortWith(compareByDescending<AppInfo> { it.isEnabled }.thenBy { it.appName })
        adapter.notifyDataSetChanged()
    }

    private fun saveAppState(packageName: String, isEnabled: Boolean) {
        val appPrefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        appPrefs.edit().putBoolean(packageName, isEnabled).apply()
        
        // チェックの状態が変わったので再ソートして一覧を更新
        appList.sortWith(compareByDescending<AppInfo> { it.isEnabled }.thenBy { it.appName })
        adapter.notifyDataSetChanged()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
        updateSystemVolumeSliders()
    }

    private fun updateSystemVolumeSliders() {
        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            
            val maxMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val curMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            findViewById<SeekBar>(R.id.sb_system_music)?.apply {
                max = maxMusic
                progress = curMusic
            }
            findViewById<TextView>(R.id.tv_system_music_label)?.text = "メディア音量: $curMusic / $maxMusic"

            val maxNotif = audioManager.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION)
            val curNotif = audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            findViewById<SeekBar>(R.id.sb_system_notification)?.apply {
                max = maxNotif
                progress = curNotif
            }
            findViewById<TextView>(R.id.tv_system_notification_label)?.text = "通知音量: $curNotif / $maxNotif"

            val maxAlarm = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val curAlarm = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            findViewById<SeekBar>(R.id.sb_system_alarm)?.apply {
                max = maxAlarm
                progress = curAlarm
            }
            findViewById<TextView>(R.id.tv_system_alarm_label)?.text = "アラーム音量: $curAlarm / $maxAlarm"
        } catch (e: Exception) {
            logE("Error updating volume sliders in onResume", e)
        }
    }

    private fun updatePermissionStatus() {
        val tvStatus = findViewById<TextView>(R.id.tv_status)
        if (isNotificationServiceEnabled()) {
            tvStatus.text = "状態: 通知アクセスは許可されています✅\nチェックしたアプリの通知を読み上げます。"
            tvStatus.setTextColor(android.graphics.Color.parseColor("#4CAF50"))
        } else {
            var msg = "状態: 通知アクセスが許可されていません❌\n「設定を開く」からこのアプリに許可を与えてください。"
            if (android.os.Build.VERSION.SDK_INT >= 33) { // Android 13+
                msg += "\n\n⚠️「アクセス拒否」と出る場合は、右上の「使い方」から解除手順を確認してください。"
            }
            tvStatus.text = msg
            tvStatus.setTextColor(android.graphics.Color.parseColor("#F44336"))
        }
    }

    private fun isNotificationServiceEnabled(): Boolean {
        val packageNames = NotificationManagerCompat.getEnabledListenerPackages(this)
        if (packageNames.contains(packageName)) return true
        
        val componentName = ComponentName(this, NotificationReaderService::class.java)
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        return flat?.contains(componentName.flattenToString()) == true
    }

    override fun onDestroy() {
        testTts?.stop()
        testTts?.shutdown()
        super.onDestroy()
    }
}
