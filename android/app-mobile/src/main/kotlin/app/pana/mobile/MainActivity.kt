package app.pana.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import app.pana.core.network.PanaApiClient
import app.pana.core.playback.SecureSessionStore
import app.pana.mobile.ui.PanaApp
import app.pana.mobile.viewmodel.PanaViewModel
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Interceptor

class MainActivity : ComponentActivity() {

    private val viewModel: PanaViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Media3 playback continues regardless; granted enables lockscreen/shade card */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        configureOriginScopedCoilLoader()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.parseColor("#0A0A0C"))
        )
        super.onCreate(savedInstanceState)

        requestNotificationPermissionIfNeeded()
        handleShareIntent(intent)

        setContent {
            PanaApp(viewModel = viewModel)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun configureOriginScopedCoilLoader() {
        val appCtx = applicationContext
        SingletonImageLoader.setSafe { context ->
            val okHttp = PanaApiClient.buildHardenedHttpClient(
                connectTimeoutSec = 10,
                readTimeoutSec = 20,
                requireHttpsProvider = { SecureSessionStore.isHttpsRequiredEverywhere(appCtx) },
                extraInterceptor = okhttp3.Interceptor { chain ->
                    val original = chain.request()
                    val session = SecureSessionStore.readSession(appCtx)
                    val authed = if (session != null &&
                        session.accessToken.isNotBlank() &&
                        PanaApiClient.isSameOrigin(original.url.toString(), session.serverUrl)
                    ) {
                        original.newBuilder()
                            .header("Authorization", """MediaBrowser Token="${session.accessToken}"""")
                            .header("X-Emby-Token", session.accessToken)
                            .build()
                    } else {
                        original
                    }
                    chain.proceed(authed)
                }
            )

            ImageLoader.Builder(context)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { okHttp }))
                }
                .build()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { sharedText ->
                viewModel.onExternalPlaylistUrlReceived(sharedText)
            }
        }
    }
}
