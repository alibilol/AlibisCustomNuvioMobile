package com.nuvio.app.core.network

import io.ktor.client.engine.HttpClientEngine

/**
 * Home shortcut for builds locked to one server (NUVIO_HOME_SERVER_ADDRESS).
 *
 * Inside the home network, reaching the server through its public address means going out to the
 * router and straight back in ("hairpin"), which some home routers handle very slowly. When the
 * server answers on its home address, the backend connection goes there directly instead. The
 * server's certificate is still checked against its public name, so a different device at that
 * address on another network is never trusted.
 *
 * The same goes for any other name that points to the server's public address, such as an addon
 * hosted next to it (AIOStreams): the addon and image connections use HomeServerDns as well.
 *
 * Returns null when there is no home address, or where the platform has no shortcut; the default
 * engine is used then.
 */
internal expect fun createBackendHttpEngine(): HttpClientEngine?
