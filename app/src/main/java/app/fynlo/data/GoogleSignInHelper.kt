package app.fynlo.data

import android.content.Context

data class GoogleSignInResult(val idToken: String, val email: String)

object GoogleSignInHelper {
    suspend fun signIn(context: Context): GoogleSignInResult =
        error("This offline preview uses sample data only.")
    suspend fun clearCredentialState(context: Context) = Unit
}
