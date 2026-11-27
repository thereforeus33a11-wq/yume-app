package com.opendroid.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPolicyScreen(
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "PRIVACY POLICY",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 20.sp,
                        letterSpacing = 2.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.Default.ArrowBack,
                            contentDescription = "Back",
                            tint = TextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            // Header card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Privacy",
                            tint = AccentCyan,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Your Privacy Matters",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                text = "Last updated: November 2026",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            // Section: Overview
            item {
                PolicySection(
                    title = "1. OVERVIEW",
                    content = "OpenDroid is an autonomous AI assistant that runs on your Android device. " +
                            "The model it works with runs where you choose: on this phone, on a machine of your own, or at a provider. " +
                            "We are committed to protecting your privacy and ensuring transparency about how your data is handled. " +
                            "This policy explains what data OpenDroid collects, how it is used, and your rights regarding that data."
                )
            }

            // Section: Data Collection
            item {
                PolicySection(
                    title = "2. DATA COLLECTION",
                    content = "OpenDroid works with the following data:\n\n" +
                            "• Voice commands and text queries you provide\n" +
                            "• Device state information (battery level, WiFi status, connectivity)\n" +
                            "• Contact names for resolving communication actions\n" +
                            "• Conversation history for context-aware responses\n" +
                            "• User preferences and semantic memory facts you share\n\n" +
                            "It is stored on your device only, in the app's private storage. What of it is sent to a model is described in section 3. No data is collected by the OpenDroid developers."
                )
            }

            // Section: LLM Providers
            item {
                PolicySection(
                    title = "3. THIRD-PARTY LLM PROVIDERS",
                    content = "OpenDroid sends your messages, with the conversation and the context a reply or a plan needs, to the model you configure (e.g., Google Gemini, OpenAI, Anthropic, Groq, etc.) " +
                            "to generate responses and action plans. Each provider has its own privacy policy governing how they handle your data.\n\n" +
                            "• Your API keys are stored locally on your device and are never transmitted to OpenDroid servers.\n" +
                            "• Query data sent to LLM providers is subject to their respective privacy policies.\n" +
                            "• Which models may be used at all is set in Settings under Privacy (\"Where a model may run\"). As this build ships, a model whose provider could read what it is sent is refused on the phone, before anything leaves it.\n" +
                            "• Where a provider that can read what it is sent is allowed, \"keep my details on this phone\" leaves your date of birth, your location, the text of your notifications and what the phone read out to you out of what is sent.\n" +
                            "• With \"Her own time\" on in Settings, the persona is also woken at times she names herself, with no message from you. Each such moment is one request to the model her replies come from, with the conversation and the context a reply gets, under the same settings.\n" +
                            "• When she sleeps for 3 hours or more, at most once in 12 hours unless the last one did not come about, the persona has one sleep pass: one request to the same model, under the same settings, with her notebook, her feelings and, where the route allows, her private thoughts, and nothing of the conversation. A sleep pass that did not come about is made up in her next sleep of 35 minutes or more, until it has failed in 3 sleeps in a row; then only in one of 3 hours or more. Notes she lets go, and the old text of notes she writes over, are kept in an archive on the phone. A few of the notes she let go are on her sleep pass's page, under the same settings, so that she can bring one back; the rest of the archive is not shown, sent or copied. Emptying her notebook deletes it, and her feelings.\n" +
                            "• When she reads over a line she drafted for a moment of her own and is not satisfied with it, she writes it again: one more request to the same model, under the same settings, with her character card, the line and her own reason, and nothing of the conversation.\n" +
                            "• With \"Her own life\" on in Settings, a moment of hers can start an outing in which she reads on her own. Each step of it is one request to the same model, under the same settings, with the page or list in front of her and nothing of the conversation. Her model calls on her own are counted, and your setting caps them in any 24 hours.\n" +
                            "• You can switch providers at any time, or use a model on your own machine (for example Ollama), so that no model request goes to a company."
                )
            }

            // Section: Permissions
            item {
                PolicySection(
                    title = "4. DEVICE PERMISSIONS",
                    content = "OpenDroid requests the following permissions to function:\n\n" +
                            "• Microphone — For voice command input\n" +
                            "• Accessibility Service — For automating app interactions (WhatsApp, etc.)\n" +
                            "• Contacts — For resolving contact names to phone numbers\n" +
                            "• Phone — For placing calls\n" +
                            "• SMS — For sending text messages\n" +
                            "• Camera — For taking photos/flashlight control\n" +
                            "• Storage — For file management actions\n" +
                            "• Location — For weather and directions features, and so that a model on a private route knows where you are\n\n" +
                            "All permissions are optional. Features requiring ungranted permissions will gracefully degrade or prompt you."
                )
            }

            // Section: Accessibility Service Declaration
            item {
                PolicySection(
                    title = "4b. ACCESSIBILITY SERVICE",
                    content = "OpenDroid uses Android Accessibility Service to automate app interactions " +
                            "(such as sending WhatsApp messages) and to read the screen when that is asked for.\n\n" +
                            "The Accessibility Service:\n\n" +
                            "• Only activates when you enable it in Android Settings\n" +
                            "• Acts on a command of yours, on a macro or routine you set up, and on a command the persona starts herself where \"Let her use the phone herself\" is on in Settings\n" +
                            "• Runs in the background while it is enabled: it shows the floating button where that is switched on, and notes which app comes to the front, which the routines are learned from\n" +
                            "• Does NOT look for passwords or banking information; when a command has it read the screen, it reads what the screen shows\n" +
                            "• Does NOT record or log screen content passively\n" +
                            "• Reads the screen when a command asks for it: a screenshot, or the text on the screen, then goes to the model you configured, on a route your privacy setting allows, and \"read and remember\" stores what was read on the phone\n\n" +
                            "The service is used to perform on-screen actions, such as tapping buttons or typing text in other apps, and to read the screen when asked. " +
                            "You can revoke Accessibility Service access at any time from Android Settings > Accessibility > ${com.opendroid.ai.BuildConfig.SETTINGS_LABEL}."
                )
            }

            // Section: Data Storage
            item {
                PolicySection(
                    title = "5. DATA STORAGE & RETENTION",
                    content = "• All conversation history, memory facts, and task logs are stored in a local SQLite database on your device.\n" +
                            "• Memory entries support time-to-live (TTL) and are automatically cleaned on expiration.\n" +
                            "• Execution history remains until you clear it from System Logs or uninstall the app.\n" +
                            "• Saving a completed task as a macro is an explicit user action; API keys, tokens, passwords, and recognized credentials are replaced with [REDACTED] before recording.\n" +
                            "• You can clear any memory type (Working, Episodic, Semantic, Procedural) from the Memory screen. The persona's notebook is not listed or cleared there: it is hers: no screen edits, copies or empties it, and it goes when you clear the app's data in Android or uninstall.\n" +
                            "• The persona's private thoughts are kept in a file of their own on the phone, encrypted with a key in the phone's keystore. No screen shows them; the Mind tab says how many there are. No screen deletes them: they go when you clear the app's data in Android or uninstall.\n" +
                            "• Uninstalling the app removes all stored data permanently."
                )
            }

            // Section: Data Sharing
            item {
                PolicySection(
                    title = "6. DATA SHARING",
                    content = "OpenDroid does NOT:\n\n" +
                            "• Sell, rent, or share your personal data with third parties\n" +
                            "• Collect analytics, telemetry, or usage statistics\n" +
                            "• Transmit data to any server owned by the OpenDroid team\n" +
                            "• Display advertisements or use ad-tracking technologies\n\n" +
                            "Data leaves the phone in these cases:\n\n" +
                            "• Requests to the model you have configured, as described in section 3\n" +
                            "• An action that needs a service outside the phone: a web search, the weather for a place, a message or a post through an account you connected, a link opened in the browser\n" +
                            "• A spoken line, when an ElevenLabs key is set: the ElevenLabs section in Settings says what the key is used for as things are set\n" +
                            "• Voice input, where the phone's speech service does the recognising: the Privacy section in Settings says which recogniser is used\n" +
                            "• With \"Her own life\" on: the Wikipedia searches, news feeds and pages she reads on her own, fetched by the app over https with no cookies, no referrer and a generic name; her search words and the links she opens are checked on the phone first, and nothing that carries your name, your details or your contacts is sent; and, when you add a YouTube channel to her feeds, that channel's page, fetched once the same way to find the channel\n" +
                            "• Your position, to the phone's geocoding service to get a place name, only while \"keep my details on this phone\" is off\n" +
                            "• Downloading a model that runs on the phone, and fetching a provider's list of models"
                )
            }

            // Section: Security
            item {
                PolicySection(
                    title = "7. SECURITY",
                    content = "• API keys are stored with Android Keystore AES-256-GCM encryption on your device.\n" +
                            "• Your profile name and birth date are encrypted the same way, with a separate device key.\n" +
                            "• Encryption keys never leave the device's hardware-backed keystore, so encrypted values cannot be read on another device or restored from a backup.\n" +
                            "• If a key is invalidated, the affected values are not recoverable and are never rewritten unencrypted; the app asks you to enter them again.\n" +
                            "• Ordinary non-personal settings, such as whether onboarding is complete, are stored unencrypted in app-private storage.\n" +
                            "• Requests to a provider at a public address use HTTPS. Plain http is sent only to this phone or to a private address on your own network, and is refused anywhere else.\n" +
                            "• The accessibility service only activates when explicitly enabled by you.\n" +
                            "• Destructive actions (device restart, file deletion) are shown for approval before they run, unless approval is switched off: Auto Mode set to YOLO, or free rein for what the persona starts herself."
                )
            }

            // Section: Children
            item {
                PolicySection(
                    title = "8. CHILDREN'S PRIVACY",
                    content = "OpenDroid is not intended for use by children under 13 years of age. " +
                            "We do not knowingly collect information from children."
                )
            }

            // Section: Changes
            item {
                PolicySection(
                    title = "9. CHANGES TO THIS POLICY",
                    content = "We may update this privacy policy from time to time. Any changes will be reflected in the app with an updated \"Last updated\" date. " +
                            "Continued use of OpenDroid after changes constitutes acceptance of the updated policy."
                )
            }

            // Section: Contact
            item {
                PolicySection(
                    title = "10. CONTACT",
                    content = "If you have questions about this privacy policy or OpenDroid's data practices, " +
                            "please open an issue on our GitHub repository (JMAN730/opendroid) or reach the development team on Discord."
                )
            }
        }
    }
}

@Composable
internal fun PolicySection(
    title: String,
    content: String
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = AccentCyan
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = content,
                fontSize = 13.sp,
                color = TextPrimary,
                lineHeight = 20.sp
            )
        }
    }
}
