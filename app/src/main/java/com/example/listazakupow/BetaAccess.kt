package com.example.listazakupow

import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.storage.FirebaseStorage
import org.json.JSONObject
import java.io.File

internal data class BetaRelease(
    val versionCode: Int,
    val versionName: String
)

internal fun isBetaBuild(): Boolean = BuildConfig.VERSION_NAME.startsWith("TEST-")

private const val BETA_APK_PATH = "beta/releases/latest.apk"
private const val BETA_RELEASE_INFO_PATH = "beta/releases/latest.json"

internal fun checkBetaLatestRelease(allowSameVersion: Boolean = false, onResult: (BetaRelease?) -> Unit) {
    if (!isBetaBuild() || FirebaseAuth.getInstance().currentUser == null) {
        onResult(null)
        return
    }

    FirebaseStorage.getInstance().reference
        .child(BETA_RELEASE_INFO_PATH)
        .getBytes(16L * 1024L)
        .addOnSuccessListener { bytes ->
            try {
                val json = JSONObject(String(bytes, Charsets.UTF_8))
                val versionCode = json.optInt("versionCode", 0)
                val versionName = json.optString("versionName", "")
                val release = if (
                    (allowSameVersion || versionCode > BuildConfig.VERSION_CODE) &&
                    versionName.startsWith("TEST-") &&
                    versionName.removePrefix("TEST-").toIntOrNull() != null
                ) BetaRelease(versionCode, versionName) else null
                onResult(release)
            } catch (e: Exception) {
                Log.e("BETA_UPDATE", "Nie udało się odczytać metadanych aktualizacji TEST.", e)
                onResult(null)
            }
        }
        .addOnFailureListener { e ->
            // Brak pliku lub brak uprawnienia oznacza brak dostępnej aktualizacji.
            Log.i("BETA_UPDATE", "Brak dostępnej aktualizacji TEST: ${e.message}")
            onResult(null)
        }
}

internal fun installBetaRelease(context: Context, release: BetaRelease) {
    val user = FirebaseAuth.getInstance().currentUser
    if (user == null) {
        Toast.makeText(context, "Zaloguj się na konto testera.", Toast.LENGTH_LONG).show()
        return
    }

    // Ponowna kontrola na serwerze przed pobraniem APK.
    FirebaseFirestore.getInstance()
        .collection("betaTesters")
        .document(user.uid)
        .get(Source.SERVER)
        .addOnSuccessListener { tester ->
            if (tester.getBoolean("active") != true) {
                Toast.makeText(context, "To konto nie ma już dostępu do testów.", Toast.LENGTH_LONG).show()
                return@addOnSuccessListener
            }

            Toast.makeText(context, "Pobieranie prywatnej wersji TEST…", Toast.LENGTH_LONG).show()
            val apkFile = File(context.cacheDir, "ListaZakupow-TEST-update.apk")
            FirebaseStorage.getInstance().reference
                .child(BETA_APK_PATH)
                .getFile(apkFile)
                .addOnSuccessListener {
                    try {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            apkFile
                        )
                        val installIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(installIntent)
                    } catch (e: Exception) {
                        Log.e("BETA_UPDATE", "Nie udało się uruchomić instalatora.", e)
                        Toast.makeText(context, "Nie udało się otworzyć instalatora APK.", Toast.LENGTH_LONG).show()
                    }
                }
                .addOnFailureListener { e ->
                    Log.e("BETA_UPDATE", "Pobieranie prywatnego APK nie powiodło się.", e)
                    Toast.makeText(context, "Brak dostępu do pliku TEST lub błąd pobierania.", Toast.LENGTH_LONG).show()
                }
        }
        .addOnFailureListener { e ->
            Log.e("BETA_UPDATE", "Nie udało się ponownie zweryfikować testera.", e)
            Toast.makeText(context, "Nie można potwierdzić uprawnień testera.", Toast.LENGTH_LONG).show()
        }
}
