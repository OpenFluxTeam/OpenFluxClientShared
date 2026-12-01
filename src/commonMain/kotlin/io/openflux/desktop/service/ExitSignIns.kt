package io.openflux.desktop.service

import io.openflux.desktop.model.AccountKind

/**
 * A connection that can hand the exit a saved sign-in of a service: what the builds with the services' sign-ins
 * (the desktop, Android) add to their [ConnectionService]. The App Store build's connection is not one.
 */
interface ExitSignIns {
    /**
     * Hands the saved sign-in of [kind] to the exit over the tunnel, for each of the profile's transports of that
     * service; the exit applies and keeps it. Returns how many transports it went to.
     */
    suspend fun pushAccountToExit(kind: AccountKind): Int
}

/** This connection's [ExitSignIns], through the wrapper that keeps a hosting node awake. */
val ConnectionService.exitSignIns: ExitSignIns?
    get() = this as? ExitSignIns ?: (this as? NodeKeepingConnection)?.inner as? ExitSignIns
