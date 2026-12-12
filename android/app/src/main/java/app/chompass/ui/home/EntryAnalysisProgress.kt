package app.chompass.ui.home

import app.chompass.services.grounding.GroundedFoodEntryService

/** Pending grounded-entry state waiting for candidate / portion confirmation. */
data class PendingGroundedReview(
    val result: GroundedFoodEntryService.GroundedResult,
    val description: String?,
    val imageBytes: ByteArray?,
)
