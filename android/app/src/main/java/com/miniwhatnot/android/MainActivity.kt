package com.miniwhatnot.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.miniwhatnot.android.ui.ControlsScreen
import com.miniwhatnot.android.ui.HomeScreen
import com.miniwhatnot.android.ui.LiveShowScreen
import com.miniwhatnot.android.ui.theme.MiniWhatnotTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MiniWhatnotTheme {
                val nav = rememberNavController()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    NavHost(nav, startDestination = "home") {
                        composable("home") {
                            HomeScreen(onOpenShow = { nav.navigate("show/$it") }, onOpenControls = { nav.navigate("controls") })
                        }
                        composable("show/{id}") { entry ->
                            LiveShowScreen(
                                showId = entry.arguments?.getString("id")!!,
                                onBack = { nav.popBackStack() },
                                onOpenControls = { nav.navigate("controls") },
                            )
                        }
                        composable("controls") { ControlsScreen(onBack = { nav.popBackStack() }) }
                    }
                }
            }
        }
    }
}
