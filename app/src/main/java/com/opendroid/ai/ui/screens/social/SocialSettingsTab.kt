package com.opendroid.ai.ui.screens.social

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.social.core.audit.SocialActor
import com.opendroid.ai.social.domain.model.*
import com.opendroid.ai.ui.theme.AppTheme
import java.text.SimpleDateFormat
import java.util.*

/**
 * Social settings: how posting works, and the audit trail. There is no level of automation and
 * no rule that replies or publishes by itself: every post and reply goes out on his tap, and a
 * scheduled post is a reminder to publish it.
 */
@Composable
fun SocialSettingsTab(
    auditLogs: List<SocialAuditEntry>
) {
    val theme = AppTheme.colors

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── 1. HOW POSTING WORKS ─────────────────────────────────────
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Publishing", color = theme.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("What goes out, and when.", color = theme.textSecondary, fontSize = 11.sp)
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, theme.borderColor, RoundedCornerShape(14.dp)),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = theme.cardBackground)
            ) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(36.dp).clip(CircleShape).background(theme.accentCyan.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.TouchApp, contentDescription = null, tint = theme.accentCyan, modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(PUBLISHING_LINE, color = theme.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(SCHEDULING_LINE, color = theme.textSecondary, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                }
            }
        }

        // ── 2. KEYSTORE ENCRYPTION & AUDIT LOG ───────────────────────
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Security & Audit Trail", color = theme.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Hardware-isolated cryptographic logs and agent activity", color = theme.textSecondary, fontSize = 11.sp)
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, theme.borderColor, RoundedCornerShape(14.dp)),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = theme.cardBackground)
            ) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(36.dp).clip(CircleShape).background(theme.accentCyan.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = theme.accentCyan, modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text("Android KeyStore Protected", color = theme.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text("AES-256-GCM AEAD encrypted. Strict zero-plaintext policy.", color = theme.textSecondary, fontSize = 11.sp)
                    }
                }
            }
        }

        if (auditLogs.isEmpty()) {
            item {
                Text("No recent audit log entries.", color = theme.textSecondary, fontSize = 12.sp)
            }
        } else {
            items(auditLogs.take(10), key = { it.id }) { log ->
                AuditLogItem(log = log)
            }
        }
    }
}

@Composable
private fun AuditLogItem(log: SocialAuditEntry) {
    val theme = AppTheme.colors
    val timeFormat = SimpleDateFormat("MMM d, HH:mm:ss", LocalConfiguration.current.locales[0])

    Card(
        modifier = Modifier.fillMaxWidth()
            .border(0.5.dp, theme.borderColor, RoundedCornerShape(10.dp)),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = theme.surface)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(6.dp).clip(CircleShape)
                    .background(if (log.status == "SUCCESS") theme.accentCyan else theme.accentRed)
            )

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(log.action, color = theme.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                    log.platform?.let { p ->
                        Text(" • ${p.displayName}", color = theme.accentCyan, fontSize = 10.sp)
                    }
                    // Who acted: him, her, the stock composer or the app.
                    Text(" • by ${SocialActor.label(log.actor)}", color = theme.textSecondary, fontSize = 10.sp)
                }
                Text(log.details, color = theme.textSecondary, fontSize = 10.sp, maxLines = 1)
            }

            Text(timeFormat.format(Date(log.timestamp)), color = theme.textSecondary, fontSize = 9.sp)
        }
    }
}

/** The one rule of posting in this build. */
internal const val PUBLISHING_LINE = "Every post and reply is your tap."

/** What a scheduled post is. */
internal const val SCHEDULING_LINE =
    "Nothing publishes or replies by itself. A scheduled post is a reminder: at its time the app reminds you, and it goes out when you tap Publish."
