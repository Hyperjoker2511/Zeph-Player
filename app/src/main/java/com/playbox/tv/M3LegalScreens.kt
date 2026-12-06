package com.playbox.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// ---------- ZEPH Legal (M3 redesign, Phase 7) ----------
// Patch 4 (Jio): Privacy Policy + Open-source licences.
// Jio's validation checklist requires both screens inside the app.
// Zeph Player collects nothing, so the policy is short and plain.
// Same words as the old Legal screens — only the look is M3.

/** The contact address for privacy questions — the same address the
 * Jio developer account is registered under. */
internal const val PrivacyContactEmail = "eldenring25112001@gmail.com"

/** One open-source library in the app: its name, what it does, and
 * its licence. Only libraries actually in the build are listed. */
internal data class OssLibrary(val name: String, val use: String, val licence: String)

internal val OssLibraries = listOf(
    OssLibrary(
        "LibVLC 3.7.0", "The video playback engine — plays almost anything, HDR tone mapping, audio/subtitle delay, deinterlace, video adjust, volume above 100%, chapters.",
        "GNU Lesser General Public License v2.1 (LGPL 2.1) — VideoLAN"
    ),
    OssLibrary(
        "Media3 / ExoPlayer 1.11.1", "The music engine and the media session for background audio.",
        "Apache License 2.0 — Google"
    ),
    OssLibrary(
        "Jetpack Compose + AndroidX", "The user interface, lifecycle, and document-file (storage access) support.",
        "Apache License 2.0 — Google"
    ),
    OssLibrary(
        "Kotlin", "The programming language the app is written in.",
        "Apache License 2.0 — JetBrains"
    ),
    OssLibrary(
        "jcifs-ng 2.1.10", "SMB / NAS folder browsing (SMB1/2/3).",
        "GNU Lesser General Public License v2.1 (LGPL 2.1)"
    ),
    OssLibrary(
        "Apache Commons Net 3.13.0", "FTP folder browsing.",
        "Apache License 2.0 — Apache Software Foundation"
    ),
    OssLibrary(
        "JSch 0.2.26 (mwiede fork)", "SFTP folder browsing.",
        "BSD-style licence — JCraft / mwiede"
    ),
    OssLibrary(
        "AndroidX Security Crypto 1.1.0", "Encrypted storage for saved network logins.",
        "Apache License 2.0 — Google"
    ),
    OssLibrary(
        "Roboto Flex", "The app's font.",
        "SIL Open Font License 1.1 — Google Fonts"
    )
)

@Composable
internal fun M3PrivacyPolicyScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val scroll = rememberScrollState()
    Column(modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 48.dp, vertical = 32.dp)) {
        Text("Privacy policy", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(modifier = Modifier.height(8.dp))
        Text("Zeph Player — last updated November 2026", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(24.dp))
        M3PrivacySection(
            "What Zeph Player is",
            "Zeph Player is a video and audio player for your TV. It plays videos and music stored on the TV, on a USB drive, or on folders and servers on your own home network (SMB / NAS, FTP / SFTP). There is no sign-in, no account, and no online service."
        )
        M3PrivacySection(
            "What the app collects",
            "Nothing. Zeph Player collects no personal data, no usage data, and no analytics. It has no ads, no trackers, and no third-party analytics SDK. Nothing you watch or listen to is recorded anywhere outside the TV."
        )
        M3PrivacySection(
            "Media access",
            "To show your library, the app reads the names, lengths, dates and thumbnails of video and audio files on the TV and on USB drives you connect. This information stays on the TV. It is never uploaded, shared, or sent to any server."
        )
        M3PrivacySection(
            "Casting (DLNA)",
            "When the cast receiver is on, a phone on the same Wi-Fi can send a video to the TV. The receiver only works on your local network — no video, title, or device information leaves your home network."
        )
        M3PrivacySection(
            "Network folders",
            "If you add a network folder (SMB / NAS, FTP / SFTP), the address and login you enter are stored encrypted only on this TV, so the app can reconnect. They are never sent anywhere else."
        )
        M3PrivacySection(
            "Permissions",
            "The app asks only for the permissions it needs to play your media: reading video and audio files, network access for local folders and casting, and keeping the screen awake while a video plays. It asks for nothing else."
        )
        M3PrivacySection(
            "Children",
            "Zeph Player has no accounts, no chat, and no online content. It plays only the files you already have."
        )
        M3PrivacySection(
            "Changes",
            "If this policy ever changes, the new version will appear here in the app."
        )
        M3PrivacySection(
            "Contact",
            "Questions about this policy: $PrivacyContactEmail"
        )
        Spacer(modifier = Modifier.height(28.dp))
        Row {
            ZephTonalButton(text = "Back", onClick = onBack)
        }
        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
private fun M3PrivacySection(title: String, body: String) {
    Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
    Spacer(modifier = Modifier.height(6.dp))
    Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(modifier = Modifier.height(20.dp))
}

@Composable
internal fun M3LicencesScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val scroll = rememberScrollState()
    Column(modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 48.dp, vertical = 32.dp)) {
        Text("Open-source licences", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "Zeph Player is built on the open-source libraries below. Their full licence texts are available from their authors and from the links in the app's source repository.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        OssLibraries.forEach { lib ->
            Text(lib.name, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(6.dp))
            Text(lib.use, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(4.dp))
            Text(lib.licence, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(20.dp))
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row {
            ZephTonalButton(text = "Back", onClick = onBack)
        }
        Spacer(modifier = Modifier.height(32.dp))
    }
}

/** 2.1.17 (Jio R1): the in-app Terms and Conditions screen, opened
 * from Settings → About. The same words as the public Terms page
 * (https://hyperjoker2511.github.io/Zeph-Player/terms-and-conditions.html)
 * — Jio requires the terms in the app as well as the public link.
 * The Grievance Officer shows name and email only, like the public
 * page: the mobile number and office address are held for Jio
 * directly and are not shown to app users. */
@Composable
internal fun M3TermsScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val scroll = rememberScrollState()
    Column(modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 48.dp, vertical = 32.dp)) {
        Text("Terms and conditions", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(modifier = Modifier.height(8.dp))
        Text("Zeph Player — last updated December 2026", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "This document is an electronic record in terms of the Information Technology Act, 2000 and the rules thereunder, published in accordance with Rule 3(1) of the Information Technology (Intermediary Guidelines and Digital Media Ethics Code) Rules, 2021. It is generated by a computer system and does not require any physical or digital signature.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        M3PrivacySection(
            "1. About Zeph Player",
            "Zeph Player is a video and audio player for Android TV and Android phones. It plays videos and music stored on the device, on a USB drive, or on folders and servers on your own home network (SMB / NAS, FTP / SFTP). The app provides no content of its own: it only plays files you already have. There is no sign-in, no account, and no online service."
        )
        M3PrivacySection(
            "2. Acceptance",
            "By installing and using Zeph Player, you agree to these terms. If you do not agree, please do not use the app."
        )
        M3PrivacySection(
            "3. Licence to use",
            "We grant you a personal, non-exclusive, non-transferable licence to install and use Zeph Player on your own devices for your own personal use. You may not copy, redistribute, resell, or reverse-engineer the app, or present it as your own work."
        )
        M3PrivacySection(
            "4. Your content",
            "You are responsible for the files you play with Zeph Player. The app does not host, provide, or stream any video, music, or other content, and we are not responsible for the content of files on your device, USB drive, or home network. Please only play files you have the right to watch or listen to."
        )
        M3PrivacySection(
            "5. Network folders and your login details",
            "If you add a network folder (SMB / NAS, FTP / SFTP), the address and login you enter are stored encrypted only on your device, so the app can reconnect. They are never sent to us or to any other server. Please keep your device secure, as anyone with access to it can reach the folders you have added."
        )
        M3PrivacySection(
            "6. No account, no ads, no payments",
            "Zeph Player has no accounts, no advertising, no in-app purchases, and no payments. There is nothing to buy inside the app."
        )
        M3PrivacySection(
            "7. Updates",
            "We may update the app from time to time to fix problems, improve playback, or add features. Updates may change how a feature works. We may also update these terms; the current version is always the one shown here."
        )
        M3PrivacySection(
            "8. Availability and warranty",
            "Zeph Player is provided \"as is\", without any warranty of any kind. We do not promise that the app will work with every file, device, or network setup, or that it will be free of errors or interruptions. Playback depends on your device and on the files you play."
        )
        M3PrivacySection(
            "9. Liability",
            "To the fullest extent permitted by law, we are not liable for any loss of data, loss of files, or any other loss arising from your use of Zeph Player. Nothing in these terms limits any rights you have under the law that cannot be limited."
        )
        M3PrivacySection(
            "10. Changes to these terms",
            "If these terms change, the new version will be shown here. Continued use of the app after a change means you accept the updated terms."
        )
        M3PrivacySection(
            "11. Grievance Officer",
            "In accordance with the Information Technology (Intermediary Guidelines and Digital Media Ethics Code) Rules, 2021, the Grievance Officer for Zeph Player is Meena Sai Charan ($PrivacyContactEmail). If your concern is not resolved after contacting us, you may reach out to the Grievance Officer at that email. Please describe the issue in detail and include any supporting document, including screenshots, that would assist with the resolution of your concern."
        )
        M3PrivacySection(
            "12. Contact and governing law",
            "Questions about these terms: $PrivacyContactEmail. These terms are governed by the laws of India."
        )
        Spacer(modifier = Modifier.height(28.dp))
        Row {
            ZephTonalButton(text = "Back", onClick = onBack)
        }
        Spacer(modifier = Modifier.height(32.dp))
    }
}
