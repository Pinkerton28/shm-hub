package dev.pinkerton.shmhub

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import okhttp3.HttpUrl
import org.json.JSONObject

internal fun passkeyOptions(admin: HttpUrl, reply: JSONObject): String {
    val options = reply.optJSONArray("data")?.optJSONObject(0) ?: reply.optJSONObject("data") ?: reply
    val rp = options.optString("rpId").lowercase()
    val host = admin.host
    val domain = admin.topPrivateDomain()
    if (rp != host && (domain == null || !host.endsWith(".$rp") ||
            (rp != domain && !rp.endsWith(".$domain")))) {
        throw ConnectionIssue.Failure("Домен ключа доступа не соответствует адресу SHM.")
    }
    val challenge = options.optString("challenge").trimEnd('=')
    if (!challenge.matches(Regex("[a-zA-Z0-9_-]{16,2048}"))) {
        throw ConnectionIssue.Failure("SHM не вернул параметры ключа доступа.")
    }
    return JSONObject().put("challenge", challenge).put("rpId", rp)
        .put("timeout", options.optLong("timeout", 60000).coerceIn(10000L, 120000L))
        .put("userVerification", options.optString("userVerification", "preferred")).toString()
}

internal fun passkeyBody(json: String): JSONObject {
    val credential = JSONObject(json)
    require(credential.getString("type") == "public-key")
    val response = credential.getJSONObject("response")
    val proof = JSONObject()
    for (field in listOf("clientDataJSON", "authenticatorData", "signature")) {
        proof.put(field, response.getString(field))
    }
    proof.put("userHandle", response.opt("userHandle") ?: JSONObject.NULL)
    return JSONObject().put("credential_id", credential.getString("id"))
        .put("rawId", credential.getString("rawId")).put("response", proof)
}

internal suspend fun selectPasskey(context: Context, options: String): String? {
    val request = GetCredentialRequest(listOf(GetPublicKeyCredentialOption(options)))
    val credential = try {
        CredentialManager.create(context).getCredential(context, request).credential
    } catch (_: GetCredentialCancellationException) {
        return null
    } catch (_: NoCredentialException) {
        throw ConnectionIssue.Failure("Нет доступного ключа для этой админки. Можно войти по паролю.")
    } catch (_: GetCredentialException) {
        throw ConnectionIssue.Failure("Не удалось использовать ключ. Проверьте связь домена с SHM Hub и настройки менеджера паролей.")
    }
    return (credential as? PublicKeyCredential)?.authenticationResponseJson
        ?: throw ConnectionIssue.Failure("Менеджер не вернул ключ доступа.")
}
