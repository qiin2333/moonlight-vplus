package com.limelight.nvstream.http

import com.limelight.LimeLog
import java.security.cert.X509Certificate

internal object PairStateTrust {
    fun acceptPairing(host: ComputerDetails, certificate: X509Certificate) {
        host.serverCert = certificate
        host.pairState = PairingManager.PairState.PAIRED
        host.serverInfoTrustedByCert = false
        host.pairStateTrusted = false
    }

    fun sanitizePollResult(
        current: ComputerDetails,
        polled: ComputerDetails,
        source: String = "poll"
    ): ComputerDetails {
        if (!shouldPreserveLocalPairing(current, polled)) {
            return polled
        }

        LimeLog.warning(
            "Ignoring untrusted NOT_PAIRED $source for locally paired host ${current.name ?: current.uuid}"
        )
        return ComputerDetails(polled).apply {
            pairState = PairingManager.PairState.PAIRED
            serverCert = current.serverCert
            serverInfoTrustedByCert = false
        }
    }

    fun shouldPreserveLocalPairing(current: ComputerDetails, incoming: ComputerDetails): Boolean {
        return hasLocalPairing(current) && isUntrustedNotPaired(incoming)
    }

    fun isTrustedPaired(details: ComputerDetails): Boolean {
        return details.pairState == PairingManager.PairState.PAIRED &&
                details.serverInfoTrustedByCert &&
                details.pairStateTrusted &&
                details.serverCert != null
    }

    fun isTrustedNotPaired(details: ComputerDetails): Boolean {
        return details.state == ComputerDetails.State.ONLINE &&
                details.pairState == PairingManager.PairState.NOT_PAIRED &&
                details.pairStateTrusted
    }

    fun lostPairing(current: ComputerDetails, polled: ComputerDetails): Boolean =
        current.serverCert != null && current.uuid != null && current.uuid == polled.uuid &&
                current.pairState != PairingManager.PairState.NOT_PAIRED && isTrustedNotPaired(polled)

    /** A saved pin authenticates the host, but the host may have removed this device. */
    fun invitationNeedsPin(host: ComputerDetails, hasSavedCertificate: Boolean): Boolean {
        if (!hasSavedCertificate || isTrustedNotPaired(host)) return true
        check(host.serverInfoTrustedByCert && host.pairStateTrusted && host.pairState == PairingManager.PairState.PAIRED)
        return false
    }

    fun resolvePairState(
        reportedState: PairingManager.PairState,
        serverInfoTrustedByCert: Boolean,
        pairStateTrusted: Boolean
    ): PairingManager.PairState {
        return if (pairStateTrusted && !serverInfoTrustedByCert) {
            PairingManager.PairState.NOT_PAIRED
        } else {
            reportedState
        }
    }

    private fun isUntrustedNotPaired(details: ComputerDetails): Boolean {
        return details.state == ComputerDetails.State.ONLINE &&
                details.pairState == PairingManager.PairState.NOT_PAIRED &&
                !details.pairStateTrusted
    }

    private fun hasLocalPairing(details: ComputerDetails): Boolean {
        return details.serverCert != null ||
                details.pairState == PairingManager.PairState.PAIRED
    }
}
