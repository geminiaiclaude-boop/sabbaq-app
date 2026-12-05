package app.sabbaq.admin

/**
 * Which confirmation the idle lock asks for (audit 05 H-02/I-02). BiometricPrompt with «fingerprint or the phone's
 * lock» is supported from Android 11 (API 30); below it the keyguard's own confirmation stays, which works there.
 * Values are androidx.biometric's own constants, written here so the rule is tested without a phone.
 */
object AdminLock {
    private const val BIOMETRIC_SUCCESS = 0
    private const val ERROR_HW_UNAVAILABLE = 1
    private const val ERROR_VENDOR = 8
    private const val ERROR_HW_NOT_PRESENT = 12
    private const val ERROR_NO_DEVICE_CREDENTIAL = 14
    private const val ERROR_SECURITY_UPDATE_REQUIRED = 15

    fun usePrompt(sdk: Int, canAuthenticate: Int): Boolean = sdk >= 30 && canAuthenticate == BIOMETRIC_SUCCESS

    /** A prompt error that means it cannot be shown at all (the panel says so); a cancel just leaves it locked. */
    fun unavailable(errorCode: Int): Boolean = errorCode in setOf(
        ERROR_HW_UNAVAILABLE, ERROR_VENDOR, ERROR_HW_NOT_PRESENT, ERROR_NO_DEVICE_CREDENTIAL, ERROR_SECURITY_UPDATE_REQUIRED,
    )
}
