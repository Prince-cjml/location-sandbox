package com.robosandbox.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.robosandbox.ui.theme.RoboSandboxTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RoboSandboxTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()
                    NavHost(navController, startDestination = "route_list") {
                        composable("route_list") {
                            RouteListScreen(
                                onRouteSelected = { routeName ->
                                    navController.navigate("playback/$routeName")
                                }
                            )
                        }
                        composable("playback/{routeName}") { backStackEntry ->
                            val routeName = backStackEntry.arguments?.getString("routeName") ?: return@composable
                            PlaybackControls(routeName = routeName)
                        }
                    }
                }
            }
        }
    }
}
