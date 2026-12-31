package com.limelight.computers

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.PairStateTrust
import okhttp3.tls.HeldCertificate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class PairStateTrustTest {
    @Test
    fun pairingAgainWithSameCertificateClearsOldUnpairedObservation() {
        val host = notPairedPoll(trustedByCert = true).apply { serverCert = serverCertificate }
        PairStateTrust.acceptPairing(host, serverCertificate)
        assertSame(serverCertificate, host.serverCert)
        assertEquals(PairingManager.PairState.PAIRED, host.pairState)
        assertEquals(false, host.pairStateTrusted)
        assertEquals(false, host.serverInfoTrustedByCert)
    }

    @Test
    fun untrustedNotPairedDoesNotDowngradeLocalPairing() {
        val current = pairedComputer(hasServerCert = false)
        val polled = notPairedPoll(trustedByCert = false)

        val sanitized = PairStateTrust.sanitizePollResult(current, polled)

        assertEquals(PairingManager.PairState.PAIRED, sanitized.pairState)
    }

    @Test
    fun localServerCertificateIsEnoughToProtectColdStartState() {
        val current = ComputerDetails().apply {
            serverCert = serverCertificate
            pairState = null
        }
        val polled = notPairedPoll(trustedByCert = false)

        val sanitized = PairStateTrust.sanitizePollResult(current, polled)

        assertEquals(PairingManager.PairState.PAIRED, sanitized.pairState)
        assertSame(serverCertificate, sanitized.serverCert)
    }

    @Test
    fun localServerCertificateProtectsAlreadyMutatedUpdate() {
        val details = notPairedPoll(trustedByCert = false).apply {
            serverCert = serverCertificate
        }

        val sanitized = PairStateTrust.sanitizePollResult(details, details)

        assertEquals(PairingManager.PairState.PAIRED, sanitized.pairState)
        assertSame(serverCertificate, sanitized.serverCert)
    }

    @Test
    fun trustedNotPairedCanDowngradeLocalPairing() {
        val current = pairedComputer(hasServerCert = true)
        val polled = notPairedPoll(trustedByCert = true)

        val sanitized = PairStateTrust.sanitizePollResult(current, polled)

        assertSame(polled, sanitized)
        assertEquals(PairingManager.PairState.NOT_PAIRED, sanitized.pairState)
    }

    @Test
    fun trustedPairStateRequiresTrustedServerInfo() {
        val trusted = pairedComputer(hasServerCert = true).apply {
            serverInfoTrustedByCert = true
            pairStateTrusted = true
        }
        val untrusted = pairedComputer(hasServerCert = true).apply {
            serverInfoTrustedByCert = false
            pairStateTrusted = false
        }
        val missingCert = pairedComputer(hasServerCert = false).apply {
            serverInfoTrustedByCert = true
            pairStateTrusted = true
        }

        assertEquals(true, PairStateTrust.isTrustedPaired(trusted))
        assertEquals(false, PairStateTrust.isTrustedPaired(untrusted))
        assertEquals(false, PairStateTrust.isTrustedPaired(missingCert))
    }

    @Test
    fun onlyAuthenticatedNotPairedStateCanClearLocalPairing() {
        val trusted = notPairedPoll(trustedByCert = true)
        val untrusted = notPairedPoll(trustedByCert = false)
        val authenticated401 = notPairedPoll(trustedByCert = false).apply {
            pairStateTrusted = true
        }

        assertEquals(true, PairStateTrust.isTrustedNotPaired(trusted))
        assertEquals(false, PairStateTrust.isTrustedNotPaired(untrusted))
        assertEquals(true, PairStateTrust.isTrustedNotPaired(authenticated401))
    }

    @Test
    fun remoteCleanupRequiresANewAuthenticatedUnpairForTheSameHost() {
        val current = pairedComputer(hasServerCert = true).apply { uuid = "host" }
        val reply = notPairedPoll(trustedByCert = false).apply { uuid = current.uuid }
        assertEquals(false, PairStateTrust.lostPairing(current, reply))
        reply.pairStateTrusted = true // Pinned HTTPS 401 with HTTP metadata.
        assertEquals(true, PairStateTrust.lostPairing(current, reply))
        reply.uuid = "another-host"
        assertEquals(false, PairStateTrust.lostPairing(current, reply))
        reply.uuid = current.uuid
        reply.state = ComputerDetails.State.OFFLINE
        assertEquals(false, PairStateTrust.lostPairing(current, reply))
        reply.state = ComputerDetails.State.ONLINE
        reply.serverInfoTrustedByCert = true
        assertEquals(true, PairStateTrust.lostPairing(current, reply))
        reply.pairState = PairingManager.PairState.PAIRED
        assertEquals(false, PairStateTrust.lostPairing(current, reply))
        reply.pairState = PairingManager.PairState.NOT_PAIRED
        current.pairState = PairingManager.PairState.NOT_PAIRED
        assertEquals(false, PairStateTrust.lostPairing(current, reply))
    }

    @Test
    fun invitationOnlySkipsPinForAnAuthenticatedCurrentPairing() {
        val paired = pairedComputer(hasServerCert = false).apply {
            serverInfoTrustedByCert = true
            pairStateTrusted = true
        }
        assertEquals(false, PairStateTrust.invitationNeedsPin(paired, hasSavedCertificate = true))
        assertEquals(true, PairStateTrust.invitationNeedsPin(paired, hasSavedCertificate = false))
        val removed = notPairedPoll(trustedByCert = false).apply { pairStateTrusted = true }
        assertEquals(true, PairStateTrust.invitationNeedsPin(removed, hasSavedCertificate = true))
        assertThrows(IllegalStateException::class.java) {
            PairStateTrust.invitationNeedsPin(notPairedPoll(trustedByCert = false), hasSavedCertificate = true)
        }
    }

    @Test
    fun authenticated401CannotBeOverriddenByUntrustedHttpBody() {
        val resolved = PairStateTrust.resolvePairState(
            PairingManager.PairState.PAIRED,
            serverInfoTrustedByCert = false,
            pairStateTrusted = true
        )

        assertEquals(PairingManager.PairState.NOT_PAIRED, resolved)
    }

    @Test
    fun untrustedNotPairedIsAcceptedForUnpairedHost() {
        val current = ComputerDetails()
        val polled = notPairedPoll(trustedByCert = false)

        val sanitized = PairStateTrust.sanitizePollResult(current, polled)

        assertSame(polled, sanitized)
        assertEquals(PairingManager.PairState.NOT_PAIRED, sanitized.pairState)
    }

    private fun pairedComputer(hasServerCert: Boolean): ComputerDetails {
        return ComputerDetails().apply {
            pairState = PairingManager.PairState.PAIRED
            if (hasServerCert) {
                serverCert = serverCertificate
            }
        }
    }

    private fun notPairedPoll(trustedByCert: Boolean): ComputerDetails {
        return ComputerDetails().apply {
            state = ComputerDetails.State.ONLINE
            pairState = PairingManager.PairState.NOT_PAIRED
            serverInfoTrustedByCert = trustedByCert
            pairStateTrusted = trustedByCert
        }
    }

    private companion object {
        val serverCertificate = HeldCertificate.Builder().commonName("test-server").build().certificate
    }
}
