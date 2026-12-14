package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.ui.MonochromeApp
import com.example.viewmodel.MonochromeViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: MonochromeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MonochromeApp(viewModel = viewModel)
        }
    }
}
