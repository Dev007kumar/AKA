package com.example

/**
 * Active audio output route detected via AudioManager.AudioDeviceCallback
 * without requiring Bluetooth runtime permissions.
 */
enum class AudioOutputKind {
    SPEAKER,
    WIRED,
    USB,
    BLUETOOTH,
}

data class AudioOutputInfo(
    val kind: AudioOutputKind = AudioOutputKind.SPEAKER,
    val deviceName: String = "",
) {
    val isExternal: Boolean
        get() = kind != AudioOutputKind.SPEAKER

    val isBluetooth: Boolean
        get() = kind == AudioOutputKind.BLUETOOTH
}

/**
 * User-configurable Bluetooth, headset, and background playback behavior settings,
 * persisted in SharedPreferences inside MediaPlaybackService.
 */
data class PlaybackBehaviorSettings(
    val pauseOnDisconnect: Boolean = true,
    val autoResumeOnReconnect: Boolean = true,
    val smoothDucking: Boolean = true,
    val multiTapControls: Boolean = true,
)
