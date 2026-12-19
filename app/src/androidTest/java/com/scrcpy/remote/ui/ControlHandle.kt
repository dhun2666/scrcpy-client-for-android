package com.scrcpy.remote.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import com.scrcpy.remote.R

internal fun controlHandle(context: Context, expanded: Boolean): SemanticsMatcher {
    val state = if (expanded) R.string.handle_state_expanded else R.string.handle_state_collapsed
    return hasContentDescription(context.getString(R.string.handle_description)) and
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(state))
}
