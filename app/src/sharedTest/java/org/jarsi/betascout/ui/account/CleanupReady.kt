package org.jarsi.betascout.ui.account

internal fun AccountUiState.cleanupReady(generation: Long, signedIn: Boolean) =
    this.signedIn == signedIn && sessionGeneration == generation
