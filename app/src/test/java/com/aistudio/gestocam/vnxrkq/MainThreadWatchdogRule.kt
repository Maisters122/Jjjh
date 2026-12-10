package com.aistudio.gestocam.vnxrkq

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Enforces a per-test watchdog timeout WITHOUT switching off the calling (Robolectric main) thread.
 * JUnit's built-in `Timeout` rule executes tests on a background `Time-limited test` worker thread,
 * which breaks `ShadowLooper.idle()`, `LifecycleRegistry`, `Handler()`, and Compose main-thread checks.
 */
class MainThreadWatchdogRule(private val timeoutSeconds: Long = 90L) : TestRule {

  override fun apply(base: Statement, description: Description): Statement =
    object : Statement() {
      override fun evaluate() {
        val testThread = Thread.currentThread()
        val completed = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        val future =
          scheduler.schedule(
            {
              if (completed.compareAndSet(false, true)) {
                timedOut.set(true)
                val trace = testThread.stackTrace.joinToString(separator = "\n    at ")
                System.err.println(
                  "[MainThreadWatchdogRule] TIMEOUT after ${timeoutSeconds}s in ${description.displayName} on ${testThread.name}:\n    at $trace"
                )
                testThread.interrupt()
              }
            },
            timeoutSeconds,
            TimeUnit.SECONDS,
          )
        try {
          base.evaluate()
          if (timedOut.get()) {
            throw AssertionError(
              "Test timed out after $timeoutSeconds seconds on thread ${testThread.name} (${description.displayName})"
            )
          }
        } catch (t: Throwable) {
          if (timedOut.get()) {
            throw AssertionError(
              "Test timed out after $timeoutSeconds seconds on thread ${testThread.name} (${description.displayName})",
              t,
            )
          }
          throw t
        } finally {
          completed.set(true)
          future.cancel(false)
          Thread.interrupted()
        }
      }
    }

  private companion object {
    val scheduler: ScheduledExecutorService =
      Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "gestocam-test-watchdog").apply { isDaemon = true }
      }
  }
}
