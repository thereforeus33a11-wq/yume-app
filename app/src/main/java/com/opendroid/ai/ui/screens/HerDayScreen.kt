package com.opendroid.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.AccentRed
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.HerDayViewModel

// ── "Her day". Each sentence says what the code does, and a test holds them against it.

/** Over the list: what it is made of, and what it never holds. */
internal const val HER_DAY_HINT =
    "What i did on my own, from the app's log: when, where, the titles of the pages i opened, my search " +
        "words, the commands i gave the phone, counts and requests to my brain, and how each ended. What i thought, " +
        "noted or felt is never in it. Entries older than 90 days go by themselves."

/** Asked before the log is cleared: what goes, and what stays. */
internal const val HER_DAY_CLEAR_CONFIRM =
    "Every entry of my day is deleted from this phone, except an outing still running. My notes, my thoughts, " +
        "my wonders and the count of my calls on my own stay as they are."

/** What the list says while there is nothing in it. */
internal const val HER_DAY_EMPTY = "Nothing yet: i have done nothing on my own that the log keeps."

/**
 * "Her day": what she did on her own, day by day, newest first, with a Clear button that
 * asks first. Opened from her card screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HerDayScreen(viewModel: HerDayViewModel, onNavigateBack: () -> Unit) {
    var confirmClear by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "MY DAY",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 20.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = HER_DAY_HINT, fontSize = 11.sp, color = TextSecondary)
            if (viewModel.status.isNotEmpty()) {
                Text(text = viewModel.status, fontSize = 12.sp, color = AccentCyan)
            }
            val days = viewModel.days
            if (days == null) {
                CircularProgressIndicator(color = AccentCyan)
                return@Column
            }
            OutlinedButton(
                onClick = { confirmClear = true },
                enabled = days.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Clear my day", color = AccentRed) }
            if (days.isEmpty()) {
                Text(text = HER_DAY_EMPTY, fontSize = 12.sp, color = TextSecondary)
                return@Column
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                days.forEach { day ->
                    item(key = "day-" + day.heading) {
                        Text(
                            text = day.heading.uppercase(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = AccentCyan,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                    items(day.lines) { line ->
                        Text(text = line, fontSize = 12.sp, color = TextPrimary)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear my day?") },
            text = { Text(HER_DAY_CLEAR_CONFIRM) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clear()
                }) { Text("Clear it") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}
