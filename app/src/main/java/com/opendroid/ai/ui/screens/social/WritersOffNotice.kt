package com.opendroid.ai.ui.screens.social

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.social.core.ai.SocialWriters
import com.opendroid.ai.ui.theme.AppTheme

/**
 * Shown in place of a social writer's controls while she is on: the composer and its
 * changes, the reply drafts and the campaign generator write nothing then, because posts
 * and replies are written by him or by her ([SocialWriters]).
 */
@Composable
internal fun WritersOffNotice(modifier: Modifier = Modifier) {
    val theme = AppTheme.colors
    Text(
        text = SocialWriters.REFUSAL,
        color = theme.textSecondary,
        fontSize = 12.sp,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(theme.surface)
            .border(0.5.dp, theme.borderColor, RoundedCornerShape(10.dp))
            .padding(10.dp)
    )
}
