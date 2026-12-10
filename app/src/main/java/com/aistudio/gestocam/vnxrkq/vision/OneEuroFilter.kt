package com.aistudio.gestocam.vnxrkq.vision

import kotlin.math.PI
import kotlin.math.abs

/**
 * Adaptive 1€ (One-Euro) low-pass filter for real-time vision landmarks.
 * Smooths high-frequency jitter when the hand is steady while preserving
 * near-zero lag during fast intentional swipe gestures.
 */
class OneEuroFilter(
  minCutoff: Float = 1.4f,
  beta: Float = 3.5f,
  dCutoff: Float = 1.0f,
) {
  private val minCutoff: Float = if (minCutoff.isFinite() && minCutoff > 0f) minCutoff else 1.4f
  private val beta: Float = if (beta.isFinite() && beta >= 0f) beta else 3.5f
  private val dCutoff: Float = if (dCutoff.isFinite() && dCutoff > 0f) dCutoff else 1.0f

  private var initialized = false
  private var lastTimestampMs = 0L
  private var prevRaw = 0f
  private var prevFiltered = 0f
  private var prevDeriv = 0f

  fun filter(value: Float, timestampMs: Long): Float {
    if (!value.isFinite()) {
      return if (initialized) prevFiltered else 0f
    }
    if (!initialized) {
      initialized = true
      lastTimestampMs = timestampMs
      prevRaw = value
      prevFiltered = value
      prevDeriv = 0f
      return value
    }

    val rawDtMs = timestampMs - lastTimestampMs
    // Discard truly old async/stale timestamps (> 50ms older than newest sample) without mutating filter state;
    // small duplicate/jitter intervals still advance with a nominal 60Hz interval.
    if (rawDtMs < -50L) {
      return prevFiltered
    }
    val dt =
      if (rawDtMs > 0L) {
        (rawDtMs / 1000.0).toFloat().coerceIn(0.004f, 0.25f)
      } else {
        0.016f
      }
    lastTimestampMs = maxOf(lastTimestampMs, timestampMs)

    val rawDeriv = (value - prevRaw) / dt
    if (!rawDeriv.isFinite()) {
      return prevFiltered
    }
    prevRaw = value

    val alphaD = smoothingFactor(dt, dCutoff)
    val filteredDeriv = exponentialSmooth(alphaD, rawDeriv, prevDeriv)
    if (!filteredDeriv.isFinite()) {
      return prevFiltered
    }
    prevDeriv = filteredDeriv

    val cutoff = minCutoff + beta * abs(filteredDeriv)
    val alpha = smoothingFactor(dt, cutoff)
    val filtered = exponentialSmooth(alpha, value, prevFiltered)
    if (!filtered.isFinite()) {
      return prevFiltered
    }
    prevFiltered = filtered
    return filtered
  }

  fun reset() {
    initialized = false
    lastTimestampMs = 0L
    prevRaw = 0f
    prevFiltered = 0f
    prevDeriv = 0f
  }

  private fun smoothingFactor(dt: Float, cutoff: Float): Float {
    val r = (2.0 * PI * cutoff * dt).toFloat()
    return r / (r + 1f)
  }

  private fun exponentialSmooth(alpha: Float, current: Float, previous: Float): Float {
    return alpha * current + (1f - alpha) * previous
  }
}
