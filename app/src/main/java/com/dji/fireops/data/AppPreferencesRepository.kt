package com.dji.fireops.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dji.fireops.BuildConfig
import com.dji.fireops.application.DjiRuntimeEnvironment
import com.dji.fireops.application.RuntimeMode
import com.dji.fireops.domain.model.ActiveSessionSnapshot
import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.port.PreferencesPort
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

private val Context.configDataStore: DataStore<Preferences> by preferencesDataStore(name = "fireops_config")

@Singleton
class AppPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json
) : PreferencesPort {
    private val runtimeDefault: AppConfig by lazy {
        AppConfig.defaultForRuntime(
            isSimulation = DjiRuntimeEnvironment.mode == RuntimeMode.SIMULATION,
            isDebug = BuildConfig.DEBUG
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _config = MutableStateFlow(runtimeDefault)
    override val config: StateFlow<AppConfig> = _config.asStateFlow()

    private val _cachedRcSn = MutableStateFlow<String?>(null)
    override val cachedRcSn: StateFlow<String?> = _cachedRcSn.asStateFlow()

    init {
        scope.launch {
            context.configDataStore.data
                .catch { ex ->
                    Timber.e(ex, "Failed reading AppConfig DataStore")
                    emit(androidx.datastore.preferences.core.emptyPreferences())
                }
                .map { prefs ->
                    val raw = prefs[KEY_CONFIG_JSON]
                    val parsed = if (raw.isNullOrBlank()) {
                        runtimeDefault
                    } else {
                        runCatching { json.decodeFromString<AppConfig>(raw).sanitized() }
                            .getOrElse { ex ->
                                Timber.w(ex, "Corrupt AppConfig JSON, reverting to defaults")
                                runtimeDefault
                            }
                    }
                    val sn = prefs[KEY_CACHED_RC_SN]
                    parsed to sn
                }
                .collect { (parsed, sn) ->
                    _config.value = parsed
                    _cachedRcSn.value = sn
                }
        }
    }

    override suspend fun currentConfigSnapshot(): AppConfig {
        val prefs = context.configDataStore.data.first()
        val raw = prefs[KEY_CONFIG_JSON] ?: return runtimeDefault
        return runCatching { json.decodeFromString<AppConfig>(raw).sanitized() }
            .getOrDefault(runtimeDefault)
    }

    override suspend fun updateConfig(transform: (AppConfig) -> AppConfig) {
        context.configDataStore.edit { prefs ->
            val updated = transform(_config.value).sanitized()
            prefs[KEY_CONFIG_JSON] = json.encodeToString(updated)
            _config.value = updated
        }
    }

    override suspend fun resetDefaults() {
        context.configDataStore.edit { prefs ->
            prefs[KEY_CONFIG_JSON] = json.encodeToString(runtimeDefault)
            _config.value = runtimeDefault
        }
    }

    override suspend fun saveCachedRcSn(sn: String) {
        if (sn.isBlank()) return
        context.configDataStore.edit { prefs ->
            prefs[KEY_CACHED_RC_SN] = sn
            _cachedRcSn.value = sn
        }
    }

    override suspend fun saveActiveSession(snapshot: ActiveSessionSnapshot?) {
        context.configDataStore.edit { prefs ->
            if (snapshot == null) {
                prefs.remove(KEY_ACTIVE_SESSION_JSON)
            } else {
                prefs[KEY_ACTIVE_SESSION_JSON] = json.encodeToString(snapshot)
            }
        }
    }

    override suspend fun getActiveSession(): ActiveSessionSnapshot? {
        val raw = context.configDataStore.data.first()[KEY_ACTIVE_SESSION_JSON] ?: return null
        return runCatching { json.decodeFromString<ActiveSessionSnapshot>(raw) }.getOrNull()
    }

    companion object {
        private val KEY_CONFIG_JSON = stringPreferencesKey("app_config_json")
        private val KEY_CACHED_RC_SN = stringPreferencesKey("cached_rc_sn")
        private val KEY_ACTIVE_SESSION_JSON = stringPreferencesKey("active_session_snapshot_json")
    }
}
