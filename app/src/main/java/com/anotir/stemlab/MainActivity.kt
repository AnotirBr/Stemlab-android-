package com.anotir.stemlab

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.anotir.stemlab.ui.library.LibraryScreen
import com.anotir.stemlab.ui.mixer.MixerScreen
import com.anotir.stemlab.ui.theme.StemLabTheme

class MainActivity : ComponentActivity() {

    /** A file shared into the app ("Compartilhar → StemLab"), consumed once by the library screen. */
    private var sharedUri by mutableStateOf<Uri?>(null)
    private var openSongId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            StemLabTheme {
                val nav = rememberNavController()
                LaunchedEffect(openSongId) {
                    openSongId?.let { nav.navigate("mixer/$it"); openSongId = null }
                }
                NavHost(navController = nav, startDestination = "library") {
                    composable("library") {
                        LibraryScreen(
                            sharedUri = sharedUri,
                            onSharedUriConsumed = { sharedUri = null },
                            onOpenSong = { nav.navigate("mixer/$it") },
                        )
                    }
                    composable(
                        "mixer/{id}",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { entry ->
                        MixerScreen(songId = entry.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(EXTRA_SONG_ID)?.let { openSongId = it }
        sharedUri = when (intent.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        } ?: sharedUri
    }

    companion object {
        const val EXTRA_SONG_ID = "songId"
    }
}
