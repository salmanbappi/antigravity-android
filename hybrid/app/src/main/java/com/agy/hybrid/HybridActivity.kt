package com.agy.hybrid

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.agy.hybrid.core.CoreConfig
import com.agy.hybrid.ui.HybridApp
import com.agy.hybrid.ui.HybridViewModel
import com.agy.hybrid.ui.theme.AgyTheme

class HybridActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialConfig = CoreConfig.load(this, intent)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return HybridViewModel(initialConfig) as T
            }
        }
        val viewModel = ViewModelProvider(this, factory)[HybridViewModel::class.java]

        setContent {
            AgyTheme {
                HybridApp(
                    viewModel = viewModel,
                    onPersistConfig = { updated -> CoreConfig.save(this, updated) },
                )
            }
        }
    }
}
