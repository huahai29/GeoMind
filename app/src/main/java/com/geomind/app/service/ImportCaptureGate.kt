package com.geomind.app.service

import com.geomind.app.engine.CloudPermission
import java.io.IOException

/** Non-persistent import consent: never carry a pre-revocation cloud ticket across process restarts. */
internal class ImportCaptureGate {
    private val epoch = CaptureEpoch()

    data class Ticket(val generation: Long, val permittedAtEntry: Boolean)

    fun ticket(allowCloud: Boolean) = Ticket(epoch.current, allowCloud)
    fun snapshot(allowCloud: () -> Boolean) = Ticket(epoch.current, allowCloud())
    fun invalidate() = epoch.invalidate()
    fun isCurrent(ticket: Ticket) = ticket.generation == epoch.current
    fun allowsCloud(ticket: Ticket) = ticket.permittedAtEntry && isCurrent(ticket)

    fun permission(ticket: Ticket, connectionCurrent: () -> Boolean): CloudPermission {
        val allowed = { allowsCloud(ticket) && connectionCurrent() }
        return CloudPermission(allowed, waitsForPermit = false) {
            if (!allowed()) throw IOException("导入云解析授权已撤销")
        }
    }

    suspend fun <T> run(ticket: Ticket, work: suspend () -> T): T? =
        epoch.runIfCurrent(ticket.generation, work)
}
