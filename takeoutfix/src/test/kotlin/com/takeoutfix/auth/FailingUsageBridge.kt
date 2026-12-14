package com.takeoutfix.auth

import java.io.File

class FailingUsageBridge private constructor(
    store: CredentialStore,
    tokens: FirebaseTokenService
) : UserSyncBridgeService(
    GoogleAuthService(::AuthCallbackServer, tokens, SessionManager(store, tokens)),
    store,
    FirebaseSyncService(store.configDir, false)
) {
    constructor(directory: File) : this(CredentialStore(directory), FirebaseTokenService())

    private var failNext = true
    fun allowShutdown() { failNext = false }

    override fun checkRestoreSettings() = RestoreSettingsStatus.READY
    override fun checkpointCommittedUsage() {
        if (failNext) {
            failNext = false
            throw IllegalStateException("fixture")
        }
        super.checkpointCommittedUsage()
    }
}
