package app.recallbox

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException

object SecureCredentials {
    private const val FILE_NAME = "recallbox_secure_credentials"
    private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"

    fun load(context: Context): Pair<String, String> {
        return try {
            read(context)
        } catch (error: AEADBadTagException) {
            recoverCorruptStore(context, error)
        } catch (error: KeyPermanentlyInvalidatedException) {
            recoverCorruptStore(context, error)
        } catch (error: GeneralSecurityException) {
            recoverCorruptStore(context, error)
        } catch (error: IOException) {
            recoverCorruptStore(context, error)
        } catch (error: SecurityException) {
            recoverCorruptStore(context, error)
        } catch (error: ClassCastException) {
            recoverCorruptStore(context, error)
        }
    }

    fun save(context: Context, apiKey: String, githubPat: String) {
        prefs(context).edit()
            .putString("api_key", apiKey)
            .putString("github_pat", githubPat)
            .apply()
    }

    private fun read(context: Context): Pair<String, String> {
        val prefs = prefs(context)
        return (prefs.getString("api_key", "") ?: "") to (prefs.getString("github_pat", "") ?: "")
    }

    private fun recoverCorruptStore(context: Context, cause: Exception): Pair<String, String> {
        val deleted = context.deleteSharedPreferences(FILE_NAME)
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(MASTER_KEY_ALIAS)) keyStore.deleteEntry(MASTER_KEY_ALIAS)
        val prefsFile = File(context.applicationInfo.dataDir, "shared_prefs/$FILE_NAME.xml")
        if (!deleted && prefsFile.exists()) {
            throw IllegalStateException("Credenziali cifrate corrotte e impossibile rimuovere l’archivio.", cause)
        }
        return read(context)
    }

    private fun prefs(context: Context) = EncryptedSharedPreferences.create(
        context,
        FILE_NAME,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
}