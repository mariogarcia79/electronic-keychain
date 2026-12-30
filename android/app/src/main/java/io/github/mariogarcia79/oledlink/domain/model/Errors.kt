package io.github.mariogarcia79.oledlink.domain.model

enum class DeviceError {
    NOT_CONNECTED,
    NO_DEVICE,
    PERMISSION_DENIED,
    OPEN_FAILED,
    TIMEOUT,
    IO,
    PROTOCOL,
    INCOMPATIBLE_FIRMWARE,
    BAD_CRC,
    NO_SPACE,
    TOO_MANY_ITEMS,
    NOT_FOUND,
    STORAGE,
    REJECTED,
    BLUETOOTH_OFF,
    BLUETOOTH_UNAVAILABLE,
    NO_PERMISSION,
    PAIRING_FAILED,
    NOT_A_KEYCHAIN,
    UPDATE_FAILED,
    /** The keychain is not in update mode (it restarted into its normal firmware). */
    NOT_IN_UPDATE_MODE,
    /** The keychain refuses to update: not enough battery to finish safely. */
    LOW_BATTERY,
    ;

    /** Errors after which the connection is no longer reliable and must be reopened. */
    val breaksConnection: Boolean
        get() = this == TIMEOUT || this == IO || this == PROTOCOL || this == BLUETOOTH_OFF
}

class DeviceException(
    val error: DeviceError,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message ?: error.name, cause)

enum class MediaError { UNREADABLE, UNSUPPORTED, TOO_LARGE, EMPTY }

class MediaException(
    val error: MediaError,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message ?: error.name, cause)
