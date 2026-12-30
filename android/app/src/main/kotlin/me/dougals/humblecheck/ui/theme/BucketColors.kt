package me.dougals.humblecheck.ui.theme

import androidx.compose.ui.graphics.Color

/** A text colour and the opaque background it is designed to sit on. */
data class BucketTone(val text: Color, val container: Color)

data class BucketColors(val new: BucketTone, val candidate: BucketTone, val near: BucketTone)

private val LightBuckets =
  BucketColors(
    new = BucketTone(NewGreenLight, NewGreenContainerLight),
    candidate = BucketTone(CandidateAmberLight, CandidateAmberContainerLight),
    near = BucketTone(NearSlateLight, NearSlateContainerLight),
  )

private val DarkBuckets =
  BucketColors(
    new = BucketTone(Color(0xFFA5D6A7), Color(0xFF17301B)),
    candidate = BucketTone(Color(0xFFFFCC80), Color(0xFF3A2708)),
    near = BucketTone(Color(0xFFCFD8DC), Color(0xFF263238)),
  )

fun bucketColors(dark: Boolean): BucketColors = if (dark) DarkBuckets else LightBuckets
