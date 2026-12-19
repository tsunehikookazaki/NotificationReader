package net.the_okazakis.notificationreader

import android.app.Notification
import android.content.pm.ApplicationInfo
import android.media.AudioManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

class NotificationReaderService : NotificationListenerService(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private var isTtsInitialized = false
    private val TAG = "NotificationReader"

    private val isDebuggable: Boolean
        get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun logD(message: String) {
        if (isDebuggable) {
            Log.d(TAG, message)
        }
    }

    private fun logE(message: String) {
        if (isDebuggable) {
            Log.e(TAG, message)
        }
    }

    private fun logW(message: String) {
        if (isDebuggable) {
            Log.w(TAG, message)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // TTSエンジンの初期化
        tts = TextToSpeech(this, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            // 日本語に設定
            val result = tts.setLanguage(Locale.JAPAN)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                logE("日本語のTTSデータがありません、またはサポートされていません。")
            } else {
                isTtsInitialized = true
                logD("TTS初期化完了")
            }
        } else {
            logE("TTSの初期化に失敗しました。")
        }
    }

    private val lastReadTimes = HashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        
        sbn?.let {
            val packageName = it.packageName
            val notification = it.notification
            val extras = notification.extras
            
            // 通知のタイトルと本文を取得（各種スタイルや互換属性も確認）
            val title = (extras.getCharSequence(Notification.EXTRA_TITLE)
                ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
                ?: "").toString().trim()

            val text = (extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)
                ?: notification.tickerText
                ?: "").toString().trim()
            
            // キーワードフィルタの判定
            val prefs = getSharedPreferences("settings", MODE_PRIVATE)

            // 0. 除外（NG）キーワードフィルタ判定（最優先でチェック）
            val isNgFilterEnabled = prefs.getBoolean("ng_keyword_filter_enabled", false)
            val ngKeywords = prefs.getStringSet("ng_keywords", emptySet()) ?: emptySet()
            if (isNgFilterEnabled && ngKeywords.isNotEmpty()) {
                val content = "$title $text"
                val validNgKeywords = ngKeywords.filter { it.isNotEmpty() }
                val hasNgKeyword = validNgKeywords.any { content.contains(it, ignoreCase = true) }
                if (hasNgKeyword) {
                    logD("NGキーワードが含まれているためスキップ: $packageName")
                    return
                }
            }

            val appKeyEnabled = "keyword_filter_enabled_$packageName"
            val appKeyKeywords = "keywords_$packageName"

            val isAppFilterEnabled = prefs.getBoolean(appKeyEnabled, false)
            val isGlobalFilterEnabled = prefs.getBoolean("keyword_filter_enabled", false)

            val globalKeywords = prefs.getStringSet("keywords", emptySet()) ?: emptySet()
            val appKeywords = prefs.getStringSet(appKeyKeywords, emptySet()) ?: emptySet()

            // 1. フィルタ判定（読み上げ対象の絞り込み）
            val filterKeywords = mutableSetOf<String>()
            if (isAppFilterEnabled) {
                filterKeywords.addAll(appKeywords)
            } else if (isGlobalFilterEnabled) {
                filterKeywords.addAll(globalKeywords)
            }

            val isFilterEnabled = isAppFilterEnabled || isGlobalFilterEnabled
            if (isFilterEnabled) {
                val content = "$title $text"
                val validKeywords = filterKeywords.filter { it.isNotEmpty() }
                val found = validKeywords.isNotEmpty() && validKeywords.any { content.contains(it, ignoreCase = true) }
                if (!found) {
                    logD("キーワード不一致につきスキップ: $packageName")
                    return
                }
            }

            // チェックボックスの設定を確認
            val appPrefs = getSharedPreferences("app_settings", MODE_PRIVATE)
            val isEnabled = appPrefs.getBoolean(packageName, false)
            
            if (!isEnabled) {
                logD("アプリが有効でないためスキップ: $packageName")
                return
            }

            logD("通知を受信しました: $packageName")

            if (title.isNotEmpty() || text.isNotEmpty()) {
                val currentTime = System.currentTimeMillis()

                // メモリ無制限蓄積防止：古い読み上げ履歴の定期クリーンアップと最大保持件数ガード（最大100件）
                if (lastReadTimes.size > 50) {
                    val expirationTime = currentTime - 3600000L
                    lastReadTimes.entries.removeIf { it.value < expirationTime }
                    if (lastReadTimes.size > 100) {
                        val oldestKeys = lastReadTimes.entries
                            .sortedBy { it.value }
                            .take(lastReadTimes.size - 100)
                            .map { it.key }
                        oldestKeys.forEach { lastReadTimes.remove(it) }
                    }
                }

                // 重複判定ロジック
                val notificationKey = "${packageName}_${title}_${text}"
                val lastReadTime = lastReadTimes[notificationKey] ?: 0L
                
                // ユーザー設定の間隔
                val intervalMinutes = prefs.getInt("read_interval", 0)
                val intervalSeconds = prefs.getInt("read_interval_sec", 0)
                val totalIntervalSeconds = intervalMinutes * 60 + intervalSeconds
                val minIntervalMillis = if (totalIntervalSeconds > 0) {
                    totalIntervalSeconds * 1000L
                } else {
                    5000L
                }

                if (currentTime - lastReadTime < minIntervalMillis) {
                    logD("重複または短期間の再通知のためスキップ: $packageName (間隔: ${currentTime - lastReadTime}ms < $minIntervalMillis)")
                    return
                }

                // 読み上げ停止時間の判定
                if (prefs.getBoolean("quiet_time_enabled", false)) {
                    val startHour = prefs.getInt("quiet_time_start_hour", 22)
                    val startMin = prefs.getInt("quiet_time_start_min", 0)
                    val endHour = prefs.getInt("quiet_time_end_hour", 7)
                    val endMin = prefs.getInt("quiet_time_end_min", 0)

                    val calendar = java.util.Calendar.getInstance()
                    val currentHour = calendar.get(java.util.Calendar.HOUR_OF_DAY)
                    val currentMin = calendar.get(java.util.Calendar.MINUTE)

                    val currentTimeInMin = currentHour * 60 + currentMin
                    val startTimeInMin = startHour * 60 + startMin
                    val endTimeInMin = endHour * 60 + endMin

                    val isQuietTime = if (startTimeInMin <= endTimeInMin) {
                        currentTimeInMin in startTimeInMin until endTimeInMin
                    } else {
                        currentTimeInMin >= startTimeInMin || currentTimeInMin < endTimeInMin
                    }

                    if (isQuietTime) {
                        logD("停止時間（おやすみモード）中のため読み上げスキップ")
                        return
                    }
                }

                // 読み上げ実行
                lastReadTimes[notificationKey] = currentTime

                // 2. キーワードの除去処理（「キーワード自体も読み上げる」がOFFの場合は除外）
                var cleanTitle = title
                var cleanText = text

                val keyAppSpeak = "speak_keywords_enabled_$packageName"
                val speakKeywords = if (isAppFilterEnabled && prefs.contains(keyAppSpeak)) {
                    prefs.getBoolean(keyAppSpeak, false)
                } else {
                    prefs.getBoolean("speak_keywords_enabled", false)
                }

                if (!speakKeywords) {
                    val removalKeywords = mutableSetOf<String>()
                    if (isAppFilterEnabled && appKeywords.isNotEmpty()) {
                        removalKeywords.addAll(appKeywords)
                    } else {
                        removalKeywords.addAll(globalKeywords)
                        removalKeywords.addAll(appKeywords)
                    }

                    removalKeywords.filter { it.isNotEmpty() }.forEach { keyword ->
                        cleanTitle = cleanTitle.replace(keyword, "", ignoreCase = true)
                        cleanText = cleanText.replace(keyword, "", ignoreCase = true)
                    }
                }

                val appName = getAppNameFromPackage(packageName)
                val speechText = "${appName}から通知です。 ${cleanTitle}。 ${cleanText}"
                logD("読み上げを開始しました")
                speak(speechText)
            } else {
                logD("通知内容が空のためスキップ: $packageName")
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        // 通知が消去された時の処理（今回は特に不要）
    }

    private fun getAppNameFromPackage(packageName: String): String {
        return try {
            val pm = packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        } catch (e: Exception) {
            "不明なアプリ"
        }
    }

    private fun speak(text: String) {
        if (isTtsInitialized) {
            val prefs = getSharedPreferences("settings", MODE_PRIVATE)
            val volumePercent = prefs.getInt("tts_volume", 100)
            val volumeFloat = volumePercent.coerceIn(0, 100) / 100.0f
            val streamType = prefs.getInt("tts_stream_type", AudioManager.STREAM_MUSIC)

            val params = Bundle()
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volumeFloat)
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)

            tts.speak(text, TextToSpeech.QUEUE_ADD, params, "notification_${System.currentTimeMillis()}")
        } else {
            logW("TTSがまだ準備できていません。読み飛ばします")
        }
    }

    override fun onDestroy() {
        if (::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        super.onDestroy()
    }
}
