package com.dji.fireops.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dji.fireops.domain.model.PendingOrderSyncItem
import com.dji.fireops.domain.port.PendingSyncPort
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

private val Context.pendingSyncDataStore: DataStore<Preferences> by preferencesDataStore(name = "fireops_pending_sync")

/**
 * Persists failed end-order requests locally so aircraft shutdown never blocks on network,
 * and allows automatic/manual compensation when connectivity returns.
 */
@Singleton
class PendingOrderSyncStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json
) : PendingSyncPort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _pendingItems = MutableStateFlow<List<PendingOrderSyncItem>>(emptyList())
    override val pendingItems: StateFlow<List<PendingOrderSyncItem>> = _pendingItems.asStateFlow()

    init {
        scope.launch {
            context.pendingSyncDataStore.data
                .catch { ex ->
                    Timber.e(ex, "Failed reading PendingOrderSyncStore")
                    emit(androidx.datastore.preferences.core.emptyPreferences())
                }
                .collect { prefs ->
                    val raw = prefs[KEY_PENDING_JSON]
                    val list = if (raw.isNullOrBlank()) {
                        emptyList()
                    } else {
                        runCatching { json.decodeFromString<List<PendingOrderSyncItem>>(raw) }
                            .getOrDefault(emptyList())
                    }
                    _pendingItems.value = list
                }
        }
    }

    override suspend fun enqueue(item: PendingOrderSyncItem) {
        context.pendingSyncDataStore.edit { prefs ->
            val current = readList(prefs[KEY_PENDING_JSON])
                .filterNot { it.orderId == item.orderId } + item
            prefs[KEY_PENDING_JSON] = json.encodeToString(current)
            _pendingItems.value = current
        }
    }

    override suspend fun remove(orderId: String) {
        context.pendingSyncDataStore.edit { prefs ->
            val current = readList(prefs[KEY_PENDING_JSON])
                .filterNot { it.orderId == orderId }
            prefs[KEY_PENDING_JSON] = json.encodeToString(current)
            _pendingItems.value = current
        }
    }

    private fun readList(raw: String?): List<PendingOrderSyncItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<PendingOrderSyncItem>>(raw) }
            .getOrDefault(emptyList())
    }

    companion object {
        private val KEY_PENDING_JSON = stringPreferencesKey("pending_end_order_items")
    }
}
