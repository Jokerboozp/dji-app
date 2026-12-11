package com.dji.fireops.dji.real

import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import dji.sdk.keyvalue.key.DJIKey
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal fun IDJIError?.toAppError(fallback: String = "DJI SDK 调用失败"): AppError.DjiSdk {
    return AppError.DjiSdk(
        errorCode = this?.errorCode().orEmpty().ifBlank { "UNKNOWN" },
        description = this?.description().orEmpty().ifBlank { fallback },
        hint = this?.hint()
    )
}

internal suspend fun <T> getKeyResult(
    key: DJIKey<T>,
    timeoutMs: Long = 4_000L
): AppResult<T> {
    val result = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<AppResult<T>> { cont ->
            KeyManager.getInstance().getValue(
                key,
                object : CommonCallbacks.CompletionCallbackWithParam<T> {
                    override fun onSuccess(value: T) {
                        if (cont.isActive) cont.resume(AppResult.Success(value))
                    }

                    override fun onFailure(error: IDJIError) {
                        if (cont.isActive) cont.resume(AppResult.Failure(error.toAppError()))
                    }
                }
            )
        }
    }
    return result ?: AppResult.Failure(AppError.Timeout("读取飞控 Key 超时: $key"))
}

internal suspend fun <P> setKeyResult(
    key: DJIKey<P>,
    value: P,
    timeoutMs: Long = 5_000L
): AppResult<Unit> {
    val result = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<AppResult<Unit>> { cont ->
            KeyManager.getInstance().setValue(
                key,
                value,
                object : CommonCallbacks.CompletionCallback {
                    override fun onSuccess() {
                        if (cont.isActive) cont.resume(AppResult.Success(Unit))
                    }

                    override fun onFailure(error: IDJIError) {
                        if (cont.isActive) cont.resume(AppResult.Failure(error.toAppError()))
                    }
                }
            )
        }
    }
    return result ?: AppResult.Failure(AppError.Timeout("设置飞控 Key 超时: $key"))
}

internal suspend fun <P, R> performKeyAction(
    key: DJIKey.ActionKey<P, R>,
    param: P,
    timeoutMs: Long = 6_000L
): AppResult<R> {
    val result = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<AppResult<R>> { cont ->
            KeyManager.getInstance().performAction(
                key,
                param,
                object : CommonCallbacks.CompletionCallbackWithParam<R> {
                    override fun onSuccess(result: R) {
                        if (cont.isActive) cont.resume(AppResult.Success(result))
                    }

                    override fun onFailure(error: IDJIError) {
                        if (cont.isActive) cont.resume(AppResult.Failure(error.toAppError()))
                    }
                }
            )
        }
    }
    return result ?: AppResult.Failure(AppError.Timeout("执行飞控动作超时: $key"))
}

internal suspend fun performCallbackUnit(
    timeoutMs: Long = 6_000L,
    block: (CommonCallbacks.CompletionCallback) -> Unit
): AppResult<Unit> {
    val result = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<AppResult<Unit>> { cont ->
            block(object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(AppResult.Success(Unit))
                }

                override fun onFailure(error: IDJIError) {
                    if (cont.isActive) cont.resume(AppResult.Failure(error.toAppError()))
                }
            })
        }
    }
    return result ?: AppResult.Failure(AppError.Timeout("DJI 操作超时"))
}

internal fun <T> listenKeyFlow(key: DJIKey<T>, listenerOwner: Any): Flow<T?> = callbackFlow {
    val listener = CommonCallbacks.KeyListener<T> { _, newValue ->
        trySend(newValue)
    }
    KeyManager.getInstance().listen(key, listenerOwner, true, listener)
    awaitClose {
        KeyManager.getInstance().cancelListen(key, listenerOwner)
    }
}
