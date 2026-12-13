/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Per-test watchdog running the test body on the caller/TestableLooper thread while interrupting
 * after [timeoutMs] so async regressions never hang CI or shell runs.
 */
class EosSameThreadWatchdogRule(
    private val timeoutMs: Long = 10_000L,
) : TestRule {

    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val testThread = Thread.currentThread()
                val timedOut = AtomicBoolean(false)
                val exec = Executors.newSingleThreadScheduledExecutor { r ->
                    Thread(r, "test-watchdog-${description.methodName}").apply { isDaemon = true }
                }
                val future = exec.schedule({
                    timedOut.set(true)
                    testThread.interrupt()
                }, timeoutMs, TimeUnit.MILLISECONDS)
                try {
                    base.evaluate()
                    if (timedOut.get()) {
                        throw AssertionError(
                            "Test ${description.methodName} exceeded ${timeoutMs}ms budget"
                        )
                    }
                } finally {
                    future.cancel(true)
                    exec.shutdownNow()
                    Thread.interrupted()
                }
            }
        }
}
