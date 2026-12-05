package com.nuvio.app.core.network

import io.ktor.client.engine.HttpClientEngine

// No home shortcut on iOS: requests always use the server's public address.
internal actual fun createBackendHttpEngine(): HttpClientEngine? = null
