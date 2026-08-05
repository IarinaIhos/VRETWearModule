package com.iarinaihos.vret.presentation.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.iarinaihos.vret.presentation.theme.AlertRed
import com.iarinaihos.vret.presentation.theme.CardShape
import com.iarinaihos.vret.presentation.theme.LightBlue
import com.iarinaihos.vret.presentation.theme.LightBlueSoft
import com.iarinaihos.vret.presentation.theme.NavyElevated
import com.iarinaihos.vret.presentation.theme.NavyLine
import com.iarinaihos.vret.presentation.theme.PillShape

/**
 * Shown only until the device is bound to a therapist. The phone is signed in once at
 * deployment; the Firebase session then persists across restarts, so this screen is not part of
 * normal clinical use.
 */
@Composable
fun SignInScreen(
    isBusy: Boolean,
    errorMessage: String?,
    onSignIn: (email: String, password: String) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "VRET monitoring",
            style = MaterialTheme.typography.headlineMedium,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            "Sign in once to bind this device to your account.",
            style = MaterialTheme.typography.bodyMedium,
            color = LightBlueSoft,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 28.dp)
        )

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            singleLine = true,
            enabled = !isBusy,
            shape = CardShape,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            singleLine = true,
            enabled = !isBusy,
            visualTransformation = PasswordVisualTransformation(),
            shape = CardShape,
            colors = fieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
        )

        errorMessage?.let {
            Spacer(Modifier.height(16.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = CardShape,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(color = AlertRed, shape = CircleShape)
                    )
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier.padding(start = 12.dp)
                    )
                }
            }
        }

        Button(
            onClick = { onSignIn(email, password) },
            enabled = !isBusy && email.isNotBlank() && password.isNotBlank(),
            shape = PillShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = LightBlue,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                disabledContainerColor = NavyElevated,
                disabledContentColor = LightBlueSoft
            ),
            modifier = Modifier
                .padding(top = 28.dp)
                .fillMaxWidth()
                .heightIn(min = 56.dp)
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(18.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp
                )
            }
            Text("Sign in", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    focusedBorderColor = LightBlue,
    unfocusedBorderColor = NavyLine,
    focusedLabelColor = LightBlue,
    unfocusedLabelColor = LightBlueSoft,
    cursorColor = LightBlue
)
