package com.dji.fireops.domain.model

sealed interface AppResult<out T> {
    data class Success<T>(val data: T) : AppResult<T>
    data class Failure(val error: AppError) : AppResult<Nothing>
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(data))
    is AppResult.Failure -> this
}

inline fun <T> AppResult<T>.onSuccess(block: (T) -> Unit): AppResult<T> {
    if (this is AppResult.Success) block(data)
    return this
}

inline fun <T> AppResult<T>.onFailure(block: (AppError) -> Unit): AppResult<T> {
    if (this is AppResult.Failure) block(error)
    return this
}

fun <T> AppResult<T>.getOrNull(): T? = (this as? AppResult.Success)?.data

sealed interface AppError {
    val message: String
    val cause: Throwable? get() = null

    data class Network(
        override val message: String,
        override val cause: Throwable? = null
    ) : AppError

    data class Tls(
        override val message: String,
        override val cause: Throwable? = null
    ) : AppError

    data class Http(
        val statusCode: Int,
        override val message: String,
        override val cause: Throwable? = null
    ) : AppError

    data class Business(
        val code: Int?,
        override val message: String
    ) : AppError

    data class Serialization(
        override val message: String,
        override val cause: Throwable? = null
    ) : AppError

    data class DjiSdk(
        val errorCode: String,
        val description: String,
        val hint: String? = null
    ) : AppError {
        override val message: String = buildString {
            append("[$errorCode] $description")
            if (!hint.isNullOrBlank()) append(" ($hint)")
        }
    }

    data class Validation(
        val code: String,
        override val message: String
    ) : AppError

    data class Timeout(
        override val message: String
    ) : AppError

    data class Unknown(
        override val message: String,
        override val cause: Throwable? = null
    ) : AppError
}
