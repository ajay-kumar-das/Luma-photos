package com.luma.photos

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.luma.photos.feature.LibraryViewModel
import com.luma.photos.feature.libraryScreen
import kotlinx.coroutines.launch
import java.time.ZoneId

class MainActivity : ComponentActivity() {
    private val dependencies get() = (application as LumaApplication).library
    private val library: LibraryViewModel by viewModels {
        viewModelFactory {
            initializer {
                LibraryViewModel(ForegroundLibrarySession(applicationContext, dependencies), createSavedStateHandle())
            }
        }
    }
    private val permissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            library.permissionChanged()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { library.whileVisible() }
        }
        setContent {
            val uiMode = LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val night = uiMode == Configuration.UI_MODE_NIGHT_YES
            MaterialTheme(colorScheme = if (night) darkColorScheme() else lightColorScheme()) {
                Surface {
                    libraryScreen(
                        library,
                        requestPermissions = {
                            library.permissionChanged()
                            permissions.launch(dependencies.access.requestPermissions())
                        },
                        openSettings = {
                            val uri = Uri.fromParts("package", packageName, null)
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                        },
                        zone = ZoneId.systemDefault(),
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                    )
                }
            }
        }
    }

    override fun onPause() {
        library.permissionChanged()
        super.onPause()
    }
}
