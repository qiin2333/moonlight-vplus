package com.limelight.utils.easytier

import android.app.Activity
import android.app.AlertDialog
import android.os.SystemClock
import com.limelight.LimeLog
import com.limelight.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** Presents one LAN enrollment and its optional host approval in the Activity that owns it. */
internal class LanEnrollmentFlow(private val activity: Activity, private val scope: CoroutineScope,
                                 private val inForeground: () -> Boolean) {
    private fun canPresent() = inForeground() && !activity.isFinishing && !activity.isDestroyed

    fun dismissConfirmation() {
        pendingLanEnrollment?.dismissConfirmation()
    }

    private class PendingLanEnrollment(val uuid: String, var onFinished: (() -> Unit)?) {
        lateinit var job: Job
        var confirmation: AlertDialog? = null
        var shownCode: String? = null

        fun dismissConfirmation() {
            confirmation?.dismiss()
            confirmation = null
            shownCode = null
        }
    }

    private var pendingLanEnrollment: PendingLanEnrollment? = null

    fun start(
        uuid: String,
        onFinished: (() -> Unit)? = null,
        replacePending: Boolean = false,
        onActivation: ((Int) -> Unit)? = null,
        alreadyOnLan: Boolean = false,
        attempt: () -> Boolean,
    ) {
        scope.launch {
            val current = pendingLanEnrollment
            if (!replacePending && current?.uuid == uuid && current.job.isActive) {
                if (onFinished != null) {
                    current.onFinished = onFinished
                    current.confirmation?.getButton(AlertDialog.BUTTON_NEGATIVE)
                        ?.setText(R.string.lan_enrollment_continue_lan)
                }
                return@launch
            }
            current?.job?.cancel()
            val pendingEnrollment = PendingLanEnrollment(uuid, onFinished)
            pendingEnrollment.job = launch(start = CoroutineStart.LAZY) enrollment@ {
                fun continueOnLan() {
                    val continuation = pendingEnrollment.onFinished
                    pendingEnrollment.onFinished = null
                    if (canPresent()) continuation?.invoke()
                }

                val deadline = SystemClock.elapsedRealtime() + 180_000
                var reportedPending = false
                var resultMessage = R.string.lan_pair_local_available
                try {
                    do {
                        try {
                            resultMessage = if (runInterruptible(Dispatchers.IO) { attempt() }) {
                                R.string.lan_pair_direct_ready
                            } else R.string.lan_pair_local_available
                            break
                        } catch (pending: LanEnrollmentClient.ApprovalRequired) {
                            resultMessage = R.string.lan_pair_direct_pending
                            if (!canPresent()) {
                                if (!reportedPending) {
                                    onActivation?.invoke(resultMessage)
                                    reportedPending = true
                                }
                            } else if (pendingEnrollment.shownCode != pending.code) {
                                pendingEnrollment.shownCode = pending.code
                                val message = activity.getString(R.string.lan_enrollment_approval, pending.code)
                                val confirmation = pendingEnrollment.confirmation
                                if (confirmation == null) {
                                    val action = if (alreadyOnLan || pendingEnrollment.onFinished != null) {
                                        R.string.lan_enrollment_continue_lan
                                    } else android.R.string.cancel
                                    pendingEnrollment.confirmation = AlertDialog.Builder(activity, R.style.AppDialogStyle)
                                        .setTitle(R.string.lan_enrollment_approval_title)
                                        .setMessage(message)
                                        .setCancelable(false)
                                        .setNegativeButton(action) { _, _ ->
                                            this@enrollment.cancel()
                                            onActivation?.invoke(R.string.lan_pair_local_available)
                                            continueOnLan()
                                        }
                                        .show()
                                } else {
                                    confirmation.setMessage(message)
                                }
                            }
                            delay((deadline - SystemClock.elapsedRealtime()).coerceIn(0, 5_000))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            LimeLog.warning("LAN enrollment could not be completed")
                            resultMessage = R.string.lan_pair_local_available
                            break
                        } catch (_: LinkageError) {
                            LimeLog.warning("LAN enrollment is unavailable on this device")
                            resultMessage = R.string.lan_pair_local_available
                            break
                        }
                    } while (SystemClock.elapsedRealtime() < deadline)
                } finally {
                    pendingEnrollment.dismissConfirmation()
                    if (pendingLanEnrollment === pendingEnrollment) pendingLanEnrollment = null
                }
                onActivation?.invoke(
                    if (resultMessage == R.string.lan_pair_direct_pending && SystemClock.elapsedRealtime() >= deadline) {
                        R.string.lan_pair_local_available
                    } else resultMessage
                )
                continueOnLan()
            }
            pendingLanEnrollment = pendingEnrollment
            pendingEnrollment.job.start()
        }
    }
}
